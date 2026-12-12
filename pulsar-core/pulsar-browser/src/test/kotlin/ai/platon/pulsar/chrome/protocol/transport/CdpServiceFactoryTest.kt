package ai.platon.pulsar.chrome.protocol.transport

import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.model.CdpEndpoint
import ai.platon.pulsar.api.model.CdpTransportMode
import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.TransportFactory
import ai.platon.pulsar.chrome.createDevToolsService
import ai.platon.pulsar.chrome.createTransport
import ai.platon.pulsar.chrome.provider.ChromeServiceProviders
import ai.platon.pulsar.chrome.util.ChromeIOException
import ai.platon.pulsar.common.config.MutableConfig
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

/**
 * Issue #20: the public construction path (transport factory, provider registry) and the
 * browser/page routing of a real [ChromeDevToolsImpl] over a single-socket multiplexer.
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("CDP services are built from public seams and route per domain")
class CdpServiceFactoryTest {

    private val mapper = ObjectMapper()

    @Test
    @DisplayName("createTransport delegates to the supplied factory")
    fun createTransportDelegatesToTheFactory() {
        val requested = mutableListOf<URI>()
        val factory = object : TransportFactory {
            override fun create(uri: URI): Transport {
                requested += uri
                return AutoRespondingTransport()
            }
        }
        val uri = URI.create("ws://127.0.0.1:9222/devtools/browser/abc")

        val transport = createTransport(uri, factory)

        assertEquals(listOf(uri), requested)
        assertTrue(transport.isOpen)
    }

    @Test
    @DisplayName("each transport mode resolves to its own provider")
    fun eachTransportModeResolvesToItsProvider() {
        val settings = BrowserSettings(MutableConfig())

        val http = ChromeServiceProviders.create(CdpEndpoint.of("localhost", 9222), settings)
        assertTrue(http is ChromeImpl, "HTTP must keep Chromium discovery, got ${http.javaClass.name}")

        val socket = ChromeServiceProviders.create(
            CdpEndpoint.of("ws://127.0.0.1:9222/devtools/browser/abc", CdpTransportMode.BROWSER_WS),
            settings,
        )
        assertTrue(socket is WebSocketChromeImpl, "BROWSER_WS must use the browser socket, got ${socket.javaClass.name}")

        // A socket mode without a URL is a configuration error, not a silent fallback to HTTP.
        assertThrows<IllegalArgumentException> {
            ChromeServiceProviders.create(
                CdpEndpoint("127.0.0.1", 9222, null, null, CdpTransportMode.BROWSER_WS),
                settings,
            )
        }
        runCatching { socket.close() }
    }

    @Test
    @DisplayName("Target commands stay on the browser channel, page commands carry the session id")
    fun chromeDevToolsRoutesTargetAndPageCommands() = runBlocking {
        val transport = AutoRespondingTransport()
        val mux = CdpConnectionMux(transport)
        val devTools = ChromeDevToolsImpl(mux.browserChannel(), mux.sessionChannel("S1"), DevToolsConfig())

        devTools.invoke("Target.getTargets", null, JsonNode::class)
        devTools.invoke("Page.enable", null, JsonNode::class)

        val sent = transport.sent.map { mapper.readTree(it) }
        assertEquals(2, sent.size)
        assertEquals("Target.getTargets", sent[0]["method"].asText())
        assertNull(sent[0]["sessionId"], "a Target command must be served by the browser process")
        assertEquals("Page.enable", sent[1]["method"].asText())
        assertEquals("S1", sent[1]["sessionId"].asText())

        devTools.close()
    }

    @Test
    @DisplayName("the single-session overload carries its fixed session id and keeps the transport")
    fun singleSessionOverloadCarriesItsSessionId(): Unit = runBlocking {
        val transport = AutoRespondingTransport()
        val devTools = createDevToolsService(transport, "S9")

        devTools.invoke("Page.enable", null, JsonNode::class)

        assertEquals("S9", transport.sent.map { mapper.readTree(it) }.single()["sessionId"].asText())

        devTools.close()
        assertTrue(transport.isOpen, "the caller keeps ownership of a borrowed transport")
        assertThrows<ChromeIOException> {
            runBlocking { devTools.invoke("Page.enable", null, JsonNode::class) }
        }
    }

    /**
     * A transport that answers every request immediately, i.e. a deterministic stand-in for a
     * browser that speaks the same single socket.
     */
    private class AutoRespondingTransport : Transport {
        private val consumers = CopyOnWriteArrayList<Consumer<String>>()
        val sent = CopyOnWriteArrayList<String>()

        @Volatile
        private var open = true

        override val isOpen: Boolean get() = open

        override fun connect(uri: URI) {
            open = true
        }

        override suspend fun send(message: String) {
            sent += message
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
