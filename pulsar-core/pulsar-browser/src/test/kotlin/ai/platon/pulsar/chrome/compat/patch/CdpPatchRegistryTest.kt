package ai.platon.pulsar.chrome.compat.patch

import ai.platon.pulsar.chrome.KtorTransportFactory
import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.TransportFactory
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

/**
 * The engine-to-patch lookup: a registered engine gets its patch, every other engine keeps the
 * exact transport it had before this mechanism existed.
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("CDP patches are resolved per engine and are a no-op when unregistered")
class CdpPatchRegistryTest {

    @BeforeEach
    @AfterEach
    fun resetRegistry() {
        CdpPatchRegistry.reset()
    }

    @Test
    @DisplayName("an engine without a patch keeps the plain transport and the plain factory")
    fun unpatchedEngineIsUntouched() {
        val transport = StubTransport()
        val factory = StubTransportFactory()

        assertSame(transport, CdpPatchRegistry.decorate(transport, CHROMIUM_ENGINE_ID))
        assertSame(transport, CdpPatchRegistry.decorate(transport, null))
        assertSame(transport, CdpPatchRegistry.decorate(transport, "unknown-engine"))

        assertSame(KtorTransportFactory, CdpPatchRegistry.transportFactoryFor(CHROMIUM_ENGINE_ID))
        assertSame(factory, CdpPatchRegistry.transportFactoryFor("unknown-engine", factory))

        assertSame(CdpPatch.NONE, CdpPatchRegistry.patchFor(CHROMIUM_ENGINE_ID))
        assertSame(CdpPatch.NONE, CdpPatchRegistry.patchFor(null))
        assertSame(CdpPatch.NONE, CdpPatchRegistry.patchFor("  "))
    }

    @Test
    @DisplayName("a registered patch repairs the frames of its own engine only")
    fun registeredPatchAppliesToItsEngineOnly() = runBlocking {
        CdpPatchRegistry.register(providerOf("acme", CdpCommandPatch { it.replace("OLD", "NEW") }))

        val transport = StubTransport()
        val patched = CdpPatchRegistry.decorate(transport, "ACME")
        assertTrue(patched is CdpPatchTransport, "a patched engine must be wrapped, got ${patched.javaClass.name}")

        patched.send("""{"id":1,"method":"Page.enable","params":{"v":"OLD"}}""")
        assertEquals(listOf("""{"id":1,"method":"Page.enable","params":{"v":"NEW"}}"""), transport.sent.toList())

        // A different engine is untouched, even though the registry holds a patch.
        val otherTransport = StubTransport()
        assertSame(otherTransport, CdpPatchRegistry.decorate(otherTransport, CHROMIUM_ENGINE_ID))
        assertTrue(CdpPatchRegistry.registeredEngineIds().contains("acme"))
    }

    @Test
    @DisplayName("the engine-aware factory paints the patch onto every transport it creates")
    fun engineFactoryWrapsCreatedTransports() {
        CdpPatchRegistry.register(providerOf("acme", CdpCommandPatch { it.replace(PARAMS, PARAMS_PATCHED) }))
        val delegate = StubTransportFactory()

        val factory = CdpPatchRegistry.transportFactoryFor("acme", delegate)

        assertFalse(factory === delegate)
        val created = factory.create(URI.create("ws://127.0.0.1:9222/devtools/page/1"))
        assertTrue(created is CdpPatchTransport, "the created transport must carry the patch")
        assertEquals(1, delegate.created.size)
    }

    @Test
    @DisplayName("a later registration for one engine id replaces the earlier one")
    fun laterRegistrationWins() {
        CdpPatchRegistry.register(providerOf("acme", CdpCommandPatch { it.replace(PARAMS, PARAMS_FIRST) }))
        CdpPatchRegistry.register(providerOf("acme", CdpCommandPatch { it.replace(PARAMS, PARAMS_SECOND) }))

        val patch = CdpPatchRegistry.patchFor("acme")

        assertEquals(COMMAND_SAMPLE.replace(PARAMS, PARAMS_SECOND), patch.patchCommand(COMMAND_SAMPLE))
        assertTrue(CdpPatchRegistry.registeredEngineIds().contains("acme"))
    }

    @Test
    @DisplayName("a patch that rewrites a routing field is rejected and the engine runs unpatched")
    fun routingBreakingPatchIsRejected() {
        CdpPatchRegistry.register(object : CdpPatchProvider {
            override val engineId: String = "acme"
            override fun createPatch(): CdpPatch = object : CdpPatch {
                override val eventPatch: CdpEventPatch = CdpEventPatch { it.replace("\"S1\"", "\"S2\"") }
            }
        })

        assertSame(CdpPatch.NONE, CdpPatchRegistry.patchFor("acme"))
    }

    @Test
    @DisplayName("a patch that returns invalid JSON is rejected and the engine runs unpatched")
    fun invalidJsonPatchIsRejected() {
        CdpPatchRegistry.register(providerOf("acme", CdpCommandPatch { "not json" }))

        assertSame(CdpPatch.NONE, CdpPatchRegistry.patchFor("acme"))
    }

    @Test
    @DisplayName("a patch that is not idempotent is rejected and the engine runs unpatched")
    fun nonIdempotentPatchIsRejected() {
        CdpPatchRegistry.register(object : CdpPatchProvider {
            override val engineId: String = "acme"
            override fun createPatch(): CdpPatch = object : CdpPatch {
                // Every application bumps a counter, so the second application differs from the first.
                override val eventPatch: CdpEventPatch = CdpEventPatch { frame ->
                    val node = MAPPER.readTree(frame) as ObjectNode
                    val params = node.get("params") as? ObjectNode ?: node.putObject("params")
                    params.put("touched", params.path("touched").asInt(0) + 1)
                    node.toString()
                }
            }
        })

        assertSame(CdpPatch.NONE, CdpPatchRegistry.patchFor("acme"))
    }

    @Test
    @DisplayName("a command patch may rewrite the method")
    fun commandPatchMayRewriteTheMethod() {
        CdpPatchRegistry.register(
            providerOf("acme", CdpCommandPatch { it.replace("\"Page.enable\"", "\"Page.navigate\"") })
        )

        assertEquals(
            COMMAND_SAMPLE.replace("\"Page.enable\"", "\"Page.navigate\""),
            CdpPatchRegistry.patchFor("acme").patchCommand(COMMAND_SAMPLE),
            "a request is correlated by id alone, so its method is free to change"
        )
    }

    @Test
    @DisplayName("a command patch that rewrites the sessionId is disabled")
    fun commandPatchCannotRewriteTheSessionId() {
        CdpPatchRegistry.register(providerOf("acme", CdpCommandPatch { it.replace("\"S1\"", "\"S2\"") }))

        assertEquals(
            COMMAND_WITH_SESSION,
            CdpPatchRegistry.patchFor("acme").patchCommand(COMMAND_WITH_SESSION),
            "a rewritten outbound sessionId would land on no tab"
        )
    }

    @Test
    @DisplayName("only the offending half of a patch is disabled")
    fun onlyTheOffendingHalfIsDisabled() {
        CdpPatchRegistry.register(object : CdpPatchProvider {
            override val engineId: String = "acme"
            override fun createPatch(): CdpPatch = object : CdpPatch {
                override val commandPatch: CdpCommandPatch = CdpCommandPatch { it.replace(PARAMS, PARAMS_PATCHED) }
                // An inbound rewrite of sessionId is a contract violation.
                override val eventPatch: CdpEventPatch = CdpEventPatch { it.replace("\"S1\"", "\"S2\"") }
            }
        })

        val patch = CdpPatchRegistry.patchFor("acme")

        assertEquals(COMMAND_SAMPLE.replace(PARAMS, PARAMS_PATCHED), patch.patchCommand(COMMAND_SAMPLE))
        assertEquals(EVENT_WITH_SESSION, patch.patchEvent(EVENT_WITH_SESSION))
    }

    @Test
    @DisplayName("a contract-abiding patch stays enabled")
    fun conformingPatchStaysEnabled() {
        CdpPatchRegistry.register(providerOf("acme", CdpCommandPatch { it.replace(PARAMS, PARAMS_PATCHED) }))

        val patch = CdpPatchRegistry.patchFor("acme")

        assertEquals(COMMAND_SAMPLE.replace(PARAMS, PARAMS_PATCHED), patch.patchCommand(COMMAND_SAMPLE))
        // Idempotent: a second application sees no target frame and changes nothing.
        assertEquals(
            COMMAND_SAMPLE.replace(PARAMS, PARAMS_PATCHED),
            patch.patchCommand(COMMAND_SAMPLE.replace(PARAMS, PARAMS_PATCHED))
        )
    }

    @Test
    @DisplayName("a provider that fails to build its patch degrades to the no-op patch")
    fun brokenProviderDegradesToNoOp() {
        CdpPatchRegistry.register(object : CdpPatchProvider {
            override val engineId: String = "acme"
            override fun createPatch(): CdpPatch = error("cannot build a patch")
        })

        assertSame(CdpPatch.NONE, CdpPatchRegistry.patchFor("acme"))
        val transport = StubTransport()
        assertSame(transport, CdpPatchRegistry.decorate(transport, "acme"))
    }

    @Test
    @DisplayName("a provider without an engine id is rejected")
    fun blankEngineIdIsRejected() {
        assertThrows<IllegalArgumentException> {
            CdpPatchRegistry.register(object : CdpPatchProvider {
                override val engineId: String = " "
                override fun createPatch(): CdpPatch = CdpPatch.NONE
            })
        }
    }

    @Test
    @DisplayName("a provider packaged in META-INF/services is discovered from the classpath")
    fun serviceLoaderDiscoveryWorks() {
        val ids = CdpPatchRegistry.registeredEngineIds()

        assertTrue(ids.contains(SERVICED_ENGINE_ID), "ServiceLoader provider must be registered, got $ids")
        assertEquals(
            "patched", CdpPatchRegistry.patchFor(SERVICED_ENGINE_ID).patchCommand("raw"),
            "the ServiceLoader provider must supply its patch"
        )
    }

    private fun providerOf(engineId: String, commandPatch: CdpCommandPatch) = object : CdpPatchProvider {
        override val engineId: String = engineId
        override fun createPatch(): CdpPatch = object : CdpPatch {
            override val commandPatch: CdpCommandPatch = commandPatch
        }
    }

    private class StubTransport : Transport {
        val sent = CopyOnWriteArrayList<String>()
        private val consumers = CopyOnWriteArrayList<Consumer<String>>()
        private var closed = false

        override val isOpen: Boolean get() = !closed

        override fun connect(uri: URI) {
            closed = false
        }

        override suspend fun send(message: String) {
            sent += message
        }

        override fun addMessageHandler(consumer: Consumer<String>) {
            consumers += consumer
        }

        override fun close() {
            closed = true
        }
    }

    private class StubTransportFactory : TransportFactory {
        val created = CopyOnWriteArrayList<Transport>()

        override fun create(uri: URI): Transport = StubTransport().also { created += it }
    }

    companion object {
        private const val CHROMIUM_ENGINE_ID = "chrome"

        /** The engine id of the provider declared in `META-INF/services` for tests. */
        private const val SERVICED_ENGINE_ID = "serviceloaded"

        /** A command frame the framework sends for real; patches below must keep its `id`. */
        private const val COMMAND_SAMPLE = """{"id":1,"method":"Page.enable","params":{}}"""

        /** A command frame on a multiplexed socket: its `sessionId` must survive the patch too. */
        private const val COMMAND_WITH_SESSION =
            """{"id":2,"method":"Runtime.callFunctionOn","params":{"functionDeclaration":"1"},"sessionId":"S1"}"""

        /** An event frame on a multiplexed socket. */
        private const val EVENT_WITH_SESSION =
            """{"method":"Target.detachedFromTarget","params":{},"sessionId":"S1"}"""

        private const val PARAMS = "\"params\":{}"
        private const val PARAMS_PATCHED = "\"params\":{\"patched\":true}"
        private const val PARAMS_FIRST = "\"params\":{\"pick\":\"first\"}"
        private const val PARAMS_SECOND = "\"params\":{\"pick\":\"second\"}"

        private val MAPPER = ObjectMapper()
    }
}
