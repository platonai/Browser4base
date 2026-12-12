package ai.platon.pulsar.chrome.protocol

import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.metrics.CdpMetrics
import ai.platon.pulsar.chrome.protocol.transport.ChromeDevToolsImpl
import com.codahale.metrics.MetricRegistry
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

/**
 * Issue #16: the six `remoteDevTools` call sites in [DirectChromeProtocol] must all be
 * instrumented, including the event subscription.
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("every DirectChromeProtocol CDP call site is instrumented")
class DirectChromeProtocolMetricsTest {

    private val registry = MetricRegistry()

    @BeforeEach
    fun setUp() {
        CdpMetrics.uninstall()
        CdpMetrics.install(registry)
    }

    @AfterEach
    fun tearDown() {
        CdpMetrics.uninstall()
    }

    @Test
    @DisplayName("commands, list commands, event subscriptions and raw commands are all metered")
    fun allSixCallSitesAreMetered() = runBlocking {
        // One transport per channel: ChromeDevToolsImpl registers its dispatcher on both, and a
        // shared instance would deliver every response twice.
        val devTools = ChromeDevToolsImpl(AutoRespondingTransport(), AutoRespondingTransport(), DevToolsConfig())
        val protocol = DirectChromeProtocol(devTools)
        try {
            protocol.pageEnable()                                  // command()
            runCatching { protocol.getFrameTree() }                // command<T>()
            runCatching { protocol.getAttributes(1) }              // listCommand()
            runCatching { protocol.getContentQuads(1) }            // nestedListCommand()
            protocol.onDocumentOpened { }                          // addEventListener()
            runCatching { protocol.executeCdpCommand("Runtime.evaluate", null) } // invoke()

            assertEquals(1, total("Page.enable"))
            assertEquals(1, total("Page.getFrameTree"))
            assertEquals(1, total("DOM.getAttributes"))
            assertEquals(1, total("DOM.getContentQuads"))
            assertEquals(1, registry.meter("cdp.event.subscribe.total.Page.documentOpened").count)
            assertEquals(1, total("Runtime.evaluate"))
            // Page.enable deserializes into EmptyResult and succeeds: duration and total are paired and no
            // error is recorded. The other responses depend on the requested type; their timers
            // must exist either way, which is what proves the call site is instrumented.
            assertTrue(registry.meters.keys.none { it.startsWith("cdp.call.errors.Page.enable") })
            listOf(
                "Page.enable",
                "Page.getFrameTree",
                "DOM.getAttributes",
                "DOM.getContentQuads",
                "Runtime.evaluate",
            ).forEach { method ->
                assertEquals(1, registry.timer("cdp.call.duration.$method").count, method)
            }
            assertEquals(1, registry.timer("cdp.event.subscribe.duration.Page.documentOpened").count)
            assertEquals(0, CdpMetrics.inflight)
        } finally {
            protocol.close()
        }
    }

    private fun total(method: String): Long = registry.meter("cdp.call.total.$method").count

    /**
     * A transport that answers every request with an empty result, i.e. a deterministic stand-in
     * for a browser. Some responses do not deserialize into the requested type; those calls throw
     * and still have to be counted.
     */
    private class AutoRespondingTransport : Transport {
        private val consumers = CopyOnWriteArrayList<Consumer<String>>()

        @Volatile
        private var open = true

        override val isOpen: Boolean get() = open

        override fun connect(uri: URI) {
            open = true
        }

        override suspend fun send(message: String) {
            val id = runCatching { MAPPER.readTree(message)["id"]?.asLong() }.getOrNull() ?: return
            val response = MAPPER.createObjectNode()
            response.put("id", id)
            response.set<JsonNode>("result", MAPPER.createObjectNode())
            push(response.toString())
        }

        override fun addMessageHandler(consumer: Consumer<String>) {
            consumers += consumer
        }

        override fun close() {
            open = false
        }

        fun push(text: String) {
            consumers.forEach { it.accept(text) }
        }

        companion object {
            private val MAPPER = ObjectMapper()
        }
    }
}
