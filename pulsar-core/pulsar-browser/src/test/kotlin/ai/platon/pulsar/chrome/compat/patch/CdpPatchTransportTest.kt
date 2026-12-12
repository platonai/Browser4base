package ai.platon.pulsar.chrome.compat.patch

import ai.platon.pulsar.chrome.Transport
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

/**
 * The transport boundary is the single application point of an engine's CDP patch: outbound
 * commands and inbound events are repaired there, and nothing else is touched.
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("An engine CDP patch repairs frames at the transport boundary")
class CdpPatchTransportTest {

    private val patch = object : CdpPatch {
        override val commandPatch = CdpCommandPatch { it.replace("BROKEN_COMMAND", "FIXED_COMMAND") }
        override val eventPatch = CdpEventPatch { it.replace("MISSING_FIELD", "\"initialPriority\":\"Medium\"") }
    }

    @Test
    @DisplayName("outbound commands are repaired and unrelated frames are forwarded unchanged")
    fun patchesOutboundCommands() = runBlocking {
        val delegate = RecordingTransport()
        val transport = CdpPatchTransport(delegate, patch)

        transport.send("""{"id":1,"method":"Runtime.callFunctionOn","params":{"functionDeclaration":"BROKEN_COMMAND"}}""")
        transport.send("""{"id":2,"method":"Page.enable","params":{}}""")

        val sent = delegate.sent.toList()
        assertEquals(2, sent.size)
        assertTrue(sent[0].contains("FIXED_COMMAND"), "the command must be repaired: ${sent[0]}")
        assertFalse(sent[0].contains("BROKEN_COMMAND"))
        assertEquals("""{"id":2,"method":"Page.enable","params":{}}""", sent[1])
    }

    @Test
    @DisplayName("inbound events are repaired and responses are forwarded unchanged")
    fun patchesInboundEvents() {
        val delegate = RecordingTransport()
        val transport = CdpPatchTransport(delegate, patch)
        val received = mutableListOf<String>()
        transport.addMessageHandler(Consumer { received += it })

        delegate.push("""{"method":"Network.requestWillBeSent","params":{"MISSING_FIELD"}}""")
        delegate.push("""{"id":1,"result":{}}""")

        assertEquals(2, received.size)
        assertTrue(received[0].contains("\"initialPriority\":\"Medium\""), "the event must be repaired: ${received[0]}")
        assertFalse(received[0].contains("MISSING_FIELD"))
        assertEquals("""{"id":1,"result":{}}""", received[1])
    }

    @Test
    @DisplayName("the connection lifecycle is delegated unchanged")
    fun delegatesTheConnectionLifecycle() = runBlocking {
        val delegate = RecordingTransport()
        val transport = CdpPatchTransport(delegate, patch)

        assertTrue(transport.isOpen)
        transport.connect(URI.create("ws://127.0.0.1:9222/devtools/page/1"))
        assertEquals(listOf(URI.create("ws://127.0.0.1:9222/devtools/page/1")), delegate.connected)
        assertTrue(transport.reconnect())
        assertEquals(1, delegate.reconnects)

        transport.close()
        assertFalse(transport.isOpen)
        assertTrue(delegate.closed)
    }

    @Test
    @DisplayName("a patch that throws forwards the raw frame instead of losing it")
    fun forwardsTheRawFrameWhenThePatchFails() = runBlocking {
        val delegate = RecordingTransport()
        val failing = object : CdpPatch {
            override val commandPatch = CdpCommandPatch { error("boom") }
            override val eventPatch = CdpEventPatch { error("boom") }
        }
        val transport = CdpPatchTransport(delegate, failing)

        transport.send("""{"id":1,"method":"Page.enable"}""")
        val received = mutableListOf<String>()
        transport.addMessageHandler(Consumer { received += it })
        delegate.push("""{"id":1,"result":{}}""")

        assertEquals(listOf("""{"id":1,"method":"Page.enable"}"""), delegate.sent.toList())
        assertEquals(listOf("""{"id":1,"result":{}}"""), received)
    }

    @Test
    @DisplayName("a patch result that rewrites a routing field is discarded on the spot")
    fun discardsARoutingBreakingResult() {
        val delegate = RecordingTransport()
        val transport = CdpPatchTransport(delegate, object : CdpPatch {
            override val eventPatch = CdpEventPatch { it.replace("\"S1\"", "\"S2\"") }
        })
        val received = mutableListOf<String>()
        transport.addMessageHandler(Consumer { received += it })
        val frame = """{"method":"Target.detachedFromTarget","params":{},"sessionId":"S1"}"""

        delegate.push(frame)

        // The multiplexer routes on sessionId: a rewritten one would deliver the frame nowhere.
        assertEquals(listOf(frame), received)
    }

    @Test
    @DisplayName("a rewritten outbound sessionId is discarded, a rewritten method is forwarded")
    fun keepsTheOutboundRoutingEnvelopeStable() = runBlocking {
        val delegate = RecordingTransport()
        val patch = object : CdpPatch {
            override val commandPatch = CdpCommandPatch { frame ->
                frame.replace("\"S1\"", "\"S2\"").replace("\"Page.enable\"", "\"Page.navigate\"")
            }
        }
        val transport = CdpPatchTransport(delegate, patch)
        val withSession = """{"id":2,"method":"Page.enable","params":{},"sessionId":"S1"}"""
        val plain = """{"id":3,"method":"Page.enable","params":{}}"""

        transport.send(withSession)
        transport.send(plain)

        // sessionId must reach the engine unchanged; method is the one field a command may rewrite.
        assertEquals(withSession, delegate.sent[0])
        assertEquals("""{"id":3,"method":"Page.navigate","params":{}}""", delegate.sent[1])
    }

    @Test
    @DisplayName("a patch result that is not valid JSON is discarded")
    fun discardsAnInvalidResult() = runBlocking {
        val delegate = RecordingTransport()
        val transport = CdpPatchTransport(delegate, object : CdpPatch {
            override val commandPatch = CdpCommandPatch { "not json" }
        })
        val frame = """{"id":1,"method":"Page.enable","params":{}}"""

        transport.send(frame)

        assertEquals(listOf(frame), delegate.sent.toList())
    }

    /** A transport that records frames and lets the test push inbound frames. */
    private class RecordingTransport : Transport {
        val sent = CopyOnWriteArrayList<String>()
        val connected = CopyOnWriteArrayList<URI>()
        private val consumers = CopyOnWriteArrayList<Consumer<String>>()

        var reconnects = 0
        var closed = false

        override val isOpen: Boolean get() = !closed

        override fun connect(uri: URI) {
            connected += uri
            closed = false
        }

        override suspend fun send(message: String) {
            sent += message
        }

        override fun addMessageHandler(consumer: Consumer<String>) {
            consumers += consumer
        }

        override suspend fun reconnect(): Boolean {
            reconnects++
            closed = false
            return true
        }

        override fun close() {
            closed = true
        }

        fun push(text: String) {
            consumers.forEach { it.accept(text) }
        }
    }
}
