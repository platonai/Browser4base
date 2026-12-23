package ai.platon.pulsar.chrome

import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.model.BrowserTab
import ai.platon.pulsar.api.model.ChromeVersion
import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.api.model.ProbeResult
import ai.platon.pulsar.chrome.protocol.transport.WebSocketChromeImpl
import ai.platon.pulsar.common.ResourceStatus
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.net.URI
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer

/**
 * Tests for the liveness-check contract of issue #29.
 *
 * `isConnected` must be a cheap state read (a readiness loop polls it every 150 ms), and an
 * explicit `probe(timeout)` must distinguish a busy browser from a gone one instead of
 * collapsing both into `false` — otherwise a health poll kills a live but momentarily slow
 * non-Chromium engine. `healthy()` must not hold the browser-wide monitor across its I/O, or
 * tab operations wait behind a network timeout.
 *
 * Everything here runs offline: the CDP transports are deterministic fakes.
 */
@DisplayName("browser liveness checks are cheap and bounded (issue #29)")
class PulsarBrowserProbeTest {

    companion object {
        private val MAPPER = ObjectMapper()
        private const val BROWSER_WS = "ws://127.0.0.1:9222/devtools/browser/probe-test"

        private fun newBrowser(chrome: ChromeService, key: String) =
            PulsarBrowser(BrowserId.external(key), chrome, BrowserSettings(), null)
    }

    /**
     * Deterministic browser-level CDP transport.
     *
     * When [reply] is `null` the command is accepted but never answered, which models a busy
     * engine whose socket is still open. When [reply] returns a frame, it is delivered from
     * inside `send`, i.e. without any separate delivery thread — the shape that deadlocked the
     * monitor-holding `healthy()`.
     */
    private class ProbeTransport(
        @Volatile override var isOpen: Boolean = true,
        private val reply: ((JsonNode) -> String?)? = null,
    ) : Transport {
        private var messageHandler: Consumer<String>? = null

        val sentMethods = CopyOnWriteArrayList<String>()

        override fun connect(uri: URI) {
            isOpen = true
        }

        override suspend fun send(message: String) {
            val node = MAPPER.readTree(message)
            sentMethods += node.get("method").asText()
            val response = reply?.invoke(node) ?: return
            messageHandler?.accept(response)
        }

        override fun addMessageHandler(consumer: Consumer<String>) {
            messageHandler = consumer
        }

        override fun close() {
            isOpen = false
        }
    }

    private class ProbeTransportFactory(private val create: () -> Transport) : TransportFactory {
        val creations = AtomicInteger()

        override fun create(uri: URI): Transport {
            creations.incrementAndGet()
            return create()
        }
    }

    /**
     * A browser service whose probe blocks for [probeDelayMillis], to observe whether a
     * concurrent tab operation is serialized behind it.
     */
    private class SlowProbeChromeService(private val probeDelayMillis: Long) : ChromeService {
        val probeStarted = CountDownLatch(1)

        override val isActive: Boolean get() = true
        override val version: ChromeVersion = ChromeVersion()
        override val host: String get() = "127.0.0.1"
        override val port: Int get() = 9222

        override fun canConnect(): Boolean = true

        override fun probe(timeout: Duration): ProbeResult {
            probeStarted.countDown()
            Thread.sleep(probeDelayMillis)
            return ProbeResult.ALIVE
        }

        override fun listTabs(): Array<BrowserTab> = arrayOf()

        override fun createTab(): BrowserTab = createTab("about:blank")

        override fun createTab(url: String): BrowserTab = BrowserTab().apply {
            id = "PROBE-TAB"
            type = BrowserTab.PAGE_TYPE
            this.url = url
        }

        override fun activateTab(tab: BrowserTab) = Unit

        override fun closeTab(tab: BrowserTab) = Unit

        override fun createDevTools(tab: BrowserTab, config: DevToolsConfig) =
            throw UnsupportedOperationException("not used in probe tests")

        override fun close() = Unit
    }

    private fun newWebSocketChrome(factory: TransportFactory) =
        WebSocketChromeImpl("127.0.0.1", 9222, BROWSER_WS, transportFactory = factory)

    @Test
    @DisplayName("isConnected reports transport state without opening a CDP connection")
    fun isConnectedPerformsNoIo() {
        val factory = ProbeTransportFactory { throw AssertionError("isConnected must not touch the network") }
        val chrome = newWebSocketChrome(factory)
        val browser = newBrowser(chrome, "probe-cheap-is-connected")
        try {
            val startedAt = System.nanoTime()
            repeat(1_000) { assertTrue(browser.isConnected, "an open service reports connected") }
            val elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000

            assertEquals(0, factory.creations.get(), "isConnected must not create a CDP transport")
            assertTrue(elapsedMillis < 100, "1,000 reads must stay cheap, took ${elapsedMillis}ms")
        } finally {
            browser.close()
        }
    }

    @Test
    @DisplayName("a transport that never answers yields UNRESPONSIVE, not CLOSED")
    fun silentTransportYieldsUnresponsive() {
        val factory = ProbeTransportFactory { ProbeTransport() }
        val browser = newBrowser(newWebSocketChrome(factory), "probe-unresponsive")
        try {
            val startedAt = System.currentTimeMillis()
            val result = browser.probe(Duration.ofMillis(150))
            val elapsedMillis = System.currentTimeMillis() - startedAt

            assertEquals(ProbeResult.UNRESPONSIVE, result, "a silent but open transport is busy, not dead")
            assertTrue(elapsedMillis >= 100, "the probe must actually wait for the reply, waited ${elapsedMillis}ms")
            assertTrue(elapsedMillis < 2_000, "the probe must honor the caller timeout, took ${elapsedMillis}ms")
            assertTrue(browser.isConnected, "a silent transport is still open")
        } finally {
            browser.close()
        }
    }

    @Test
    @DisplayName("healthy() reports a silent browser as gateway timeout instead of dead")
    fun healthyMapsUnresponsiveToGatewayTimeout() {
        val factory = ProbeTransportFactory { ProbeTransport() }
        val browser = newBrowser(newWebSocketChrome(factory), "probe-healthy-silent")
        try {
            val state = browser.healthy()

            assertFalse(state.isOK, "an unresponsive browser is not healthy")
            assertEquals(ResourceStatus.SC_GATEWAY_TIMEOUT, state.code, "unresponsive must not read as unavailable")
        } finally {
            browser.close()
        }
    }

    @Test
    @DisplayName("isConnected turns false as soon as the transport socket closes")
    fun isConnectedFollowsSocketState() {
        val transport = ProbeTransport()
        val factory = ProbeTransportFactory { transport }
        val browser = newBrowser(newWebSocketChrome(factory), "probe-socket-state")
        try {
            assertTrue(browser.isConnected, "precondition: the service is open")
            assertEquals(ProbeResult.UNRESPONSIVE, browser.probe(Duration.ofMillis(50)))

            transport.close()

            assertFalse(browser.isConnected, "a closed transport must be reported without I/O")
            assertEquals(ProbeResult.CLOSED, browser.probe(Duration.ofMillis(50)))
        } finally {
            browser.close()
        }
    }

    @Test
    @DisplayName("a closed service yields CLOSED without performing I/O")
    fun closedServiceYieldsClosed() {
        val factory = ProbeTransportFactory { throw AssertionError("a closed service must not open a transport") }
        val chrome = newWebSocketChrome(factory)
        chrome.close()

        assertFalse(chrome.isConnected, "a closed service is not connected")
        assertEquals(ProbeResult.CLOSED, chrome.probe(Duration.ofMillis(50)))
        assertEquals(0, factory.creations.get())
    }

    @Test
    @DisplayName("healthy() does not hold the browser monitor across the probe")
    fun healthyDoesNotBlockTabOperations() {
        val chrome = SlowProbeChromeService(probeDelayMillis = 600)
        val browser = newBrowser(chrome, "probe-monitor")
        val health = Thread { browser.healthy() }
        health.isDaemon = true
        try {
            health.start()
            assertTrue(chrome.probeStarted.await(5, TimeUnit.SECONDS), "precondition: the probe is in flight")

            val startedAt = System.currentTimeMillis()
            browser.createTab("about:blank")
            val elapsedMillis = System.currentTimeMillis() - startedAt

            assertTrue(elapsedMillis < 300, "createTab must not wait for the probe, waited ${elapsedMillis}ms")
        } finally {
            health.join(5_000)
            browser.close()
        }
    }

    @Test
    @DisplayName("healthy() answers when the transport replies without a delivery thread")
    fun healthyDoesNotDeadlockOnInlineDelivery() {
        val factory = ProbeTransportFactory {
            ProbeTransport { node -> """{"id":${node.get("id").asLong()},"result":{"product":"Chrome/120"}}""" }
        }
        val browser = newBrowser(newWebSocketChrome(factory), "probe-inline-delivery")
        try {
            val startedAt = System.currentTimeMillis()
            val state = browser.healthy()
            val elapsedMillis = System.currentTimeMillis() - startedAt

            assertTrue(state.isOK, "a browser answering inline is healthy: ${state.message}")
            assertTrue(elapsedMillis < 2_000, "healthy() must not park on a monitor, took ${elapsedMillis}ms")
            assertEquals(ProbeResult.ALIVE, browser.probe(Duration.ofMillis(500)))
        } finally {
            browser.close()
        }
    }
}
