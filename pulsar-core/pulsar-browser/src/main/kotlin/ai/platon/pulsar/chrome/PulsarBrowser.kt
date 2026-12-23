package ai.platon.pulsar.chrome

import ai.platon.pulsar.chrome.protocol.transport.ChromeImpl
import ai.platon.pulsar.chrome.protocol.transport.WebSocketChromeImpl
import ai.platon.pulsar.chrome.provider.ChromeServiceProviders
import ai.platon.pulsar.api.BrowserProtocol
import ai.platon.pulsar.chrome.protocol.transport.ChromeImpl.Companion.ABOUT_BLANK_PAGE
import ai.platon.pulsar.chrome.util.ChromeDriverException
import ai.platon.pulsar.chrome.util.ChromeIOException
import ai.platon.pulsar.chrome.util.ChromeServiceException
import ai.platon.pulsar.api.AbstractBrowser
import ai.platon.pulsar.api.AbstractWebDriver
import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.WebDriver
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.model.BrowserUnavailableException
import ai.platon.pulsar.api.model.CdpEndpoint
import ai.platon.pulsar.api.model.CdpTransportMode
import ai.platon.pulsar.api.model.WebDriverException
import ai.platon.pulsar.api.model.BrowserTab
import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.api.model.ProbeResult
import ai.platon.pulsar.common.CheckState
import ai.platon.pulsar.common.ResourceStatus
import ai.platon.pulsar.common.config.CapabilityTypes.BROWSER_REUSE_RECOVERED_DRIVERS
import ai.platon.pulsar.common.urls.URLUtils
import ai.platon.pulsar.common.warnForClose
import ai.platon.pulsar.common.warnInterruptible
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class PulsarBrowser(
    id: BrowserId,
    val chrome: RemoteChrome,
    settings: BrowserSettings,
    private val launcher: ChromeLauncher?
) : AbstractBrowser(id, settings) {

    companion object {
        /**
         * How long a recovered page target has to answer `Page.getFrameTree`
         * ([BrowserProtocol.isPageAlive]). A live tab answers in milliseconds; this is
         * a liveness probe, not a page-load wait.
         */
        internal val PAGE_PROBE_TIMEOUT: Duration = Duration.ofMillis(1_000)

        /**
         * Backoff before the first retry of a target whose probe timed out. It doubles
         * on every consecutive failure so a genuinely dead tab stops costing a probe
         * on every recovery round, while a tab that merely missed one probe under load
         * is retried soon.
         */
        internal val PAGE_PROBE_BACKOFF_BASE: Duration = Duration.ofSeconds(1)

        /** Upper bound of the probe backoff: a dead tab is still retried once a minute. */
        internal val PAGE_PROBE_BACKOFF_MAX: Duration = Duration.ofSeconds(60)

        /**
         * Upper bound of [healthy]'s CDP probe. A live browser answers in milliseconds; this is
         * a liveness probe, not a page-load wait. It is also the longest a caller of [healthy]
         * can be delayed by an unresponsive browser.
         */
        internal val HEALTH_PROBE_TIMEOUT: Duration = Duration.ofSeconds(2)

        /**
         * A stable external identity key for an endpoint: the caller's key wins, otherwise the
         * key is derived from the WebSocket URL or the port, matching the flat attach keys.
         */
        private fun externalKeyOf(endpoint: CdpEndpoint): String =
            endpoint.externalKey
                ?: endpoint.browserWebSocketUrl?.let { WebSocketChromeImpl.externalKeyOf(it) }
                ?: "attach.port.${endpoint.port}"

        /** The host of an attached browser when the caller only supplies a port. */
        private const val LOOPBACK_HOST = "localhost"

        /**
         * Resolve the service of an attached browser by port.
         *
         * An explicit `browser.cdp.endpoint` wins over the port, and the transport always comes
         * from [BrowserSettings.cdpTransport] — never from a raw config read or a hardcoded
         * mode — so every attach path honors the same capability. Creation goes through the
         * [ChromeServiceProviders] registry, so a plugin-provided transport works here too.
         */
        private fun attachService(port: Int, settings: BrowserSettings): RemoteChrome {
            settings.cdpEndpoint?.let { return ChromeServiceProviders.create(it, settings) }
            val endpoint = CdpEndpoint(host = LOOPBACK_HOST, port = port, transportMode = settings.cdpTransport)
            return ChromeServiceProviders.create(endpoint, settings)
        }

        /**
         * Resolve the service of an attached browser by its browser-level socket.
         *
         * `HTTP` is meaningless for a socket-only endpoint, so it degrades to
         * [CdpTransportMode.BROWSER_WS]; every other mode (including
         * [CdpTransportMode.BROWSER_WS_FLATTEN]) is taken from the settings.
         */
        private fun attachService(browserWebSocketUrl: String, settings: BrowserSettings): RemoteChrome {
            settings.cdpEndpoint?.let { return ChromeServiceProviders.create(it, settings) }
            val transport = settings.cdpTransport.takeIf { it != CdpTransportMode.HTTP }
                ?: CdpTransportMode.BROWSER_WS
            val endpoint = CdpEndpoint(
                host = WebSocketChromeImpl.hostOf(browserWebSocketUrl),
                port = WebSocketChromeImpl.portOf(browserWebSocketUrl),
                browserWebSocketUrl = browserWebSocketUrl.trim(),
                transportMode = transport,
            )
            return ChromeServiceProviders.create(endpoint, settings)
        }
    }

    private val logger = LoggerFactory.getLogger(PulsarBrowser::class.java)

    private val closed = AtomicBoolean()

    /**
     * [AbstractBrowser] keeps its own private `closed` flag, and [PulsarBrowser.close] never
     * delegates to `super.close()`, so the inherited [isClosed] would stay false forever.
     * Expose this instance's flag instead — [isClosed] guards the recovery path.
     */
    override val isClosed get() = closed.get()

    /**
     * Health-probe bookkeeping for unmanaged page targets recovered after `attach --cdp`.
     *
     * A failed probe is **not** permanent: Chrome can be busy (background throttling,
     * machine load) and answer `Page.getFrameTree` a moment later, so the target is
     * retried after an exponential backoff instead of being blacklisted forever.
     * Entries only live while Chrome still reports the tab — every recovery round prunes
     * the ones that disappeared.
     */
    private data class ProbeFailure(val consecutiveFailures: Int, val nextProbeAt: Instant)

    private val probeFailures = ConcurrentHashMap<String, ProbeFailure>()

    private val toolsConfig = DevToolsConfig()

    private val conf get() = settings.config

    private val reuseRecoveredDriver get() = conf.getBoolean(BROWSER_REUSE_RECOVERED_DRIVERS, false)

    override val host: String get() = chrome.host

    override val port: Int get() = chrome.port

    override val isConnected: Boolean get() = isActive && chrome.isConnected

    override val isActive get() = super.isActive && chrome.isActive

    override val userAgent get() = chrome.version.userAgent ?: DEFAULT_USER_AGENT

    init {
        // It's safe to register multiple times, the manager will be closed only once, and the browsers
        // will be closed in the manager's close function.
        // launcher?.let { PulsarContexts.registerClosable(it, Int.MIN_VALUE) }
    }

    /**
     * Connect to a Chrome instance that is already running with the DevTools protocol enabled
     * (e.g. started with `--remote-debugging-port`). The wrapper gets a stable EXTERNAL browser
     * identity keyed by the port, so re-connecting to the same browser keeps naming it the same
     * way and no profile directory is ever allocated locally.
     *
     * The transport mode comes from [BrowserSettings.cdpTransport], and an explicit
     * `browser.cdp.endpoint` takes precedence over [port].
     *
     * @param port The remote debugging port of the running browser.
     * @param settings The browser settings.
     * */
    constructor(port: Int, settings: BrowserSettings = BrowserSettings()) :
            this(BrowserId.external("attach.port.$port"), attachService(port, settings), settings, null)

    /**
     * Connect to a Chrome instance that is already running with the DevTools protocol enabled,
     * with an explicit external browser identity (e.g. a session-scoped key chosen by the
     * caller, so reconnects of the same session keep the same id).
     *
     * @param port The remote debugging port of the running browser.
     * @param id The identity of the external browser; must have [BrowserId.isExternal] == true.
     * @param settings The browser settings.
     * */
    constructor(port: Int, id: BrowserId, settings: BrowserSettings = BrowserSettings()) :
            this(id, attachService(port, settings), settings, null)

    /**
     * Connect to an already-running browser through its **browser-level CDP
     * WebSocket**, without relying on the DevTools HTTP endpoints
     * (`/json/version`, `/json/list`).
     *
     * Required for browsers that publish a WebSocket-only endpoint: Chrome's
     * built-in remote debugging (`chrome://inspect/#remote-debugging`, recent
     * Chrome versions) writes the browser socket to `DevToolsActivePort` while
     * answering every `/json*` request with HTTP 404, so [ChromeImpl] can never
     * find a page target. Other CDP providers that hand out a
     * `ws://…/devtools/browser/<uuid>` URL work the same way.
     *
     * Pages are discovered with `Target.getTargets` over the given socket and
     * driven through `ws://<host>:<port>/devtools/page/<targetId>` — the
     * per-page socket Chrome serves in both remote-debugging modes.
     *
     * The transport mode comes from [BrowserSettings.cdpTransport]; `HTTP` degrades to
     * [CdpTransportMode.BROWSER_WS] because a socket-only endpoint has no HTTP discovery,
     * and [CdpTransportMode.BROWSER_WS_FLATTEN] keeps one socket for everything.
     *
     * @param browserWebSocketUrl The browser-level CDP WebSocket URL, e.g.
     *   `ws://127.0.0.1:9222/devtools/browser/<uuid>`.
     * @param settings The browser settings.
     * */
    constructor(browserWebSocketUrl: String, settings: BrowserSettings = BrowserSettings()) :
            this(
                BrowserId.external(WebSocketChromeImpl.externalKeyOf(browserWebSocketUrl)),
                attachService(browserWebSocketUrl, settings),
                settings,
                null
            )

    /**
     * Connect to a CDP endpoint using the capability-based [ChromeServiceProvider] registry
     * (issue #20).
     *
     * `endpoint.transportMode` decides how the browser is driven:
     * `HTTP` (Chromium discovery), `BROWSER_WS` (browser socket + per-page sockets) or
     * `BROWSER_WS_FLATTEN` (one socket, `Target.attachToTarget` sessions).
     *
     * @param endpoint The CDP endpoint.
     * @param settings The browser settings.
     * */
    constructor(endpoint: CdpEndpoint, settings: BrowserSettings = BrowserSettings()) :
            this(
                BrowserId.external(externalKeyOf(endpoint)),
                ChromeServiceProviders.create(endpoint, settings),
                settings,
                null
            )

    /**
     * Check the browser health with one bounded CDP probe (issue #29).
     *
     * Deliberately **not** `@Synchronized`: the probe performs I/O and holding the browser-wide
     * monitor across it serialized `createTab`/`closeTab`/`newDriver` behind a network timeout,
     * and could deadlock when the probe ran on the CDP delivery thread. The monitor now only
     * guards the tab operations themselves.
     * */
    override fun healthy(): CheckState {
        if (!isActive) {
            return CheckState(ResourceStatus.SC_SERVER_ERROR, "Browser is not active")
        }

        return when (probe(HEALTH_PROBE_TIMEOUT)) {
            ProbeResult.ALIVE -> CheckState(0, "Browser is healthy")

            ProbeResult.UNRESPONSIVE -> CheckState(
                ResourceStatus.SC_GATEWAY_TIMEOUT,
                "Browser is unresponsive - no CDP reply within ${HEALTH_PROBE_TIMEOUT.toMillis()} ms"
            )

            ProbeResult.CLOSED -> CheckState(
                ResourceStatus.SC_SERVICE_UNAVAILABLE,
                "Browser service unavailable - the transport is closed"
            )
        }
    }

    /**
     * Bounded liveness probe delegated to the CDP service, with its tri-state result preserved.
     * */
    override fun probe(timeout: Duration): ProbeResult {
        if (!isActive) {
            return ProbeResult.CLOSED
        }
        return runCatching { chrome.probe(timeout) }.getOrDefault(ProbeResult.UNRESPONSIVE)
    }

    @Synchronized
    @Throws(WebDriverException::class)
    fun createTab() = createTab(ABOUT_BLANK_PAGE)

    @Synchronized
    @Throws(WebDriverException::class)
    fun createTab(url: String): BrowserTab {
        lastActiveTime = Instant.now()
        try {
            return chrome.createTab(url)
        } catch (e: ChromeIOException) {
            throw BrowserUnavailableException("createTab", e)
        } catch (e: ChromeServiceException) {
            throw WebDriverException("createTab", e)
        }
    }

    @Synchronized
    @Throws(WebDriverException::class)
    fun listTabs(): Array<BrowserTab> {
        try {
            return chrome.listTabs()
        } catch (e: ChromeIOException) {
            throw BrowserUnavailableException("listTabs", e)
        } catch (e: ChromeServiceException) {
            if (!isActive) {
                return arrayOf()
            }
            throw WebDriverException("listTabs", e)
        }
    }

    @Synchronized
    @Throws(WebDriverException::class)
    fun closeTab(tab: BrowserTab) {
        logger.debug("Closing tab | {}", tab.url)
        try {
            if (!isActive) {
                return
            }

            chrome.closeTab(tab)
        } catch (e: ChromeIOException) {
            logger.info("Failed to close tab | {}", e.message)
            // throw IllegalWebDriverStateException("closeTab", e)
        } catch (e: ChromeServiceException) {
            throw WebDriverException("closeTab", e)
        }
    }

    @Synchronized
    @Throws(WebDriverException::class)
    override fun newDriver() = newDriver(ABOUT_BLANK_PAGE)

    /**
     * Creates a [PulsarWebDriver] for an existing [BrowserTab] without
     * creating a new tab.  This is the low-level entry point that backs
     * [newDriver] — useful when a tab already exists (e.g. from an
     * extension-attached browser) and only the driver scaffolding is needed.
     */
    fun newDriverForTab(tab: BrowserTab): PulsarWebDriver {
        return newDriverIfAbsent(tab)
            ?: throw WebDriverException("newDriverForTab: failed to create driver for tab ${tab.url}")
    }

    @Synchronized
    @Throws(WebDriverException::class)
    override fun newDriver(url: String): PulsarWebDriver {
        try {
            // In chrome every tab is a separate process
            val chromeTab = createTab(url)
            val driver = newDriverIfAbsent(chromeTab)
                ?: throw WebDriverException("newDriver: failed to create driver for tab $url")
            // driver is newly created
            return driver
        } catch (e: ChromeIOException) {
            throw BrowserUnavailableException("newDriver", e)
        } catch (e: ChromeDriverException) {
            logger.warn("Failed to create new driver, rethrow | {}", e.message)
            throw WebDriverException("Failed to create chrome devtools driver | " + e.message)
        }
    }

    override fun destroyDriver(driver: WebDriver) {
        if (driver is PulsarWebDriver) {
            val chromeTab = driver.chromeTab
            val chromeTabId = chromeTab.id

            mutableRecoveredDrivers.remove(chromeTabId)
            mutableReusedDrivers.remove(chromeTabId)
            mutableDrivers.remove(chromeTabId)

            runCatching { driver.closeMe() }.onFailure { warnForClose(this, it) }

            try {
                closeTab(driver.chromeTab)
            } catch (e: WebDriverException) {
                if (isActive) {
                    throw e
                }
            } catch (e: Exception) {
                warnInterruptible(this, e, "Failed to close tab")
            }
        }
    }

    override fun maintain() {
        recoverUnmanagedPages()
        closeRecoveredIdleDrivers()
    }

    /**
     * Destroy the browser and its associated resources.
     * */
    @Synchronized
    override fun destroyForcibly() {
        runCatching {
            close()
            launcher?.destroyForcibly()
        }.onFailure { warnForClose(this, it) }
    }

    /**
     * Closing call stack:
     *
     * PrivacyContextManager.close -> PrivacyContext.close -> WebDriverContext.close -> WebDriverPoolManager.close
     * -> BrowserManager.close -> Browser.close -> WebDriver.close
     * |-> LoadingWebDriverPool.close()
     *
     * */
    override fun close() {
        if (closed.compareAndSet(false, true)) {
            kotlin.runCatching { doClose() }.onFailure { warnForClose(this, it) }
        }
    }

    /**
     * Create a new driver and add it to the driver tree.
     * */
    private fun newDriverIfAbsent(chromeTab: BrowserTab): PulsarWebDriver? {
        // a Chrome tab id is like 'AE740895CB3F63220C3A3C751EF1F6E4'
        val uniqueID = chromeTab.id
        val existing = mutableDrivers[uniqueID]
        if (existing is PulsarWebDriver) {
            return existing
        }

        val driver = doNewDriver(chromeTab) ?: return null

        addToDriverTree(driver)

        return driver
    }

    private fun doNewDriver(chromeTab: BrowserTab): PulsarWebDriver? {
        if (reuseRecoveredDriver) {
            val driver = mutableRecoveredDrivers.values.firstOrNull { it is PulsarWebDriver && !it.isReused }
            if (driver is PulsarWebDriver) {
                driver.isReused = true
                mutableReusedDrivers[driver.chromeTab.id] = driver
                logger.info("Reuse recovered driver | {}", chromeTab.url)
                return driver
            }
        }

        val uniqueID = chromeTab.id
        val devTools = createDevTools(chromeTab, toolsConfig)
        val browserProtocol = BrowserProtocol.create(devTools)
        val driver = PulsarWebDriver(uniqueID, chromeTab, browserProtocol, this)

        registerDriver(chromeTab, driver, recovered = false)

        return driver
    }

    /**
     * Create and register a driver for an unmanaged tab, but only when the tab's
     * per-target WebSocket answers a real CDP command.
     *
     * After `attach --cdp`, Chrome may report page targets whose per-target WS accepts
     * the WebSocket handshake but never dispatches CDP commands to the renderer
     * process. A [PAGE_PROBE_TIMEOUT]-bounded `Page.getFrameTree` ping tells whether
     * the target is usable; a dead tab is skipped here so it never enters the drivers
     * map and cannot hang callers upstream.
     *
     * Failures are recorded in [probeFailures] and retried with an exponential
     * backoff: background throttling or heavy load can make a live tab miss one
     * probe, so a single timeout must not blacklist the tab forever.
     */
    private suspend fun newRecoveredDriverIfAbsent(chromeTab: BrowserTab): PulsarWebDriver? {
        val uniqueID = chromeTab.id
        val existing = mutableDrivers[uniqueID]
        if (existing is PulsarWebDriver) {
            return existing
        }

        val browserProtocol = BrowserProtocol.create(createDevTools(chromeTab, toolsConfig))
        val driver = PulsarWebDriver(uniqueID, chromeTab, browserProtocol, this)

        val alive = runCatching {
            withTimeoutOrNull(PAGE_PROBE_TIMEOUT.toMillis()) { browserProtocol.isPageAlive() } ?: false
        }.getOrDefault(false)

        // The browser may have been closed while the probe was in flight: never write a
        // driver for a closed browser back into the maps.
        if (isClosed) {
            runCatching { browserProtocol.close() }
            runCatching { chrome.discardDevTools(chromeTab) }
            return null
        }

        if (!alive) {
            recordProbeFailure(uniqueID)
            logger.warn(
                "Skip recovered driver for tab {} — per-target WebSocket not responding",
                chromeTab.url
            )
            // Close the per-target WebSocket directly — DO NOT call driver.close(),
            // which runs stop() → navigate(about:blank) over the same dead WS and can
            // block for the transport-level timeout (~30s). At this point the driver has
            // not navigated or enabled any CDP domains yet, so tearing down the transport
            // alone is sufficient; the PulsarWebDriver object becomes garbage and carries
            // no close-time side effects.
            //
            // The client is also dropped from the browser's per-tab devtools cache: the
            // tab is retried after the backoff, and createDevTools() would otherwise hand
            // back the closed client instead of opening a fresh connection.
            runCatching { browserProtocol.close() }
            runCatching { chrome.discardDevTools(chromeTab) }
            return null
        }

        probeFailures.remove(uniqueID)
        registerDriver(chromeTab, driver, recovered = true)
        // Same linkage as newDriverIfAbsent(): a recovered child must know its opener and
        // the opener must list it in outgoingPages, or page-tree navigation loses the tab.
        addToDriverTree(driver)

        return driver
    }

    private fun registerDriver(chromeTab: BrowserTab, driver: PulsarWebDriver, recovered: Boolean) {
        mutableDrivers[chromeTab.id] = driver

        // Post-construction hook: the driver now exists, so per-driver tuning (and the
        // fingerprintApplier seam) can actually be applied. Invoking this from the constructor
        // could never work — the hook cannot be set before construction finishes.
        runCatching { driver.onDriverCreated() }
            .onFailure { logger.warn("Failed to apply the post-creation hook to the driver", it) }

        if (recovered) {
            driver.isRecovered = true
            mutableRecoveredDrivers[chromeTab.id] = driver
        }
    }

    private fun addToDriverTree(driver: WebDriver) {
        if (driver !is PulsarWebDriver) {
            return
        }

        val parentId = driver.chromeTab.parentId ?: return
        val parent = drivers[parentId]
        if (parent !is PulsarWebDriver) {
            return
        }

        driver.opener = parent
        parent.outgoingPages.add(driver)

        logger.info(
            "Add driver to tree | parent: {}, child: {} | {}",
            parent.chromeTab.url,
            driver.chromeTab.url,
            driver.chromeTab.id
        )
    }

    /**
     * Pages can be open in the browser, for example, by a click. We should recover the page
     * and create a web driver to manage it.
     *
     * TODO: capture events that open new pages
     * */
    override fun recoverUnmanagedPages() {
        try {
            recoverUnmanagedPages0()
        } catch (e: WebDriverException) {
            if (isActive) {
                logger.warn("Failed to recover unmanaged pages | {}", e.message)
            } else {
                logger.info("No page recovering, browser is closed.")
            }
        }
    }

    @Throws(WebDriverException::class)
    private fun recoverUnmanagedPages0() {
        val tabs = listTabs()
        // Chrome no longer reports a pruned tab, so its probe history is meaningless
        // (and target ids are reused).
        pruneProbeFailures(tabs)

        val now = Instant.now()
        val candidates = tabs
            .filter { it.id !in drivers.keys } // it is not created yet
            .filter { isProbeDue(it.id, now) } // a recently dead target is backing off
            .filter { it.isPageType() } // handler HTML document only
            .filter { URLUtils.isStandard(it.url) } // make sure the url is correct

        if (candidates.isEmpty()) {
            return
        }

        // One blocking scope for the whole round: each candidate costs at most
        // PAGE_PROBE_TIMEOUT, but the recovery thread is entered once instead of
        // nesting a runBlocking per tab.
        runBlocking {
            for (tab in candidates) {
                if (isClosed) {
                    break
                }
                // One broken tab must not abort the round: createDevTools() throws
                // WebDriverException for e.g. a vanished target, which would otherwise
                // discard every remaining candidate of this pass. Only Exception is
                // caught here — Errors and coroutine cancellation must propagate.
                // CancellationException is a subtype of Exception (typealias of
                // java.util.concurrent.CancellationException, an IllegalStateException),
                // hence the explicit rethrow in front of the generic branch.
                val driver = try {
                    newRecoveredDriverIfAbsent(tab)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn("Failed to recover tab, skipping it | {} | {}", tab.url, e.message)
                    null
                } ?: continue
                reportNewDriver(tab, driver)
            }
        }
    }

    /**
     * Forget probe history for tabs Chrome no longer reports. Without this the map would
     * grow for the life of the browser (target ids come and go with every new tab).
     */
    private fun pruneProbeFailures(tabs: Array<BrowserTab>) {
        if (probeFailures.isEmpty()) {
            return
        }
        val liveTabIds = tabs.mapTo(HashSet()) { it.id }
        probeFailures.keys.retainAll(liveTabIds)
    }

    private fun isProbeDue(tabId: String, now: Instant): Boolean {
        val failure = probeFailures[tabId] ?: return true
        return now >= failure.nextProbeAt
    }

    private fun recordProbeFailure(tabId: String) {
        probeFailures.compute(tabId) { _, previous ->
            val failures = (previous?.consecutiveFailures ?: 0) + 1
            ProbeFailure(failures, Instant.now() + probeBackoff(failures))
        }
    }

    private fun probeBackoff(consecutiveFailures: Int): Duration {
        var backoff = PAGE_PROBE_BACKOFF_BASE
        repeat((consecutiveFailures - 1).coerceIn(0, 16)) {
            backoff = backoff.multipliedBy(2)
        }
        return if (backoff > PAGE_PROBE_BACKOFF_MAX) PAGE_PROBE_BACKOFF_MAX else backoff
    }

    /**
     * Consecutive failed probes recorded for [tabId]; 0 when the target is unknown,
     * healthy, or has been pruned. Exposed for tests.
     */
    internal fun consecutiveProbeFailures(tabId: String): Int =
        probeFailures[tabId]?.consecutiveFailures ?: 0

    private fun reportNewDriver(tab: BrowserTab, driver: WebDriver) {
        val parentId = tab.parentId
        if (parentId != null) {
            logger.info(
                "Recover tab {} with parent: {} | driver: {}, opener: {}, siblings: {} | {}",
                tab.id, tab.parentId,
                driver.id, driver.opener?.id, driver.opener?.outgoingPages?.size ?: 0,
                tab.url
            )
        } else {
            logger.info("Recover tab {} with no parent | driver: {} | {}", tab.id, driver.id, tab.url)
        }
    }

    private fun closeRecoveredIdleDrivers() {
        val chromeDrivers = drivers.values.filterIsInstance<PulsarWebDriver>()

        val pageLoadTimeout = settings.interactSettings.pageLoadTimeout
        // val seconds = if (AppSystemInfo.isSystemOverCriticalLoad) 15L else pageLoadTimeout.seconds
        val unmanagedTabTimeout = Duration.ofSeconds(pageLoadTimeout.seconds)
        val isIdle = { driver: AbstractWebDriver ->
            Duration.between(driver.lastActiveTime, Instant.now()) > unmanagedTabTimeout
        }
        val unmanagedTimeoutDrivers = chromeDrivers.filter { it.isRecovered && !it.isReused && isIdle(it) }
        if (unmanagedTimeoutDrivers.isNotEmpty()) {
            logger.debug("Closing {} unmanaged drivers", unmanagedTimeoutDrivers.size)
            val hasHistory = unmanagedTimeoutDrivers.any { it.navigateHistory.isEmpty() }
            if (hasHistory) {
                logger.warn("Unmanaged driver should has no history, this indicates a bug")
            }
//            require(unmanagedTimeoutDrivers.all { it.navigateHistory.isEmpty() }) {
//                "Unmanaged driver should have no history"
//            }
            unmanagedTimeoutDrivers.forEach { destroyDriver(it) }
        }
    }

    private fun doClose() {
        closeDrivers()

        // Closing drivers does NOT imply closing tabs.  [close] flips this instance's
        // `closed` flag before calling doClose(), and [isClosed] is bound to that flag, so
        // `isActive` is already false while drivers are torn down.  [destroyDriver] →
        // [closeTab] therefore returns early instead of issuing `Target.closeTarget`.
        //
        // That is the expected new behavior: in attach mode (WebSocketChromeImpl /
        // ChromeImpl(port), no launcher) the tabs belong to the user's browser, and
        // closing a Browser4 session must leave them open.  A managed browser is still
        // terminated below through `launcher.close()`, which takes its tabs with it.
        //
        // The remote browser may be closed by someone else at any time, so closing it is
        // idempotent and safe to repeat even when the endpoint is already gone.
        chrome.close()

        // if the browser is closed, it means the launcher is also closed.
        // it's safe to close the browser multiple times and even if the remote browser is already closed.
        launcher?.close()

        logger.info(
            "Browser is closed successfully | #{} | history: {} | {} | {} | {}",
            instanceId, navigateHistory.size, readableState, id.contextDir.last(), id.contextDir
        )
    }

    private fun closeDrivers() {
        // Probe state belongs to this browser instance and must never outlive it — do this
        // before the early return below, since a browser whose only tabs were dead has no
        // drivers to close but still holds probe history.
        probeFailures.clear()

        val dyingDrivers = drivers.toList().ifEmpty { return@closeDrivers }

        mutableRecoveredDrivers.clear()
        mutableReusedDrivers.clear()
        mutableDrivers.clear()

        logger.info("Closing browser with {} drivers/devtools ... | {}", dyingDrivers.size, id.contextDir.toUri())

        // Close all drivers in parallel. Each KtorTransport.close() already
        // has a runBlocking(IO) + withTimeout(3s) guard, so parallelism drops
        // the total wall-clock time from N×3s to ≈3s (dominated by the
        // slowest socket). Errors are isolated per driver via runCatching.
        runBlocking {
            dyingDrivers.map { (_, driver) ->
                launch(Dispatchers.IO) {
                    kotlin.runCatching { driver.close() }.onFailure { warnForClose(this@PulsarBrowser, it) }
                }
            }.joinAll()
        }
    }

    @Synchronized
    @Throws(WebDriverException::class)
    private fun createDevTools(tab: BrowserTab, config: DevToolsConfig): RemoteDevTools {
        return kotlin.runCatching { chrome.createDevTools(tab, config) }
            .getOrElse { throw WebDriverException("createDevTools", it) }
    }
}
