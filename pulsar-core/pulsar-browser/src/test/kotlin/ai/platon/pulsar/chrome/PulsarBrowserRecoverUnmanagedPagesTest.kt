package ai.platon.pulsar.chrome

import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.BrowserProtocol
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.model.BrowserTab
import ai.platon.pulsar.api.model.ChromeVersion
import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.chrome.protocol.transport.ChromeDevToolsImpl
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer

/**
 * Tests for the per-target WebSocket validation added to
 * [PulsarBrowser.recoverUnmanagedPages] (issue #18).
 *
 * After `attach --cdp`, Chrome can report page targets whose per-target
 * WebSocket accepts the handshake (`isOpen == true`) but never dispatches CDP
 * commands to the renderer. Registering such a target leaves a dead driver in
 * the drivers map and every later call on it blocks for the transport-level
 * `readTimeout` (~30 s). Recovery must therefore ping the target before
 * registering it, retry dead targets with a backoff, and never leak the closed
 * devtools client into the browser's per-tab cache.
 *
 * Everything here runs offline: the CDP transports are deterministic fakes and
 * the browser service is a fake [ChromeService], so no Chrome, network or
 * external service is involved.
 */
@DisplayName("recoverUnmanagedPages validates the per-target WebSocket before registering drivers")
class PulsarBrowserRecoverUnmanagedPagesTest {

    companion object {
        private val MAPPER = ObjectMapper()

        private fun pageTab(id: String, url: String) = BrowserTab().apply {
            this.id = id
            this.type = BrowserTab.PAGE_TYPE
            this.url = url
            this.title = id
        }
    }

    /**
     * Deterministic per-target CDP transport.
     *
     * - `responds = false` models the attach-mode failure: the socket is open and
     *   the command is accepted, but Chrome never answers.
     * - `responds = true` answers every command **asynchronously** after
     *   [responseDelayMillis], like a real WebSocket round trip.
     *
     * [gate] blocks the reply until the test releases it, which makes "the browser closes
     * while the probe is in flight" deterministic; `cancelPendingOnClose = false` keeps a
     * delayed reply alive across close(), so a genuinely late answer can be observed.
     */
    private class FakeTransport(
        private val responds: Boolean,
        private val responseDelayMillis: Long = 0,
        private val gate: CompletableDeferred<Unit>? = null,
        private val cancelPendingOnClose: Boolean = true,
        private val onCommand: ((String) -> Unit)? = null,
    ) : Transport {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        @Volatile
        override var isOpen: Boolean = true

        private var messageHandler: Consumer<String>? = null

        val sentMethods = CopyOnWriteArrayList<String>()
        val responseDelivered = CompletableDeferred<Unit>()
        private val closeCalls = AtomicInteger()

        val closeCount: Int get() = closeCalls.get()

        override fun connect(uri: URI) {
            isOpen = true
        }

        override suspend fun send(message: String) {
            val node = MAPPER.readTree(message)
            val method = node.get("method").asText()
            sentMethods += method
            onCommand?.invoke(method)
            if (!responds) return

            val response = """{"id":${node.get("id").asLong()},"result":{}}"""
            scope.launch {
                gate?.await()
                if (responseDelayMillis > 0) {
                    delay(responseDelayMillis)
                }
                messageHandler?.accept(response)
                responseDelivered.complete(Unit)
            }
        }

        override fun addMessageHandler(consumer: Consumer<String>) {
            messageHandler = consumer
        }

        override fun close() {
            closeCalls.incrementAndGet()
            isOpen = false
            if (cancelPendingOnClose) {
                // Cancel pending asynchronous replies so a late response cannot fire after
                // the owning test has finished.
                scope.cancel()
            }
        }
    }

    /**
     * A browser service that reports [tabs] and hands out [ChromeDevToolsImpl]
     * instances over [FakeTransport]s, caching them per tab id exactly like
     * [WebSocketChromeImpl]. Only targets in [responsiveTabIds] answer CDP commands.
     */
    private class FakeChromeService(
        var tabs: List<BrowserTab>,
        private val responsiveTabIds: Set<String>,
        private val responseDelayMillis: Long = 0,
        private val gate: CompletableDeferred<Unit>? = null,
        private val cancelPendingOnClose: Boolean = true,
    ) : ChromeService {

        val createdDevToolsFor = CopyOnWriteArrayList<String>()
        val discardedDevToolsFor = CopyOnWriteArrayList<String>()
        val closedTabs = CopyOnWriteArrayList<String>()

        /** Completed as soon as a per-target transport sees the recovery probe on the wire. */
        val probeStarted = CompletableDeferred<Unit>()

        private val devToolsCache = ConcurrentHashMap<String, ChromeDevToolsService>()
        private val transports = CopyOnWriteArrayList<Pair<String, FakeTransport>>()

        override val isActive: Boolean get() = true
        override val version: ChromeVersion = ChromeVersion()
        override val host: String get() = "127.0.0.1"
        override val port: Int get() = 9222

        override fun canConnect(): Boolean = true

        override fun listTabs(): Array<BrowserTab> = tabs.toTypedArray()

        override fun createTab(): BrowserTab = throw UnsupportedOperationException("not used in recover tests")

        override fun createTab(url: String): BrowserTab =
            throw UnsupportedOperationException("not used in recover tests")

        override fun activateTab(tab: BrowserTab) = Unit

        override fun closeTab(tab: BrowserTab) {
            closedTabs += tab.id
        }

        override fun createDevTools(tab: BrowserTab, config: DevToolsConfig): ChromeDevToolsService {
            createdDevToolsFor += tab.id
            return devToolsCache.computeIfAbsent(tab.id) {
                val targetTransport = FakeTransport(
                    responds = tab.id in responsiveTabIds,
                    responseDelayMillis = responseDelayMillis,
                    gate = gate,
                    cancelPendingOnClose = cancelPendingOnClose,
                    onCommand = { method -> if (method == "Page.getFrameTree") probeStarted.complete(Unit) }
                )
                transports += tab.id to targetTransport
                ChromeDevToolsImpl(FakeTransport(false), targetTransport, config)
            }
        }

        override fun discardDevTools(tab: BrowserTab) {
            discardedDevToolsFor += tab.id
            devToolsCache.remove(tab.id)?.runCatching { close() }
        }

        override fun close() = Unit

        /** All per-target transports ever opened for [tabId], oldest first. */
        fun targetTransportsOf(tabId: String): List<FakeTransport> =
            transports.filter { it.first == tabId }.map { it.second }
    }

    private fun newBrowser(chrome: ChromeService, externalKey: String) =
        PulsarBrowser(BrowserId.external(externalKey), chrome, BrowserSettings(), null)

    @Test
    @DisplayName("a tab whose per-target WebSocket never responds is not registered")
    fun deadTargetIsNotRegistered() {
        val chrome = FakeChromeService(listOf(pageTab("DEAD", "https://example.com/dead")), emptySet())
        val browser = newBrowser(chrome, "recover-unmanaged-dead")
        try {
            browser.recoverUnmanagedPages()

            assertTrue(browser.drivers.isEmpty(), "a dead target must not enter the drivers map")

            val transport = chrome.targetTransportsOf("DEAD").single()
            assertEquals(
                listOf("Page.getFrameTree"),
                transport.sentMethods,
                "the dead target must only be pinged — never driven (no Page.navigate/stopLoading)"
            )
            assertEquals(1, transport.closeCount, "the dead per-target WebSocket must be closed")
            assertEquals(
                listOf("DEAD"),
                chrome.discardedDevToolsFor,
                "the closed devtools client must be evicted from the per-tab cache"
            )
            assertEquals(1, browser.consecutiveProbeFailures("DEAD"))
        } finally {
            browser.close()
        }
    }

    @Test
    @DisplayName("a tab that answers asynchronously is registered as a recovered driver")
    fun responsiveTargetIsRegistered() {
        val chrome = FakeChromeService(
            listOf(pageTab("LIVE", "https://example.com/live")),
            setOf("LIVE"),
            responseDelayMillis = 120
        )
        val browser = newBrowser(chrome, "recover-unmanaged-live")
        try {
            browser.recoverUnmanagedPages()

            val driver = browser.drivers["LIVE"]
            assertTrue(driver is PulsarWebDriver, "the live target must be registered")
            driver as PulsarWebDriver
            assertTrue(driver.isRecovered, "a driver created by recovery must be marked recovered")
            assertEquals("https://example.com/live", driver.chromeTab.url)
            assertEquals(0, browser.consecutiveProbeFailures("LIVE"))
        } finally {
            browser.close()
        }
    }

    @Test
    @DisplayName("only the responsive targets are registered when dead and live tabs are mixed")
    fun mixedTargetsRegisterOnlyResponsiveOnes() {
        val tabs = listOf(
            pageTab("DEAD-1", "https://example.com/dead-1"),
            pageTab("LIVE-1", "https://example.com/live-1"),
        )
        val chrome = FakeChromeService(tabs, setOf("LIVE-1"), responseDelayMillis = 60)
        val browser = newBrowser(chrome, "recover-unmanaged-mixed")
        try {
            browser.recoverUnmanagedPages()

            assertEquals(setOf("LIVE-1"), browser.drivers.keys)
        } finally {
            browser.close()
        }
    }

    @Test
    @DisplayName("a response that arrives after the probe timeout is ignored")
    fun lateResponseAfterTimeoutIsIgnored() {
        // Answers 1.5 s late: the 1 s probe has already given up and closed the socket.
        // The fake keeps the pending reply alive across close(), so the late answer is
        // really delivered after the timeout instead of being cancelled by the test fake.
        val chrome = FakeChromeService(
            listOf(pageTab("SLOW", "https://example.com/slow")),
            setOf("SLOW"),
            responseDelayMillis = 1_500,
            cancelPendingOnClose = false
        )
        val browser = newBrowser(chrome, "recover-unmanaged-slow")
        try {
            browser.recoverUnmanagedPages()

            val transport = chrome.targetTransportsOf("SLOW").single()
            // Wait until the late reply actually hit the (already closed) dispatcher.
            runBlocking { withTimeout(5_000) { transport.responseDelivered.await() } }

            assertTrue(browser.drivers.isEmpty(), "a late answer must not register a driver")
            assertEquals(1, browser.consecutiveProbeFailures("SLOW"))
        } finally {
            browser.close()
        }
    }

    @Test
    @DisplayName("a dead tab is not re-probed while its backoff window is open")
    fun deadTargetIsNotReprobedWhileBackingOff() {
        val chrome = FakeChromeService(listOf(pageTab("DEAD", "https://example.com/dead")), emptySet())
        val browser = newBrowser(chrome, "recover-unmanaged-backoff")
        try {
            browser.recoverUnmanagedPages()
            browser.recoverUnmanagedPages()

            assertEquals(
                listOf("DEAD"),
                chrome.createdDevToolsFor,
                "a dead target must not be re-probed before the backoff expires"
            )
            assertEquals(1, chrome.targetTransportsOf("DEAD").size)
            assertEquals(1, browser.consecutiveProbeFailures("DEAD"))
        } finally {
            browser.close()
        }
    }

    @Test
    @DisplayName("a dead tab is retried once the backoff expires, over a fresh devtools client")
    fun deadTargetIsRetriedAfterBackoff() {
        val chrome = FakeChromeService(listOf(pageTab("DEAD", "https://example.com/dead")), emptySet())
        val browser = newBrowser(chrome, "recover-unmanaged-retry")
        try {
            browser.recoverUnmanagedPages()
            assertEquals(1, browser.consecutiveProbeFailures("DEAD"))

            // Let the first backoff window expire, then recover again.
            Thread.sleep(PulsarBrowser.PAGE_PROBE_BACKOFF_BASE.toMillis() + 150)
            browser.recoverUnmanagedPages()

            assertEquals(2, browser.consecutiveProbeFailures("DEAD"), "the tab must be probed again")
            val transports = chrome.targetTransportsOf("DEAD")
            assertEquals(
                2, transports.size,
                "the retry must open a fresh client instead of reusing the closed one"
            )
            assertEquals(listOf("Page.getFrameTree"), transports.last().sentMethods)
            assertTrue(browser.drivers.isEmpty())
        } finally {
            browser.close()
        }
    }

    @Test
    @DisplayName("probe failure state is pruned for tabs Chrome no longer reports")
    fun probeFailureStateIsPruned() {
        val chrome = FakeChromeService(listOf(pageTab("DEAD", "https://example.com/dead")), emptySet())
        val browser = newBrowser(chrome, "recover-unmanaged-prune")
        try {
            browser.recoverUnmanagedPages()
            assertEquals(1, browser.consecutiveProbeFailures("DEAD"))

            // The tab was closed in Chrome: the recovery state must not outlive it.
            chrome.tabs = emptyList()
            browser.recoverUnmanagedPages()

            assertEquals(0, browser.consecutiveProbeFailures("DEAD"))
        } finally {
            browser.close()
        }
    }

    @Test
    @DisplayName("probe failure state is cleared when the browser closes")
    fun probeFailureStateIsClearedOnClose() {
        val chrome = FakeChromeService(listOf(pageTab("DEAD", "https://example.com/dead")), emptySet())
        val browser = newBrowser(chrome, "recover-unmanaged-close")
        browser.recoverUnmanagedPages()
        assertEquals(1, browser.consecutiveProbeFailures("DEAD"))

        browser.close()

        assertEquals(0, browser.consecutiveProbeFailures("DEAD"))
    }

    @Test
    @DisplayName("a recovered driver is linked to its opener, like a normally created one")
    fun recoveredDriverIsLinkedToItsOpener() {
        val parentTab = pageTab("PARENT", "https://example.com/parent")
        val childTab = pageTab("CHILD", "https://example.com/child").apply { parentId = "PARENT" }
        val chrome = FakeChromeService(listOf(parentTab, childTab), setOf("PARENT", "CHILD"))
        val browser = newBrowser(chrome, "recover-unmanaged-tree")
        try {
            browser.recoverUnmanagedPages()

            val parent = browser.drivers["PARENT"] as PulsarWebDriver
            val child = browser.drivers["CHILD"] as PulsarWebDriver
            assertSame(parent, child.opener, "a recovered child must know its opener")
            assertTrue(
                parent.outgoingPages.contains(child),
                "the opener must list the recovered child in outgoingPages"
            )
        } finally {
            browser.close()
        }
    }

    @Test
    @DisplayName("a driver is not registered when the browser closes while the probe is in flight")
    fun driverIsNotRegisteredWhenBrowserClosesMidProbe() {
        // The reply is gated, so the test knows exactly when the probe is on the wire and
        // can close the browser while it is still pending — no sleep-based race.
        val gate = CompletableDeferred<Unit>()
        val chrome = FakeChromeService(
            listOf(pageTab("LATE", "https://example.com/late")),
            setOf("LATE"),
            gate = gate
        )
        val browser = newBrowser(chrome, "recover-unmanaged-closing")
        val recovery = Thread { browser.recoverUnmanagedPages() }
        recovery.start()
        try {
            runBlocking { withTimeout(5_000) { chrome.probeStarted.await() } }
            browser.close()
            gate.complete(Unit)
            recovery.join(10_000)

            assertTrue(browser.drivers.isEmpty(), "a driver must not be written back into a closed browser")
            assertTrue(
                chrome.discardedDevToolsFor.contains("LATE"),
                "the devtools client must be evicted even when the browser closed mid-probe"
            )
            assertEquals(0, browser.consecutiveProbeFailures("LATE"))
        } finally {
            gate.complete(Unit)
            recovery.join(5_000)
        }
    }

    @Test
    @DisplayName("closing an attach-mode browser keeps the user's tabs open")
    fun closeInAttachModeKeepsUserTabs() {
        val chrome = FakeChromeService(listOf(pageTab("USER", "https://example.com/user")), setOf("USER"))
        val browser = newBrowser(chrome, "recover-unmanaged-attach-close")
        browser.recoverUnmanagedPages()
        assertTrue(browser.drivers.containsKey("USER"), "precondition: the user tab is managed by a driver")

        browser.close()

        assertTrue(
            chrome.closedTabs.isEmpty(),
            "attach mode: close() must not close the user's tabs via CDP, but closed ${chrome.closedTabs}"
        )
        assertTrue(browser.drivers.isEmpty(), "the drivers are still torn down")
    }

    @Test
    @DisplayName("currentUrl()/title() degrade after 2s when the page never answers")
    fun currentUrlAndTitleDegradeWhenPageDoesNotAnswer() {
        val tab = pageTab("PROBE", "https://example.com/probe")
        val chrome = FakeChromeService(listOf(tab), emptySet())
        val browser = newBrowser(chrome, "recover-unmanaged-degraded")
        try {
            val browserProtocol = BrowserProtocol.create(
                ChromeDevToolsImpl(FakeTransport(false), FakeTransport(false), DevToolsConfig())
            )
            val driver = PulsarWebDriver("PROBE", tab, browserProtocol, browser)

            val startedAt = System.currentTimeMillis()
            val url = runBlocking { driver.currentUrl() }
            val title = runBlocking { driver.title() }
            val elapsed = System.currentTimeMillis() - startedAt

            assertEquals("https://example.com/probe", url, "currentUrl() must fall back to the navigate URL")
            assertEquals("", title, "title() must fall back to an empty string")
            assertTrue(elapsed >= 3_500, "both reads must be capped by their 2s timeouts, took ${elapsed}ms")
            assertTrue(elapsed < 10_000, "both reads must give up instead of waiting for the transport, took ${elapsed}ms")
        } finally {
            browser.close()
        }
    }
}
