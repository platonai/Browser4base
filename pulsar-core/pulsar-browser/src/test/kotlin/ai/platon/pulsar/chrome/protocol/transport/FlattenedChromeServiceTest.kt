package ai.platon.pulsar.chrome.protocol.transport

import ai.platon.pulsar.api.model.BrowserTab
import ai.platon.pulsar.api.model.CdpTransportMode
import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.api.model.ProbeResult
import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.TransportFactory
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.net.URI
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

/**
 * Issue #20: the flattened mode keeps one socket and one `sessionId` per tab. A discarded tab
 * must detach its session, and a dead socket must be rebuilt instead of being reused through a
 * detached client.
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("the flattened chrome service keeps tab sessions in sync")
class FlattenedChromeServiceTest {

    private val mapper = ObjectMapper()

    @Test
    @DisplayName("discardDevTools detaches the session and the next createDevTools re-attaches")
    fun discardDetachesTheSession() {
        val factory = ScriptedTransportFactory()
        val chrome = chrome(factory)
        try {
            val first = chrome.createDevTools(tab(), DevToolsConfig())
            assertEquals(1, factory.created.size)
            val attach = factory.created[0].frames("Target.attachToTarget").single()
            assertEquals(TARGET_ID, attach["params"]["targetId"].asText())
            assertTrue(attach["params"]["flatten"].asBoolean())

            chrome.discardDevTools(tab())

            val detach = factory.created[0].frames("Target.detachFromTarget").single()
            assertEquals(SESSION_ID, detach["params"]["sessionId"].asText())
            assertFalse(first.isOpen)

            val second = chrome.createDevTools(tab(), DevToolsConfig())
            assertNotSame(first, second, "a discarded client must not be handed out again")
            assertEquals(2, factory.created[0].frames("Target.attachToTarget").size)
        } finally {
            chrome.close()
        }
    }

    @Test
    @DisplayName("closeTab detaches the session before it closes the target")
    fun closeTabDetachesAndClosesTheTarget() {
        val factory = ScriptedTransportFactory()
        val chrome = chrome(factory)
        try {
            chrome.createDevTools(tab(), DevToolsConfig())

            chrome.closeTab(tab())

            val transport = factory.created.single()
            assertEquals(
                SESSION_ID,
                transport.frames("Target.detachFromTarget").single()["params"]["sessionId"].asText(),
            )
            assertEquals(TARGET_ID, transport.frames("Target.closeTarget").single()["params"]["targetId"].asText())
        } finally {
            chrome.close()
        }
    }

    @Test
    @DisplayName("a dead socket is rebuilt instead of reusing a detached client")
    fun aDeadSocketIsRebuilt() {
        val factory = ScriptedTransportFactory()
        val chrome = chrome(factory)
        try {
            val first = chrome.createDevTools(tab(), DevToolsConfig())
            assertTrue(first.isOpen)

            // The engine drops the socket; nobody calls reconnect() first.
            factory.created[0].close()
            assertFalse(first.isOpen, "a client of a dead socket must report itself closed")

            val second = chrome.createDevTools(tab(), DevToolsConfig())

            assertNotSame(first, second)
            assertTrue(second.isOpen)
            assertEquals(2, factory.created.size, "the shared socket must be reopened")
            assertEquals(1, factory.created[1].frames("Target.attachToTarget").size)
        } finally {
            chrome.close()
        }
    }

    @Test
    @DisplayName("probe reports CLOSED on a dead flattened socket without rebuilding it")
    fun probeOnDeadSocketDoesNotRebuild() {
        val factory = ScriptedTransportFactory()
        val chrome = chrome(factory)
        try {
            val first = chrome.createDevTools(tab(), DevToolsConfig())
            factory.created[0].close()
            assertFalse(first.isOpen)

            assertEquals(ProbeResult.CLOSED, chrome.probe(Duration.ofMillis(500)))
            assertEquals(1, factory.created.size, "a probe must not open a new socket or drop cached clients")
        } finally {
            chrome.close()
        }
    }

    private fun chrome(factory: TransportFactory) = WebSocketChromeImpl(
        host = "127.0.0.1",
        port = PORT,
        browserWebSocketUrl = "ws://127.0.0.1:$PORT/devtools/browser/abc",
        cdpTransportMode = CdpTransportMode.BROWSER_WS_FLATTEN,
        transportFactory = factory,
    )

    private fun tab() = BrowserTab().apply {
        id = TARGET_ID
        type = BrowserTab.PAGE_TYPE
        url = "about:blank"
    }

    /** Creates one scripted socket per call, so a rebuilt connection is observable. */
    private class ScriptedTransportFactory : TransportFactory {
        val created = CopyOnWriteArrayList<ScriptedTransport>()

        override fun create(uri: URI): Transport = ScriptedTransport().also { created += it }
    }

    private class ScriptedTransport : Transport {
        private val consumers = CopyOnWriteArrayList<Consumer<String>>()
        private val sentFrames = CopyOnWriteArrayList<String>()
        private val mapper = ObjectMapper()

        @Volatile
        private var open = true

        override val isOpen: Boolean get() = open

        override fun connect(uri: URI) {
            open = true
        }

        override suspend fun send(message: String) {
            sentFrames += message
            val node = mapper.readTree(message)
            val id = node["id"]?.asLong() ?: return
            val result = mapper.createObjectNode()
            if (node["method"]?.asText() == "Target.attachToTarget") {
                result.put("sessionId", SESSION_ID)
            }
            val response = mapper.createObjectNode()
            response.put("id", id)
            response.set<JsonNode>("result", result)
            push(response.toString())
        }

        override fun addMessageHandler(consumer: Consumer<String>) {
            consumers += consumer
        }

        override fun close() {
            open = false
        }

        fun frames(method: String): List<JsonNode> =
            sentFrames.map { mapper.readTree(it) }.filter { it["method"]?.asText() == method }

        private fun push(text: String) {
            consumers.forEach { it.accept(text) }
        }
    }

    private companion object {
        private const val TARGET_ID = "T1"
        private const val SESSION_ID = "S1"
        private const val PORT = 9333
    }
}
