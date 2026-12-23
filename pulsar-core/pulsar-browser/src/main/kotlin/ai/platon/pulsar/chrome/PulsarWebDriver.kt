package ai.platon.pulsar.chrome

import ai.platon.pulsar.chrome.dom.model.AriaSnapshotOptions
import ai.platon.pulsar.chrome.network.*
import ai.platon.pulsar.api.snapshot.ViewportSpec
import ai.platon.pulsar.chrome.protocol.ClickableDOM
import ai.platon.pulsar.chrome.protocol.DialogHandler
import ai.platon.pulsar.chrome.protocol.EmulationHandler
import ai.platon.pulsar.chrome.protocol.PageHandler
import ai.platon.pulsar.chrome.protocol.ScreenshotHandler
import ai.platon.pulsar.chrome.protocol.transport.ChromeImpl
import ai.platon.pulsar.chrome.protocol.transport.ExtensionChromeService
import ai.platon.pulsar.chrome.protocol.util.CheckableElementJs
import ai.platon.pulsar.chrome.protocol.util.withNodeObjectId
import ai.platon.pulsar.chrome.util.ChromeDriverException
import ai.platon.pulsar.chrome.util.ChromeIOException
import ai.platon.pulsar.chrome.util.Credentials
import ai.platon.cdt.kt.protocol.events.network.RequestWillBeSent
import ai.platon.cdt.kt.protocol.events.network.ResponseReceived
import ai.platon.cdt.kt.protocol.events.page.FrameNavigated
import ai.platon.cdt.kt.protocol.events.page.WindowOpen
import ai.platon.cdt.kt.protocol.types.fetch.RequestPattern
import ai.platon.cdt.kt.protocol.types.page.PrintToPDFTransferMode
import ai.platon.cdt.kt.protocol.types.network.Cookie
import ai.platon.cdt.kt.protocol.types.network.ErrorReason
import ai.platon.cdt.kt.protocol.types.network.LoadNetworkResourceOptions
import ai.platon.cdt.kt.protocol.types.network.ResourceType
import ai.platon.cdt.kt.protocol.types.runtime.CallArgument
import ai.platon.pulsar.api.AbstractWebDriver
import ai.platon.pulsar.api.JsWorld
import ai.platon.pulsar.api.WebDriver
import ai.platon.pulsar.api.model.*
import ai.platon.pulsar.api.scripting.DualWorldScriptLoader
import ai.platon.pulsar.api.BrowserProtocol
import ai.platon.pulsar.api.model.BrowserTab
import ai.platon.pulsar.api.model.NetworkResourceResponse
import ai.platon.pulsar.api.model.NodeRef
import ai.platon.pulsar.api.snapshot.SnapshotService
import ai.platon.pulsar.api.model.BrowserUseState
import ai.platon.pulsar.api.model.NanoDOMTree
import ai.platon.pulsar.api.model.PageTarget
import ai.platon.pulsar.api.model.SnapshotOptions
import ai.platon.pulsar.common.*
import ai.platon.pulsar.common.browser.BrowserType
import ai.platon.pulsar.common.math.geometric.OffsetD
import ai.platon.pulsar.common.math.geometric.PointD
import ai.platon.pulsar.common.math.geometric.RectD
import ai.platon.pulsar.common.urls.URLUtils
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.apache.commons.lang3.StringUtils
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

open class PulsarWebDriver constructor(
    uniqueID: String,
    val chromeTab: BrowserTab,
    val browserProtocol: BrowserProtocol,
    override val browser: PulsarBrowser
) : AbstractWebDriver(uniqueID, browser) {
    companion object {
        private val jsonMapper: ObjectMapper = jacksonObjectMapper()
        private val nonNullJsonMapper: ObjectMapper = jacksonObjectMapper()
            .setDefaultPropertyInclusion(JsonInclude.Include.NON_NULL)

        // -----------------------------------------------------------------------
        // Injected JavaScript — extracted from inline string literals for
        // testability, syntax highlighting, and to eliminate Kotlin ${'$'} escaping.
        // -----------------------------------------------------------------------

        /** Used by [selectOption] to manipulate <select> elements via CDP callFunctionOn. */
        val SELECT_OPTION_JS = """function(jsonValues){const values=JSON.parse(jsonValues);const element=this;if(!element||element.tagName!=='SELECT'){throw new Error('Element is not a <select> element');}const optionsToSelect=new Set(values);const selectedValues=[];let hasChanged=false;if(!element.multiple){for(let i=0;i<element.options.length;i++){const option=element.options[i];if(optionsToSelect.has(option.value)||optionsToSelect.has(option.label)||optionsToSelect.has(option.text)){if(!option.selected){option.selected=true;hasChanged=true;}selectedValues.push(option.value);break;}}}else{for(let i=0;i<element.options.length;i++){const option=element.options[i];const shouldSelect=optionsToSelect.has(option.value)||optionsToSelect.has(option.label)||optionsToSelect.has(option.text);if(shouldSelect!=option.selected){option.selected=shouldSelect;hasChanged=true;}if(shouldSelect){selectedValues.push(option.value);}}}if(hasChanged){element.dispatchEvent(new Event('input',{bubbles:true}));element.dispatchEvent(new Event('change',{bubbles:true}));}return selectedValues;}"""

        /** Used by [generateLocator] to build a unique CSS selector for an element. */
        val GENERATE_LOCATOR_JS = """element=>{if(!element||element.nodeType!==1)return null;function cssEscape(v){if(typeof CSS!=='undefined'&&CSS.escape)return CSS.escape(v);return v.replace(/[!"#$%&'()*+,./:;<=>?@[\]^`{|}~]/g,'\\$&');}function segmentFor(el){var tag=el.tagName.toLowerCase();if(el.id)return '#'+cssEscape(el.id);if(el.classList&&el.classList.length>0){var classes=Array.from(el.classList).filter(function(c){return!/[A-Z]/.test(c)&&!/^[a-z]+-[a-z0-9]{6,}$/.test(c)&&c.indexOf('_')===-1&&c.length>1;});if(classes.length>0)return tag+'.'+classes.map(cssEscape).join('.');}if(el.parentNode){var siblings=Array.from(el.parentNode.children);var sameTag=siblings.filter(function(s){return s.tagName===el.tagName;});if(sameTag.length>1){return tag+':nth-of-type('+(sameTag.indexOf(el)+1)+')';}}return tag;}var parts=[];var cur=element;while(cur&&cur.nodeType===1){parts.unshift(segmentFor(cur));if(cur.id)break;if(cur.tagName.toLowerCase()==='body')break;cur=cur.parentNode;}return parts.join(' > ');}"""

        /** Used by [selectFirstTextOrNull] to walk a DOM subtree collecting text. */
        val SELECT_FIRST_TEXT_JS = """function(){try{const el=this;const excluded=new Set(['SCRIPT','STYLE','NOSCRIPT','TEMPLATE']);let text='';const walker=document.createTreeWalker(el,NodeFilter.SHOW_TEXT,{acceptNode(node){const p=node.parentNode;return p&&!excluded.has(p.nodeName)?NodeFilter.FILTER_ACCEPT:NodeFilter.FILTER_REJECT;}});let n;while((n=walker.nextNode())){text+=n.nodeValue;}return text;}catch(e){return null;}}"""

        /**
         * Used by [mouseMoveAt] to translate document coordinates into viewport
         * coordinates: returns the page's current scroll offset as `"scrollX,scrollY"`.
         *
         * The scroll container is resolved through `scrollingElement` first so a
         * quirks-mode document (where `document.body` scrolls) reports the same
         * offset the browser uses for `client`/`page` coordinates.
         */
        val SCROLL_POSITION_JS =
            """(()=>{const s=document.scrollingElement||document.documentElement;const x=window.scrollX||(s&&s.scrollLeft)||0;const y=window.scrollY||(s&&s.scrollTop)||0;return x+','+y;})()"""

        /** Used by [trySubmitFormOnEnter] as a safety net for CDP-dispatched Enter key. */
        val TRY_SUBMIT_FORM_ON_ENTER_JS = """(()=>{const el=document.activeElement;if(!el)return false;const tag=el.tagName;if(tag==='TEXTAREA')return false;if(tag!=='INPUT'&&tag!=='SELECT')return false;if(tag==='INPUT'){const t=(el.type||'text').toLowerCase();if(t==='radio'||t==='checkbox'||t==='file'||t==='button'||t==='reset'||t==='submit'||t==='image'||t==='hidden'){return false;}}const form=el.closest('form');if(!form)return false;if(typeof form.requestSubmit==='function'){try{form.requestSubmit();return true;}catch(e){}}form.submit();return true;})()"""

        /**
         * Shared body of the DOM wheel fallback used by [mouseWheel] when CDP fails.
         *
         * A real wheel tick hit-tests the element under the cursor, fires a cancelable
         * `wheel` event on it and scrolls the nearest scrollable ancestor as the default
         * action. The fallback keeps that contract: the event is dispatched first and the
         * scroll lands only when no `{passive: false}` listener canceled it.
         *
         * The synthesized event reports `isTrusted === false`, so listeners that filter
         * untrusted input do not observe it.
         */
        private val WHEEL_SCROLL_DEFAULT_ACTION_JS = """
            const scrollableAncestor = (start) => {
                for (let el = start; el && el.nodeType === 1; el = el.parentElement) {
                    const style = getComputedStyle(el);
                    const allowsScroll = /auto|scroll|overlay/.test(style.overflowX + ' ' + style.overflowY);
                    if (allowsScroll && (el.scrollHeight > el.clientHeight || el.scrollWidth > el.clientWidth)) {
                        return el;
                    }
                }
                return null;
            };

            const wheelFallback = (target, deltaX, deltaY, x, y) => {
                const evt = new WheelEvent('wheel', {
                    deltaX: deltaX, deltaY: deltaY, clientX: x, clientY: y,
                    bubbles: true, cancelable: true, view: window
                });
                if (!target.dispatchEvent(evt)) {
                    return false;
                }
                const scroller = scrollableAncestor(target) || document.scrollingElement || document.documentElement;
                scroller.scrollBy(deltaX, deltaY);
                return true;
            };
        """.trimIndent()

        /**
         * DOM replay of one wheel tick at viewport point ([x], [y]).
         *
         * The target is hit-tested like a real tick, so a listener on the scroll container
         * under the cursor is the one that receives the event.
         */
        fun wheelFallbackPageJs(x: Double, y: Double, deltaX: Double, deltaY: Double): String =
            "(() => {\n" +
                WHEEL_SCROLL_DEFAULT_ACTION_JS.prependIndent("    ") + "\n" +
                "    const target = document.elementFromPoint($x, $y) || document.documentElement;\n" +
                "    return wheelFallback(target, $deltaX, $deltaY, $x, $y);\n" +
                "})()"

        /**
         * DOM replay of one wheel tick on an already-resolved element.
         *
         * Pass the element as `Runtime.callFunctionOn`'s `objectId` so `this` is the
         * element: the selector never enters the script and needs no escaping.
         */
        val WHEEL_FALLBACK_ELEMENT_JS =
            "function(deltaX, deltaY, x, y) {\n" +
                WHEEL_SCROLL_DEFAULT_ACTION_JS.prependIndent("    ") + "\n" +
                "    return wheelFallback(this, deltaX, deltaY, x, y);\n" +
                "}"
    }

    private data class StorageStatePayload(
        val cookies: List<Map<String, Any?>> = emptyList(),
        val origins: List<StorageStateOriginPayload> = emptyList(),
    )

    private data class StorageStateOriginPayload(
        val origin: String = "",
        val localStorage: List<StorageStateEntryPayload> = emptyList(),
    )

    private data class StorageStateEntryPayload(
        val name: String = "",
        val value: String = "",
    )

    private data class StorageStateLoadSummary(
        val cookies: Int,
        val origins: Int,
        val localStorageEntries: Int,
    )

    private val logger = getLogger(this)

    private val tracer get() = logger.takeIf { it.isTraceEnabled }

    override val browserType: BrowserType = BrowserType.PULSAR_CHROME

    /**
     * Tracks the frame scope selected via [frameSwitch] / [frameMain].
     *
     * Created before [page] so the DOM resolution pipeline ([PageHandler.dom])
     * can resolve CSS selectors inside the selected frame. The scope is reset
     * whenever the main frame navigates (see [onFrameNavigated0]).
     */
    private val frameManager = FrameManager(browserProtocol)

    /**
     * The device-metrics override currently applied to this tab, or null when the
     * tab runs at the browser's own viewport.
     *
     * CDP's `Emulation.setDeviceMetricsOverride` is *replace-only*: issuing it again
     * overwrites every field, and there is no CDP call that reads the active override
     * back.  Without this memo two ordinary commands silently destroyed a device
     * emulation the caller had just configured:
     *
     * - `navigate` normalises the viewport to the configured size before injecting the
     *   JS config, so a `goto` reset a 390x844@2 mobile emulation to the desktop
     *   viewport (reload/goBack/goForward do not go through that path, which is why the
     *   emulation survived them — an asymmetry the caller cannot explain);
     * - `resize` re-issued the override with `deviceScaleFactor = 0.0, mobile = false`,
     *   so the new size came back with dpr 1 and reported success.
     *
     * The memo is written by every path that applies an override (see [resize] and
     * [executeCdpCommand]) and cleared by `Emulation.clearDeviceMetricsOverride`.
     */
    @Volatile
    private var deviceMetricsOverride: Map<String, Any?>? = null

    val page = PageHandler(browserProtocol, settings, frameManager)

    private val isolatedWorldManager get() = page.isolatedWorldManager
    private val js get() = page.js
    private val mouse get() = page.mouse.takeIf { isActive }
    private val keyboard get() = page.keyboard.takeIf { isActive }
    private val screenshot = ScreenshotHandler(page, browserProtocol)
    private val emulator get() = EmulationHandler(browserProtocol, keyboard, mouse)

    private val rpc = RobustRPC(this)
    private val networkManager by lazy {
        NetworkManager(
            rpc,
            browserProtocol,
            browser.chrome is ExtensionChromeService,
            settings.launchConfig.ignoreCertificateErrors
        )
    }
    private val messageWriter = MultiSinkMessageWriter()

    /**
     * The CDP identifier returned by `Page.addScriptToEvaluateOnNewDocument` for the page-world
     * (stealth) payload, or `null` while it has not been registered for this target yet.
     *
     * Keeping it makes the registration idempotent instead of adding one permanent copy of the
     * payload per navigation. See [registerPageWorldScript] and issue #11 section 4.
     */
    @Volatile
    private var pageWorldScriptId: String? = null

    private val driverHelper get() = WebDriverHelper(this, rpc, page, browserProtocol)

    /**
     * Handler for native JavaScript dialogs (alert, confirm, prompt).
     *
     * Subscribes to CDP [Page.javascriptDialogOpening] events so click/dblclick
     * handlers can detect when a dialog is blocking the page and act before
     * the post-click health check (which requires page responsiveness) hangs.
     *
     * Created lazily so the CDP subscription is established only when the
     * page is fully initialised (inside [enableAPIAgents0]), not during
     * constructor invocation.
     */
    val dialogHandler: DialogHandler by lazy {
        DialogHandler(browserProtocol).also { handler ->
            browserProtocol.remoteDevToolsOrNull?.let { devTools ->
                handler.subscribe(devTools)
            }
        }
    }

    private val closed = AtomicBoolean()

    /**
     * The last ChromeDriverException that was caught and swallowed (returning null to the caller).
     * Callers can check this field to distinguish "no result" from "error occurred".
     * */
    @Volatile
    var lastError: ChromeDriverException? = null

    var navigateUrl: String? = chromeTab.url
    private var credentials: Credentials? = null

    /**
     * Whether the per-driver navigation event listeners have been registered.
     *
     * They used to be registered on every navigation, leaking handlers and letting only the first
     * navigation's `Page.*` handlers fire under the single-slot dispatcher. Register them once
     * per driver and resolve the current [navigateEntry] at event time.
     */
    @Volatile
    private var navigationListenersRegistered = false

    /** Cached pre-compiled regex patterns for [probabilisticBlockedURLs] to avoid recompilation on every network request. */
    @Volatile
    private var cachedProbabilisticBlockedRegexes: List<Regex>? = null

    val isNetworkIdle get() = networkManager.isIdle

    /**
     * Hook applied to this driver once it is fully constructed and connected.
     *
     * This used to be invoked from the constructor's `init` block, which made it dead by
     * construction: `init` runs during superclass construction, before any subclass property
     * initializer or external assignment, so the hook could never be set in time. It is now
     * invoked from [onDriverCreated], which [PulsarBrowser] calls after the driver is created.
     *
     * See issue #11 section 5.
     */
    var fingerprintApplier: ((WebDriver) -> Unit)? = null

    /**
     * Shared helper: suppress ChromeIOException when the tab is already closed (normal operational state).
     * Re-throws if the tab is still open — the exception then indicates a real problem.
     */
    private fun propagateIfOpen(e: ChromeIOException) {
        if (e.isOpen && browserProtocol.isOpen) throw e
    }

    /**
     * Expose the underlying implementation, used for diagnosis purpose
     * */
    override val implementation: Any get() = browserProtocol

    override val snapshotService: SnapshotService get() = page.snapshot

    /**
     * Post-construction hook, invoked once the driver exists and its protocol is connected.
     *
     * Anything that needs a fully built driver — fingerprint application, per-session tuning —
     * belongs here rather than in a constructor initializer. Subclasses may override; call
     * `super.onDriverCreated()` to keep the [fingerprintApplier] seam working.
     */
    open fun onDriverCreated() {
        fingerprintApplier?.invoke(this)
    }

    override val isOpen get() = browserProtocol.isOpen

    override suspend fun healthy(): CheckState {
        val state = quickCheckHealthy()
        if (!state.isOK) {
            return state
        }

        // Extension-attached drivers use chrome.debugger.sendCommand (per-tab
        // CDP) through the Chrome Extension relay.  Browser-level commands
        // like Target.getTargets are not available — they fail even when the
        // tab is perfectly healthy.  Use isPageAlive() (→ Page.getFrameTree)
        // instead: a page-level command that works on every page type
        // (about:blank, images, normal pages, etc.) without requiring a
        // JavaScript execution context.
        val alive = if (browser.chrome is ExtensionChromeService) {
            browserProtocol.isPageAlive()
        } else {
            browserProtocol.isTargetAlive()
        }

        if (!alive) {
            return CheckState(
                ResourceStatus.SC_SERVICE_UNAVAILABLE,
                "WebDriver service unavailable - the target page is not alive"
            )
        }

        return CheckState(0, "WebDriver is healthy")
    }

    /**
     * Re-establishes the CDP connection to the backend tab after the link was
     * lost (e.g. machine sleep killed the websocket, or the backend tab was
     * closed). Keeps the SAME tab and browser — cookies and login state are
     * preserved.
     *
     * The fresh CDP session starts with no domains enabled, so the protocol
     * agents the driver needs (Page/DOM/Runtime/Network/CSS) are re-enabled
     * best-effort; subsequent navigations re-enable them anyway.
     *
     * @return true when the driver is open and healthy again
     */
    override suspend fun reconnect(): Boolean {
        if (browserProtocol.isOpen) return true

        val protocolReconnected = runCatching { browserProtocol.reconnect() }.getOrDefault(false)
        if (!protocolReconnected) return false

        runCatching { enableAPIAgents() }.onFailure {
            logger.warn("Failed to re-enable CDT agents after reconnect | {}", it.message)
        }

        return healthy().isOK
    }

    override suspend fun addBlockedURLs(urlPatterns: List<String>) {
        _blockedURLPatterns.addAll(urlPatterns)
    }

    @Throws(WebDriverException::class)
    override suspend fun navigate(entry: NavigateEntry) {
        navigateUrl = entry.userTypedUrl

        navigateHistory.add(entry)
        this.navigateEntry = entry
        // Keep navigateUrl in sync so currentUrl() fallback returns the latest navigation
        // target instead of a stale value from tab creation.
        this.navigateUrl = entry.userTypedUrl

        // Drop any frame scope BEFORE the navigation runs.  The frame tree is replaced
        // by the navigation, and `onFrameNavigated0` clears the scope once the event
        // arrives — but everything between this call and that event still resolves
        // element operations against the previous document's frame ids, so the
        // navigation's own post-navigation work could fail with a frame-scope error on
        // a navigation that actually succeeded.  Resetting here makes the window
        // non-existent instead of merely short.
        frameManager.reset()

        browser.emit(BrowserEvents.willNavigate, entry)

        rpc.invokeOnPage("enableAPIAgents") {
            enableAPIAgents()
        }

        rpc.invokeOnPage("navigate") {
            navigateInvaded(entry)
        }
    }

    override suspend fun reload() {
        // Same reasoning as [navigate]: a reload replaces the document, so a scope
        // selected for the previous one must not survive into it.
        frameManager.reset()
        resetNavigateEntry(navigateEntry.userTypedUrl.ifBlank { navigateUrl ?: "" })
        rpc.invokeOnPage("reload") {
            prepareNavigationTracking()
            browserProtocol.reloadPage()
        }
    }

    override suspend fun goBack() {
        // Fetch navigation history once before the retry-able invokeOnPage block.
        // This prevents a race condition where a retry re-fetches history after
        // the first navigateToHistoryEntry call has already shifted currentIndex.
        val history = browserProtocol.getNavigationHistory()
        val currentIndex = history.currentIndex
        val entries = history.entries
        val targetIndex = currentIndex - 1
        if (targetIndex < 0 || targetIndex >= entries.size) {
            logger.warn(
                "goBack: cannot navigate backward, no previous entry exists. " +
                        "currentIndex={}, entries.size={}", currentIndex, entries.size
            )
            return
        }
        val entryId = entries[targetIndex].id

        resetNavigateEntry(entries[targetIndex].url)
        rpc.invokeOnPage("goBack") {
            prepareNavigationTracking()
            browserProtocol.navigateToHistoryEntry(entryId)
        }
    }

    override fun userTypedUrl(): String = navigateEntry.userTypedUrl

    override suspend fun goForward() {
        // Fetch navigation history once before the retry-able invokeOnPage block.
        // This prevents a race condition where a retry re-fetches history after
        // the first navigateToHistoryEntry call has already shifted currentIndex.
        val history = browserProtocol.getNavigationHistory()
        val currentIndex = history.currentIndex
        val entries = history.entries
        val targetIndex = currentIndex + 1
        if (targetIndex < 0 || targetIndex >= entries.size) {
            logger.warn(
                "goForward: cannot navigate forward, no next entry exists. " +
                        "currentIndex={}, entries.size={}", currentIndex, entries.size
            )
            return
        }
        val entryId = entries[targetIndex].id

        resetNavigateEntry(entries[targetIndex].url)
        rpc.invokeOnPage("goForward") {
            prepareNavigationTracking()
            browserProtocol.navigateToHistoryEntry(entryId)
        }
    }

    /**
     * Starts a fresh [NavigateEntry] for a navigation that does not go through [navigate].
     *
     * `reload` / `goBack` / `goForward` replace the document too; without a new entry
     * `mainResponseStatus` / `mainResponseHeaders` would keep the previous navigation's values.
     */
    private fun resetNavigateEntry(url: String) {
        navigateEntry = NavigateEntry(url)
        navigateUrl = url
    }

    /** Enable network events and install navigation listeners once for this driver. */
    private suspend fun prepareNavigationTracking() {
        networkManager.enable()
        ensureNavigationListeners()
    }

    @Throws(WebDriverException::class)
    override suspend fun getCookies(): List<Map<String, String>> {
        return rpc.invokeOnPage("getCookies") { getCookies0() } ?: listOf()
    }

    override suspend fun deleteCookies(name: String, url: String?, domain: String?, path: String?) {
        rpc.invokeOnPage("deleteCookies") { cdpDeleteCookies(name, url, domain, path) }
    }

    override suspend fun clearBrowserCookies() {
        rpc.invokeOnPage("clearBrowserCookies") { browserProtocol.clearBrowserCookies() }
    }

    override suspend fun saveStorageState(): String {
        val mapper = nonNullJsonMapper
        val cookies = getCookies().map { toStorageStateCookie(it) }
        val origins = listOfNotNull(captureCurrentOriginLocalStorage())
        return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(
            mapOf(
                "cookies" to cookies,
                "origins" to origins,
            )
        )
    }

    override suspend fun loadStorageState(state: String): String {
        val mapper = nonNullJsonMapper
        val payload = mapper.readValue<StorageStatePayload>(state)
        val cookies = payload.cookies.map(::normalizeCookieForSet)
        if (cookies.isNotEmpty()) {
            browserProtocol.setCookies(cookies)
        }

        val originalUrl = currentUrl()
        var restoredOrigins = 0
        var restoredLocalStorageEntries = 0

        payload.origins.forEach { originState ->
            val origin = originState.origin.trim()
            require(origin.isNotEmpty()) { "Storage state origin must not be blank" }
            require(URLUtils.isStandard(origin)) { "Storage state origin must be a standard URL: $origin" }

            open(origin)
            restoreLocalStorage(originState.localStorage, mapper)
            restoredOrigins += 1
            restoredLocalStorageEntries += originState.localStorage.size
        }

        if (payload.origins.isNotEmpty() && originalUrl.isNotBlank() && currentUrl() != originalUrl) {
            open(originalUrl)
        }

        return mapper.writeValueAsString(
            StorageStateLoadSummary(
                cookies = cookies.size,
                origins = restoredOrigins,
                localStorageEntries = restoredLocalStorageEntries,
            )
        )
    }

    // Use the JavaScript version in super class
    override suspend fun selectFirstAttributeOrNull(selector: String, attrName: String): String? {
        val name = "selectFirstAttributeOrNull"
        return rpc.invokeOnElement(selector, name) {
            page.getAttribute(it, attrName)
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun evaluate(expression: String): Any? {
        return rpc.invokeOnPage("evaluate") { js.evaluate(expression) }
    }

    @Throws(WebDriverException::class)
    override suspend fun evaluateDetail(expression: String): JsEvaluation? {
        return rpc.invokeOnPage("evaluateDetail") {
            driverHelper.createJsEvaluate(
                js.evaluateDetail(expression)
            )
        }
    }

    /**
     * Evaluates [expression] in [world] and returns detailed evaluation metadata.
     *
     * The world-less overload prefers the driver's isolated world, which is where the
     * injected runtime lives.  [JsWorld.MAIN] evaluates against the document's default
     * execution context instead, so page-defined globals are visible — see [JsWorld].
     */
    @Throws(WebDriverException::class)
    override suspend fun evaluateDetail(expression: String, world: JsWorld): JsEvaluation? {
        return rpc.invokeOnPage("evaluateDetail") {
            driverHelper.createJsEvaluate(
                js.evaluateDetail(expression, world)
            )
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun evaluateValue(expression: String): Any? {
        return rpc.invokeOnPage("evaluateValue") {
            js.evaluateValue(expression)
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun evaluateValueDetail(expression: String): JsEvaluation? {
        return evaluateValueDetail(expression, awaitPromise = false)
    }

    @Throws(WebDriverException::class)
    override suspend fun evaluateValueDetail(expression: String, awaitPromise: Boolean): JsEvaluation? {
        return rpc.invokeOnPage("evaluateValueDetail") {
            val evaluate = js.evaluateValueDetail(expression, awaitPromise)
            driverHelper.createJsEvaluate(evaluate)
        }
    }

    /**
     * Evaluates [expression] in [world] and returns detailed evaluation metadata.
     *
     * [JsWorld.MAIN] is the world a caller asking to read the page's own JavaScript
     * state expects: `window.myApp` resolves instead of reading `undefined` from the
     * isolated runtime world.  See [JsWorld].
     */
    @Throws(WebDriverException::class)
    override suspend fun evaluateValueDetail(
        expression: String, awaitPromise: Boolean, world: JsWorld
    ): JsEvaluation? {
        return rpc.invokeOnPage("evaluateValueDetail") {
            val evaluate = js.evaluateValueDetail(expression, awaitPromise, world)
            driverHelper.createJsEvaluate(evaluate)
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun evaluateValue(selector: String, functionDeclaration: String): Any? {
        return evaluateValueDetail(selector, functionDeclaration)?.value
    }

    @Throws(WebDriverException::class)
    override suspend fun evaluateValueDetail(selector: String, functionDeclaration: String): JsEvaluation? {
        return rpc.invokeOnPage("evaluateValue") {
            val normalizedFunctionDeclaration = normalizeElementFunctionDeclaration(functionDeclaration)
            val callFunctionOn = js.callFunctionOn(selector, normalizedFunctionDeclaration)
            driverHelper.createJsEvaluate(callFunctionOn)
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun executeCdpCommand(method: String, params: Map<String, Any?>?): Any? {
        return rpc.invokeOnPage("executeCdpCommand") {
            val result = browserProtocol.executeCdpCommand(method, params)
            rememberDeviceMetricsOverride(method, params)
            result
        }
    }

    /**
     * Track the tab's active device-metrics override.
     *
     * A caller that configures emulation through raw CDP (`Emulation.setDeviceMetricsOverride`)
     * is invisible to [resize] and [navigate] otherwise, and both of those re-issue the
     * same CDP method — which replaces the override wholesale.  Remembering it here is
     * what lets them merge instead of destroy (see [deviceMetricsOverride]).
     */
    private fun rememberDeviceMetricsOverride(method: String, params: Map<String, Any?>?) {
        when (method) {
            "Emulation.setDeviceMetricsOverride" -> {
                deviceMetricsOverride = params?.toMap()
                logger.debug("Device metrics override recorded: {}", params)
            }

            "Emulation.clearDeviceMetricsOverride" -> {
                if (deviceMetricsOverride != null) {
                    logger.debug("Device metrics override cleared")
                }
                deviceMetricsOverride = null
            }
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun frameList(): List<FrameInfo> {
        return rpc.invokeOnPage("frameList") { frameManager.list() } ?: emptyList()
    }

    @Throws(WebDriverException::class)
    override suspend fun frameSwitch(frame: String): FrameInfo {
        return rpc.invokeOnPage("frameSwitch", message = "frame: [$frame]") { frameManager.switch(frame) }
            ?: throw WebDriverException("Cannot switch frame: the web driver is unavailable", driver = this)
    }

    @Throws(WebDriverException::class)
    override suspend fun frameMain() {
        rpc.invoke0("frameMain") { frameManager.switchToMainFrame() }
    }

    private fun normalizeElementFunctionDeclaration(functionDeclaration: String): String {
        val callable = functionDeclaration.trim().removeSuffix(";").trim()
        return """
            function() {
                return ($callable).call(this, this);
            }
        """.trimIndent()
    }

    @Throws(WebDriverException::class)
    override suspend fun generateLocator(selector: String): String? {
        val result = evaluateValue(selector, GENERATE_LOCATOR_JS)
        return result?.toString()?.takeIf { it.isNotEmpty() && it != "null" }
    }

    /**
     * Read the active tab URL with a tight per-call timeout — same rationale as
     * [AbstractWebDriver.currentUrl].  After `attach --cdp`, the browser-layer
     * recovery can register drivers whose per-target WebSocket was never opened;
     * evaluating JS against them blocks for the transport's native timeout (~30 s)
     * and hangs callers up the stack (notably `browser_tabs action=list`, which
     * iterates every registered driver).  2 s is enough for any live tab to answer;
     * a dead one falls back to [navigateUrl].
     */
    override suspend fun currentUrl(): String {
        val result = withTimeoutOrNull(2_000L) { evaluate("document.URL") }
        return result?.toString() ?: navigateUrl ?: ""
    }

    @Throws(WebDriverException::class)
    override suspend fun exists(selector: String): Boolean {
        return page.exists(selector)
    }

    /**
     * Wait until [selector] for [timeout] at most
     * */
    @Throws(WebDriverException::class)
    override suspend fun waitForSelector(selector: String, timeout: Duration, action: suspend () -> Unit): Duration {
        return waitUntil("waitForSelector", timeout) {
            val elementExists = exists(selector)
            if (!elementExists) {
                action()
            }
            elementExists
        }
    }

    @Suppress("unused") // Retained as an experimental alternative to AbstractWebDriver.waitForNavigation
    @Throws(WebDriverException::class)
    private suspend fun waitForNavigationExperimental(oldUrl: String, timeout: Duration): Duration {
        val startTime = Instant.now()

        try {
            val channel = Channel<String>()

            browserProtocol.onDocumentOpened {
                // keep oldUrl check for debugging / future use
                @Suppress("UNUSED_VARIABLE") val navigated = it.frame.url != oldUrl
                // emit(Navigation)
                channel.trySend("navigated")
            }

            channel.receive()
        } catch (e: ChromeDriverException) {
            rpc.interceptChromeException(e, "waitForNavigation $timeout")
        }

        return timeout - DateTimes.elapsedTime(startTime)
    }

    @Throws(WebDriverException::class)
    override suspend fun waitForPage(url: String, timeout: Duration): WebDriver? {
        return waitFor("waitForPage", timeout) { browser.findDriver(url) }
    }

    @Throws(WebDriverException::class)
    override suspend fun waitForFunction(pageFunction: String, timeout: Duration): WebDriver? {
        return waitFor("waitForFunction", timeout) {
            val res = evaluate(pageFunction)
            val isTruthy = res != null && res != false && res != "" && res != 0 && res != 0.0
            if (isTruthy) this else null
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun isVisible(selector: String): Boolean {
        return rpc.predicateOnPage("isVisible") {
            page.isVisible(selector)
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun check(selector: String) {
        setChecked(selector, true)
    }

    @Throws(WebDriverException::class)
    override suspend fun uncheck(selector: String) {
        setChecked(selector, false)
    }

    override suspend fun isChecked(selector: String): Boolean {
        return page.isChecked(selector)
    }

    @Throws(WebDriverException::class)
    private suspend fun setChecked(selector: String, shouldCheck: Boolean) {
        val actionName = if (shouldCheck) "check" else "uncheck"
        rpc.invokeOnElement(selector, actionName, scrollIntoView = true) { node ->
            withNodeObjectId(browserProtocol, node) { objectId ->
                val result = browserProtocol.callFunctionOn(
                    CheckableElementJs.SET_CHECKED_FUNCTION_DECLARATION,
                    objectId = objectId,
                    arguments = listOf(CallArgument(value = shouldCheck)),
                    returnByValue = true,
                    userGesture = true,
                    awaitPromise = true
                )

                if (result.exceptionDetails != null) {
                    throw WebDriverException("JS Error in $actionName: " + result.exceptionDetails?.exception?.description)
                }

                result.result.value as? Boolean ?: false
            } ?: false
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun mouseWheelDown(count: Int, deltaX: Double, deltaY: Double, delayMillis: Long) {
        val m = mouse ?: throw IllegalWebDriverStateException("Mouse not available", driver = this)
        try {
            // Pace before the first wheel tick (consistent with click/hover/type)
            gap("mouseWheel")
            repeat(count) { i ->
                if (i > 0) {
                    // delayMillis: > 0 = explicit delay, == 0 = no delay, < 0 = use policy default
                    when {
                        delayMillis > 0 -> gap(delayMillis)
                        delayMillis < 0 -> gap("mouseWheel")
                    }
                }

                rpc.invokeOnPage("mouseWheelDown") {
                    m.wheel(deltaX, deltaY)
                }
            }
        } catch (e: ChromeDriverException) {
            rpc.interceptChromeException(e, "mouseWheelDown")
        } catch (e: ChromeIOException) {
            propagateIfOpen(e)
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun mouseWheelUp(count: Int, deltaX: Double, deltaY: Double, delayMillis: Long) {
        val m = mouse ?: throw IllegalWebDriverStateException("Mouse not available", driver = this)
        try {
            // Pace before the first wheel tick (consistent with click/hover/type)
            gap("mouseWheel")
            repeat(count) { i ->
                if (i > 0) {
                    // delayMillis: > 0 = explicit delay, == 0 = no delay, < 0 = use policy default
                    when {
                        delayMillis > 0 -> gap(delayMillis)
                        delayMillis < 0 -> gap("mouseWheel")
                    }
                }

                rpc.invokeOnPage("mouseWheelUp") {
                    m.wheel(deltaX, deltaY)
                }
            }
        } catch (e: ChromeDriverException) {
            rpc.interceptChromeException(e, "mouseWheelUp")
        } catch (e: ChromeIOException) {
            propagateIfOpen(e)
        }
    }

    /**
     * Compute a timeout for mouse-wheel operations proportional to the scroll
     * distance.  The base 5 s covers the CDP round-trip; each additional
     * 1 000 px of combined delta adds 1 s, capped at 30 s.
     */
    private fun wheelTimeout(deltaX: Double, deltaY: Double): Long {
        val distance = max(abs(deltaX), abs(deltaY))
        val extra = (distance / 1000.0).roundToLong() * 1000L
        return maxOf(5_000L, minOf(30_000L, 5_000L + extra))
    }

    /**
     * Deliver one CDP wheel tick and report whether it actually went out.
     *
     * `false` covers both a CDP failure and a [timeoutMillis] timeout — the condition the
     * DOM fallbacks in [mouseWheel] exist for. A caller cancellation (session closed,
     * coroutine cancelled) is rethrown instead of answered with a fallback: replaying the
     * tick against a page nobody is waiting for only delays the teardown.
     */
    private suspend fun deliverWheelTick(timeoutMillis: Long, tick: suspend () -> Unit): Boolean =
        try {
            withTimeoutOrNull(timeoutMillis) {
                tick()
                true
            } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }

    @Throws(WebDriverException::class)
    override suspend fun mouseWheel(deltaX: Double, deltaY: Double) {
        val m = mouse ?: throw IllegalWebDriverStateException("Mouse not available", driver = this)
        rpc.invokeOnPage("mouseWheel") {
            // Primary: CDP mouse wheel — dispatches trusted wheel DOM events that
            // page listeners can observe (required for interactive fixtures).
            // Fallback: replay the tick through the DOM when CDP fails (bypasses the
            // Input.dispatchMouseEvent wheel race condition crbug.com/444929150). The
            // replay is one wheel tick at the current cursor position: listeners observe
            // it and the scroll lands only when no {passive: false} listener canceled it.
            // A tick CDP already delivered before timing out cannot be retracted, so the
            // page may observe two ticks in that case.
            val delivered = deliverWheelTick(wheelTimeout(deltaX, deltaY)) {
                m.wheel(deltaX, deltaY)
            }
            if (!delivered) {
                js.evaluate(wheelFallbackPageJs(m.currentX, m.currentY, deltaX, deltaY))
            }
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun mouseWheel(selector: String, deltaX: Double, deltaY: Double) {
        try {
            rpc.invokeOnElement(selector, "mouseWheel", scrollIntoView = true) { node ->
                gap("mouseWheel")
                val point = emulator.getInteractPoint(node, "center", useRandomOffset = true)
                    ?: return@invokeOnElement
                val m = mouse ?: return@invokeOnElement
                // Primary: CDP mouse wheel — dispatches trusted wheel DOM events.
                // Fallback: replay the tick on the element resolved above (no selector
                // re-query, so quotes or backslashes in the selector cannot break the
                // script); same contract as the page-level fallback: the event fires
                // first and the scroll lands only when no {passive: false} listener
                // canceled it.
                val delivered = deliverWheelTick(wheelTimeout(deltaX, deltaY)) {
                    m.moveTo(point, steps = 1)
                    m.wheel(deltaX, deltaY)
                }
                if (!delivered) {
                    val dispatched = withNodeObjectId(browserProtocol, node) { objectId ->
                        browserProtocol.callFunctionOn(
                            WHEEL_FALLBACK_ELEMENT_JS,
                            objectId = objectId,
                            arguments = listOf(
                                CallArgument(value = deltaX),
                                CallArgument(value = deltaY),
                                CallArgument(value = point.x),
                                CallArgument(value = point.y),
                            ),
                            returnByValue = true
                        ).result.value
                    }
                    // null means the replay never ran (stale node, JS error), so the page
                    // was not scrolled; a cancelled event reports false and is a
                    // legitimate outcome, not a failure.
                    if (dispatched == null) {
                        logger.warn("Wheel fallback did not run, the page was not scrolled | selector: {}", selector)
                    }
                }
            }
        } catch (e: ChromeDriverException) {
            rpc.interceptChromeException(e, "mouseWheel")
        } catch (e: ChromeIOException) {
            propagateIfOpen(e)
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun mouseMove(x: Double, y: Double) {
        rpc.invokeOnPage("mouseMove") { mouse?.moveTo(x, y) }
    }

    /**
     * [mouseMove] with an explicit coordinate space.
     *
     * `viewport` (the default) is the native CDP space and is passed through
     * unchanged. `document` coordinates — the space of `snapshot --boxes` /
     * `htmlsnapshot` boxes — are converted by the engine immediately before the
     * move, because only the engine can read the scroll position the conversion
     * needs. Doing the subtraction in the caller is what produced silently wrong
     * clicks: the caller's `scrollY` was measured at snapshot time while the
     * action ran after an `scrollIntoView` it never saw.
     *
     * The residual race is inherent to CDP: the measurement and the dispatch are
     * two messages, so a page that scrolls exactly between them can still shift
     * the target. Prefer a selector/ref-based action when one exists.
     *
     * @throws WebDriverException on an unknown space or an unreadable scroll offset
     */
    @Throws(WebDriverException::class)
    override suspend fun mouseMoveAt(
        x: Double,
        y: Double,
        space: String,
        steps: Int,
        durationMillis: Long,
    ) {
        val viewportPoint = when (space.trim().lowercase()) {
            "", "viewport", "client" -> PointD(x, y)
            "document", "page", "absolute" -> {
                val raw = rpc.invokeOnPage("mouseMoveAt") {
                    evaluateDetail(SCROLL_POSITION_JS)?.value
                }
                val parts = raw?.toString()?.split(',')
                val scrollX = parts?.getOrNull(0)?.trim()?.toDoubleOrNull()
                    ?: throw WebDriverException("Cannot read the page scroll position for document-space mouseMoveAt")
                val scrollY = parts.getOrNull(1)?.trim()?.toDoubleOrNull()
                    ?: throw WebDriverException("Cannot read the page scroll position for document-space mouseMoveAt")
                PointD(x - scrollX, y - scrollY)
            }
            else -> throw WebDriverException(
                "Unsupported mouseMoveAt space '$space' (expected 'document' or 'viewport')"
            )
        }

        if (steps <= 0 && durationMillis <= 0) {
            mouseMove(viewportPoint.x, viewportPoint.y)
            return
        }

        // Explicit pacing: bypass the human-like defaults so a caller asking for
        // three 20 ms steps gets exactly that. The distance-derived step count
        // only fills in for a duration-only request.
        val m = mouse ?: throw IllegalWebDriverStateException(
            "Mouse not available: the driver is not active (session closed or page detached)",
            driver = this
        )
        val distance = hypot(viewportPoint.x - m.currentX, viewportPoint.y - m.currentY)
        val stepCount = if (steps > 0) steps else max(1, min(30, (distance / 20.0).toInt()))
        val perStepDelay = if (durationMillis > 0) {
            (durationMillis / stepCount).coerceAtLeast(1)
        } else {
            50L
        }
        m.moveTo(viewportPoint.x, viewportPoint.y, steps = stepCount, delayMillis = perStepDelay)
    }

    /**
     * Presses a mouse button at the current cursor position.
     *
     * The event is synthesized in the page, so it reaches listeners but performs no
     * default action: it does not focus the target, start a text selection/drag or
     * set the CSS `:active` state, and `isTrusted` is false. Use [click] when the
     * browser default actions matter.
     *
     * TODO: use BrowserProtocol to implement mouseDown: BrowserProtocol → Browser Input System → Hit Testing → DOM → JS Event
     * */
    @Throws(WebDriverException::class)
    override suspend fun mouseDown(button: String, clickCount: Int) {
        // DOM button index (PointerEvent.button) and bitmask (event.buttons) differ:
        // left = 0/1, middle = 1/4, right = 2/2.
        val btnIndex = when (button) {
            "right" -> 2
            "middle" -> 1
            else -> 0
        }
        val btnMask = when (button) {
            "right" -> 2
            "middle" -> 4
            else -> 1
        }
        val currentX = mouse?.currentX ?: 0.0
        val currentY = mouse?.currentY ?: 0.0
        val script = """
            (() => {
                const x = $currentX;
                const y = $currentY;
                const target = document.elementFromPoint(x, y);
                if (!target) return;
                target.dispatchEvent(new PointerEvent('pointerdown', { pointerId: 1, pointerType: 'mouse', isPrimary: true, button: $btnIndex, buttons: $btnMask, bubbles: true, cancelable: true, composed: true, view: window, clientX: x, clientY: y, detail: $clickCount }));
                target.dispatchEvent(new MouseEvent('mousedown', { button: $btnIndex, buttons: $btnMask, bubbles: true, cancelable: true, composed: true, view: window, clientX: x, clientY: y, detail: $clickCount }));
            })()
        """.trimIndent()
        rpc.invokeOnPage("mouseDown") { evaluate(script) }
    }

    /**
     * Releases a mouse button at the current cursor position.
     *
     * Like [mouseDown], the synthesized event has no default action and is untrusted.
     *
     * TODO: use BrowserProtocol to implement mouseUp: BrowserProtocol → Browser Input System → Hit Testing → DOM → JS Event
     * */
    @Throws(WebDriverException::class)
    override suspend fun mouseUp(button: String, clickCount: Int) {
        val btnIndex = when (button) {
            "right" -> 2
            "middle" -> 1
            else -> 0
        }
        val currentX = mouse?.currentX ?: 0.0
        val currentY = mouse?.currentY ?: 0.0
        val script = """
            (() => {
                const x = $currentX;
                const y = $currentY;
                const target = document.elementFromPoint(x, y);
                if (!target) return;
                target.dispatchEvent(new PointerEvent('pointerup', { pointerId: 1, pointerType: 'mouse', isPrimary: true, button: $btnIndex, buttons: 0, bubbles: true, cancelable: true, composed: true, view: window, clientX: x, clientY: y, detail: $clickCount }));
                target.dispatchEvent(new MouseEvent('mouseup', { button: $btnIndex, buttons: 0, bubbles: true, cancelable: true, composed: true, view: window, clientX: x, clientY: y, detail: $clickCount }));
            })()
        """.trimIndent()
        rpc.invokeOnPage("mouseUp") { evaluate(script) }
    }

    @Throws(WebDriverException::class)
    override suspend fun moveMouseTo(selector: String, deltaX: Int, deltaY: Int) {
        try {
            val node = rpc.invokeOnPage("scrollIntoViewIfNeeded") {
                page.scrollIntoViewIfNeeded(selector)
            } ?: return

            val offset = OffsetD(4.0, 4.0)
            if (!isActive) return

            rpc.invokeOnPage("moveMouseTo") {
                val point = ClickableDOM(browserProtocol, node, offset).clickablePoint().value
                if (point != null) {
                    val point2 = PointD(point.x + deltaX, point.y + deltaY)
                    mouse?.moveTo(point2)
                }
                gap()
            }
        } catch (e: ChromeDriverException) {
            rpc.interceptChromeException(e, "moveMouseTo")
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun hover(selector: String) {
        bringToFront()
        rpc.invokeOnElement(selector, "hover", scrollIntoView = true) { node ->
            waitForScrollSettled(selector)
            emulator.hover(node, position = "center")
        }
    }

    /**
     * Whether native JavaScript dialogs (alert, confirm, prompt) should be
     * auto-accepted when detected after a click or dblclick operation.
     *
     * When enabled, [dialogHandler.drainAutoDismiss] is called before each
     * click to clear any stale dialogs, and any dialog that opens during the
     * click is accepted immediately via CDP [Page.handleJavaScriptDialog].
     *
     * Useful for batch/crawl/automation workloads where manual dialog
     * handling is not feasible.
     */
    var autoDismissDialogs: Boolean
        get() = dialogHandler.isAutoDismissEnabled
        set(value) {
            if (value) dialogHandler.enableAutoDismiss() else dialogHandler.disableAutoDismiss()
        }

    @Throws(WebDriverException::class)
    override suspend fun click(selector: String, count: Int) {
        // Drain any stale dialog before clicking — a leftover dialog from a
        // previous operation would block CDP health checks and deadlock the
        // current click.  DialogHandler handles the deferral/no-op when the
        // queue is empty.
        dialogHandler.dismissAllPending()

        rpc.invokeOnElement(selector, "click", scrollIntoView = true) { node ->
            waitForScrollSettled(selector)
            val isWindows = org.apache.commons.lang3.SystemUtils.IS_OS_WINDOWS
            // On Windows, CDP Input.dispatchMouseEvent (mousePressed/mouseReleased)
            // does not reliably trigger DOM click events in headless Chrome.
            // Use a DOM click as the sole mechanism (skip CDP mouse events to
            // avoid double-firing).  On Linux/macOS the CDP path works reliably.
            if (isWindows) {
                emulator.click(
                    node, count, position = "center", modifier = null,
                    delayMillis = 0, dispatchCdpMouseEvents = false,
                )
                dispatchDomClick(node, count)
            } else {
                val delayMillis = randomDelayMillis("click")
                emulator.click(node, count, position = "center", modifier = null, delayMillis = delayMillis)
            }
        }

        // If the click triggered a dialog and auto-dismiss is enabled, accept
        // it now.  This prevents the post-click health check inside
        // invokeOnElement → invokeWithRetry from hanging because the page's
        // main thread is blocked by the dialog.
        dialogHandler.drainAutoDismiss()
    }

    @Throws(WebDriverException::class)
    override suspend fun click(selector: String, modifier: String) {
        // Drain stale dialogs before clicking (see single-click note above).
        dialogHandler.dismissAllPending()

        rpc.invokeOnElement(selector, "click", scrollIntoView = true) { node ->
            val delayMillis = randomDelayMillis("click")
            waitForScrollSettled(selector)
            emulator.click(node, 1, position = "center", modifier = modifier, delayMillis = delayMillis)
            // No DOM fallback for modifier clicks: the CDP modifier bitmask
            // (Ctrl/Shift/Alt/Meta) has no equivalent in HTMLElement.click()
            // or dispatchEvent, and adding a DOM fallback on top of CDP would
            // double-fire on Windows where both paths work.
        }

        dialogHandler.drainAutoDismiss()
    }

    @Throws(WebDriverException::class)
    override suspend fun selectOption(selector: String, values: List<String>): List<String> {
        val jsonValues = jsonMapper.writeValueAsString(values)

        val result = rpc.invokeOnElement(selector, "selectOption") { node ->
            withNodeObjectId(browserProtocol, node) { objectId ->
                val res = browserProtocol.callFunctionOn(
                    SELECT_OPTION_JS,
                    objectId = objectId,
                    arguments = listOf(CallArgument(value = jsonValues)),
                    returnByValue = true
                )

                if (res.exceptionDetails != null) {
                    throw WebDriverException("JS Error in selectOption: " + res.exceptionDetails?.exception?.description)
                }

                val resultValue = res.result.value

                if (resultValue is List<*>) {
                    resultValue.filterIsInstance<String>()
                } else {
                    listOf()
                }
            } ?: listOf()
        }

        return result ?: listOf()
    }

    override suspend fun dblclick(selector: String) {
        dblclick(selector, "")
    }

    /**
     * Double-click on the element identified by [selector], optionally with a
     * [modifier] key held.
     *
     * Unlike [click], `dblclick` does **not** require the element to be
     * focusable — many real-world double-click targets are generic `<div>`
     * elements with event listeners but no `tabindex`.  The element is scrolled
     * into view and the dblclick sequence is dispatched without an explicit
     * `DOM.focus()` call.
     */
    @Throws(WebDriverException::class)
    override suspend fun dblclick(selector: String, modifier: String) {
        // Drain stale dialogs before double-clicking (same rationale as click).
        dialogHandler.dismissAllPending()

        rpc.invokeOnElement(selector, "dblclick", scrollIntoView = true) { node ->
            val isWindows = org.apache.commons.lang3.SystemUtils.IS_OS_WINDOWS
            val hasModifier = modifier.isNotBlank()
            if (isWindows && !hasModifier) {
                // Windows, no modifier: use DOM click as sole mechanism to
                // avoid double-firing from CDP mouse events + synthetic DOM.
                emulator.click(
                    node, 2, position = "center", modifier = null,
                    delayMillis = 0, dispatchCdpMouseEvents = false,
                )
                dispatchDomClick(node, 2)
            } else if (hasModifier) {
                // Any platform with a modifier (Shift/Ctrl/Alt/Meta): use CDP
                // path — the modifier bitmask has no equivalent in
                // HTMLElement.click() or MouseEvent dispatch.
                emulator.click(node, 2, position = "center", modifier = modifier)
            } else {
                // Non-Windows, no modifier: standard CDP double-click.
                emulator.click(node, 2)
            }
            gap("dblclick")
        }

        dialogHandler.drainAutoDismiss()
    }

    /**
     * Dispatch DOM click(s) on the given element matching the W3C UI Events
     * standard event sequence.
     *
     * On Windows, CDP `Input.dispatchMouseEvent` does not reliably trigger
     * DOM click events in headless Chrome.  This method produces the full
     * event sequence as the sole click mechanism:
     *
     *   `pointerdown → mousedown → pointerup → mouseup → click`
     *
     * where `click` uses [HTMLElement.click] to trigger default actions
     * (navigation, form submission).  For count = 2 the sequence repeats
     * twice and ends with `dblclick`.
     *
     * [HTMLElement.click] per spec only fires `click` — it does not fire
     * `pointerdown`, `pointerup`, `mousedown`, `mouseup`, or `dblclick`,
     * so those are dispatched explicitly with correct property values
     * (`buttons` = 1 during press, 0 on release; `detail` = click count).
     * Coordinates are taken from the element's bounding rect center.
     *
     * @param node  The element to click.
     * @param count Number of consecutive clicks (1 = single, 2 = double).
     */
    private suspend fun dispatchDomClick(node: NodeRef, count: Int) {
        withNodeObjectId(browserProtocol, node) { objectId ->
            when (count) {
                1 -> {
                    browserProtocol.callFunctionOn(
                        """function() {
                             if (this instanceof HTMLElement) {
                               var r = this.getBoundingClientRect();
                               var cx = r.left + r.width / 2;
                               var cy = r.top + r.height / 2;
                               var detail = 1;
                               emitClick(this, cx, cy, detail);
                             }
                             function emitClick(el, cx, cy, d) {
                               var ptr = new PointerEvent('pointerdown', {bubbles:true,cancelable:true,view:window,pointerId:1,pointerType:'mouse',isPrimary:true,clientX:cx,clientY:cy,buttons:1,button:0,detail:d});
                               var md  = new MouseEvent('mousedown', {bubbles:true,cancelable:true,view:window,clientX:cx,clientY:cy,buttons:1,button:0,detail:d});
                               el.dispatchEvent(ptr);
                               el.dispatchEvent(md);
                               ptr = new PointerEvent('pointerup', {bubbles:true,cancelable:true,view:window,pointerId:1,pointerType:'mouse',isPrimary:true,clientX:cx,clientY:cy,buttons:0,button:0,detail:d});
                               var mu  = new MouseEvent('mouseup', {bubbles:true,cancelable:true,view:window,clientX:cx,clientY:cy,buttons:0,button:0,detail:d});
                               el.dispatchEvent(ptr);
                               el.dispatchEvent(mu);
                               el.click();
                             }
                           }""",
                        objectId = objectId,
                        returnByValue = false,
                        userGesture = true,
                    )
                }
                2 -> {
                    browserProtocol.callFunctionOn(
                        """function() {
                             if (this instanceof HTMLElement) {
                               var r = this.getBoundingClientRect();
                               var cx = r.left + r.width / 2;
                               var cy = r.top + r.height / 2;
                               emitClick(this, cx, cy, 1);
                               emitClick(this, cx, cy, 2);
                               this.dispatchEvent(new MouseEvent('dblclick', {bubbles:true,cancelable:true,view:window,detail:2}));
                             }
                             function emitClick(el, cx, cy, d) {
                               var ptr = new PointerEvent('pointerdown', {bubbles:true,cancelable:true,view:window,pointerId:1,pointerType:'mouse',isPrimary:true,clientX:cx,clientY:cy,buttons:1,button:0,detail:d});
                               var md  = new MouseEvent('mousedown', {bubbles:true,cancelable:true,view:window,clientX:cx,clientY:cy,buttons:1,button:0,detail:d});
                               el.dispatchEvent(ptr);
                               el.dispatchEvent(md);
                               ptr = new PointerEvent('pointerup', {bubbles:true,cancelable:true,view:window,pointerId:1,pointerType:'mouse',isPrimary:true,clientX:cx,clientY:cy,buttons:0,button:0,detail:d});
                               var mu  = new MouseEvent('mouseup', {bubbles:true,cancelable:true,view:window,clientX:cx,clientY:cy,buttons:0,button:0,detail:d});
                               el.dispatchEvent(ptr);
                               el.dispatchEvent(mu);
                               el.click();
                             }
                           }""",
                        objectId = objectId,
                        returnByValue = false,
                        userGesture = true,
                    )
                }
                else -> {
                    repeat(count) { i ->
                        browserProtocol.callFunctionOn(
                            """function(detail) {
                                 if (this instanceof HTMLElement) {
                                   var r = this.getBoundingClientRect();
                                   var cx = r.left + r.width / 2;
                                   var cy = r.top + r.height / 2;
                                   var ptr = new PointerEvent('pointerdown', {bubbles:true,cancelable:true,view:window,pointerId:1,pointerType:'mouse',isPrimary:true,clientX:cx,clientY:cy,buttons:1,button:0,detail:detail});
                                   var md  = new MouseEvent('mousedown', {bubbles:true,cancelable:true,view:window,clientX:cx,clientY:cy,buttons:1,button:0,detail:detail});
                                   this.dispatchEvent(ptr);
                                   this.dispatchEvent(md);
                                   ptr = new PointerEvent('pointerup', {bubbles:true,cancelable:true,view:window,pointerId:1,pointerType:'mouse',isPrimary:true,clientX:cx,clientY:cy,buttons:0,button:0,detail:detail});
                                   var mu  = new MouseEvent('mouseup', {bubbles:true,cancelable:true,view:window,clientX:cx,clientY:cy,buttons:0,button:0,detail:detail});
                                   this.dispatchEvent(ptr);
                                   this.dispatchEvent(mu);
                                   this.click();
                                 }
                               }""",
                            objectId = objectId,
                            returnByValue = false,
                            userGesture = true,
                            arguments = listOf(CallArgument(value = i + 1)),
                        )
                    }
                }
            }
        }
    }

    /**
     * Resize the tab's viewport.
     *
     * `Emulation.setDeviceMetricsOverride` replaces the whole override, so a plain
     * `resize` used to reset an active device emulation's `deviceScaleFactor` to the
     * browser default and `mobile` to false: the new size came back at dpr 1 while the
     * command reported success, and nothing in the output said the emulation was gone.
     * When an override is active (see [deviceMetricsOverride]) its scale factor and
     * mobile flag are carried over, so a resize changes the size and nothing else; the
     * log states what was preserved.
     */
    @Throws(WebDriverException::class)
    override suspend fun resize(width: Int, height: Int) {
        rpc.invokeOnPage("resize") {
            val active = deviceMetricsOverride
            val deviceScaleFactor = (active?.get("deviceScaleFactor") as? Number)?.toDouble() ?: 0.0
            val mobile = active?.get("mobile") as? Boolean ?: false
            if (active != null) {
                logger.info(
                    "Resizing to {}x{} keeps the active device emulation (deviceScaleFactor={}, mobile={})",
                    width, height, deviceScaleFactor, mobile
                )
            }
            browserProtocol.setDeviceMetricsOverride(
                width = width, height = height, deviceScaleFactor = deviceScaleFactor, mobile = mobile
            )
            deviceMetricsOverride = linkedMapOf(
                "width" to width,
                "height" to height,
                "deviceScaleFactor" to deviceScaleFactor,
                "mobile" to mobile,
            )
        }
    }

    /**
     * Accept (OK) the current JavaScript dialog (alert, confirm, prompt).
     *
     * Uses a direct CDP [Page.handleJavaScriptDialog] call — bypassing
     * [rpc.invokeOnPage] — because native dialogs block the page's main
     * thread, making any health check that requires page responsiveness
     * (e.g. [Runtime.evaluate]) hang or time out.  The CDP dialog command
     * is browser-level and completes even while the page is blocked.
     */
    @Throws(WebDriverException::class)
    override suspend fun dialogAccept(promptText: String?) {
        browserProtocol.handleJavaScriptDialog(accept = true, promptText = promptText)
    }

    /**
     * Dismiss (Cancel) the current JavaScript dialog.
     *
     * Same direct-CDP rationale as [dialogAccept].
     */
    @Throws(WebDriverException::class)
    override suspend fun dialogDismiss() {
        browserProtocol.handleJavaScriptDialog(accept = false)
    }

    @Throws(WebDriverException::class)
    override suspend fun focus(selector: String) {
        // we can return false if the element is not focusable
        rpc.invokeDeferredSilently("focus") { page.focusOnSelector(selector) }
    }

    @Throws(WebDriverException::class)
    override suspend fun type(text: String, selector: String?) {
        if (selector.isNullOrBlank()) {
            rpc.invokeOnPage("type") {
                keyboard?.type(text, randomDelayMillis("type"))
                gap("type")
            }
            return
        }

        rpc.invokeOnElement(selector, "type") {
            val node = page.focusOnSelector(selector) ?: return@invokeOnElement
            emulator.click(node, 1, position = "right")
            // Ensure the cursor is at the end of any existing text so that
            // typed characters append rather than prepend.
            try {
                js.evaluate(
                    "document.querySelector('${selector.replace("'", "\\'")}')" +
                    ".setSelectionRange(99999, 99999)"
                )
            } catch (_: Exception) {
                // Non-text elements don't support setSelectionRange — ignore.
            }
            keyboard?.type(text, randomDelayMillis("type"))
            gap("type")
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun fill(selector: String, text: String) {
        // Match the pattern used by type(): resolve the element first, then
        // explicitly focus inside the lambda.  A fill that cannot run must
        // never silently succeed (ok=true with nothing filled, observed in
        // CI's Docker headless Chrome): unresolved/unfocusable elements throw
        // here, making the failure visible and letting invokeWithRetry retry
        // transient CDP focus failures.
        val filled = rpc.invokeOnElement(selector, "fill") {
            val node = page.focusOnSelector(selector)
                ?: throw WebDriverException(
                    "fill failed: element cannot be focused | selector: $selector",
                    driver = this
                )

            clear(node)

            emulator.click(node, 1, "right")

            // Ensure cursor is at the end of any remaining text after clear
            try {
                js.evaluate(
                    "document.querySelector('${selector.replace("'", "\\'")}')" +
                    ".setSelectionRange(99999, 99999)"
                )
            } catch (_: Exception) {
                // Non-text elements don't support setSelectionRange — ignore.
            }

            // Inter-character delay for Input.insertText CDP calls.
            //
            // Keyboard.type() dispatches each character via Input.insertText,
            // which sends a CDP command to Chrome.  Chrome processes the command
            // synchronously (the CDP response confirms the text was delivered),
            // but the resulting DOM events (input, keypress) are dispatched
            // asynchronously on the page's event loop.  If the next insertText
            // arrives before the prior one's DOM events have fully propagated,
            // Chrome may coalesce or drop input events — the page never sees
            // the missing characters and syncState() is never called.
            //
            // This is especially acute in Docker headless Chrome where the
            // event loop runs under constrained CPU/Memory, so DOM event
            // processing is slower than on a developer workstation.
            //
            // A hardcoded 10ms was tried (commit d904be750) but proved
            // insufficient in CI; a single-digit-ms gap is not enough headroom
            // for Chrome's async event pipeline under load.
            //
            // Using randomDelayMillis("type") — the same 90-240ms bucket that
            // type() uses (InteractSettings.DEFAULT_DELAY_POLICY) — gives each
            // insertText → DOM-event cycle enough time to complete before the
            // next character arrives, matching type()'s proven reliability.
            keyboard?.type(text, randomDelayMillis("type"))

            gap("fill")

            // Verify the text actually landed. Despite the delays above, fill()
            // was still observed to silently no-op in CI's Docker headless Chrome
            // (value stayed empty with ok=true) while type() worked — the exact
            // mechanism (dropped insertText events / focus loss under CPU
            // pressure) could not be reproduced outside that environment.
            //
            // Trigger only when the field can actually hold typed text and is
            // still EMPTY after typing: that is precisely the observed failure
            // mode, and it cannot false-positive on masked/transforming inputs
            // (non-empty value), readOnly/disabled fields (input blocked by
            // design), or contenteditable elements (no value property, where
            // keyboard input works fine).
            if (text.isNotEmpty() && isTextHoldingElement(node) && getLiveValueOrEmpty(node).isEmpty()) {
                logger.warn(
                    "fill: typed text did not land, falling back to JS value set | selector: {} | text: '{}'",
                    selector, text
                )
                setValueViaJs(node, text)

                if (getLiveValueOrEmpty(node).isEmpty()) {
                    // Throw so invokeWithRetry retries instead of reporting a
                    // phantom success (ok=true with nothing filled).
                    throw WebDriverException(
                        "fill failed: value is still empty after typing and JS fallback | selector: $selector",
                        driver = this
                    )
                }
            }

            true
        } ?: false

        if (!filled) {
            // The fill lambda never ran: either the element lookup inside
            // invokeOnElement returned null, or the driver reported itself
            // unhealthy.  Fail loudly instead of silently.
            throw WebDriverException(
                "fill failed: element not found or driver unavailable | selector: $selector",
                driver = this
            )
        }
    }

    /**
     * Whether the element can hold typed text: exposes a writable `value`
     * property (input/textarea) and is neither readOnly nor disabled.
     * Contenteditable and plain elements do not qualify, and [fill]'s
     * verification must skip them: keyboard input works for them via
     * Input.insertText, and an empty/blocked value is by design.
     */
    @Throws(WebDriverException::class)
    private suspend fun isTextHoldingElement(node: NodeRef): Boolean {
        return withNodeObjectId(browserProtocol, node) { objectId ->
            browserProtocol.callFunctionOn(
                """function() {
                    return this
                        && typeof this.value !== 'undefined'
                        && !this.readOnly
                        && !this.disabled;
                }""",
                objectId = objectId,
                returnByValue = true
            ).result.value as? Boolean ?: false
        } ?: false
    }

    /**
     * Last-resort value setter used by [fill] when trusted keyboard input does
     * not land. Sets the value property directly and dispatches bubbling
     * `input`/`change` events so page listeners (and framework two-way
     * bindings) observe the change, mirroring the observable effect of
     * `Input.insertText` (which also fires `input` but no key events).
     */
    @Throws(WebDriverException::class)
    private suspend fun setValueViaJs(node: NodeRef, text: String) {
        withNodeObjectId(browserProtocol, node) { objectId ->
            browserProtocol.callFunctionOn(
                """function(text) {
                    if (typeof this.focus === 'function') { this.focus(); }
                    this.value = text;
                    this.dispatchEvent(new Event('input', { bubbles: true }));
                    this.dispatchEvent(new Event('change', { bubbles: true }));
                }""",
                objectId = objectId,
                returnByValue = false,
                userGesture = true,
                arguments = listOf(CallArgument(value = text)),
            )
        }
    }

    @Throws(WebDriverException::class)
    private suspend fun getLiveValueOrEmpty(node: NodeRef): String {
        // value exists both as an HTML attribute and a JavaScript property, but the property represents the
        // current state, which may differ from the attribute.
        // | 类型        | 含义        | 是否随运行时变化                |
        //| --------- | --------- | ----------------------- |
        //| attribute | HTML 初始声明 | ❌ 不变（除非手动 setAttribute） |
        //| property  | DOM 当前状态  | ✅ 会变（用户交互 / JS 修改）      |

        return withNodeObjectId(browserProtocol, node) { objectId ->
            browserProtocol.callFunctionOn(
                "function() { return this && typeof this.value !== 'undefined' ? this.value : null; }",
                objectId = objectId,
                returnByValue = true
            ).result.value?.toString() ?: ""
        } ?: ""
    }

    @Throws(WebDriverException::class)
    private suspend fun clear(node: NodeRef) {
        // value exists both as an HTML attribute and a JavaScript property, but the property represents the
        // current state, which may differ from the attribute.
        // | 类型        | 含义        | 是否随运行时变化                |
        //| --------- | --------- | ----------------------- |
        //| attribute | HTML 初始声明 | ❌ 不变（除非手动 setAttribute） |
        //| property  | DOM 当前状态  | ✅ 会变（用户交互 / JS 修改）      |

        var liveValue = getLiveValueOrEmpty(node)
        var n = 3
        while (n-- > 0 && liveValue.isNotEmpty()) {
            // it's an input element, we should click on the right side of the element,
            // so the cursor appears at the tail of the text
            emulator.click(node, 1, "right")

            if (liveValue.length > 5) {
                // select all text and delete
                //press('Control+A'); // macOS 用 Meta+A, normalized in `keyboard?.press`
                //press('Delete');
                keyboard?.press("Control+A", randomDelayMillis("delete"))
                keyboard?.press("Delete", randomDelayMillis("delete"))
            } else {
                keyboard?.delete(liveValue.length, randomDelayMillis("delete"))
            }

            liveValue = getLiveValueOrEmpty(node)
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun upload(selector: String, paths: List<String>) {
        rpc.invokeOnElement(selector, "upload", focus = true) { node ->
            browserProtocol.setFileInputFiles(files = paths, nodeId = node.nodeId)
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun press(key: String, selector: String?) {
        if (selector.isNullOrBlank()) {
            rpc.invokeOnPage("press") {
                keyboard?.press(key, randomDelayMillis("press"))
                // CDP-dispatched Enter may not trigger implicit form submission (HTML spec §4.10.2.2).
                // Explicitly submit the nearest form as a safety net. See trySubmitFormOnEnter().
                if (key == "Enter") {
                    trySubmitFormOnEnter()
                }
                gap("press")
            }
            return
        }

        rpc.invokeOnElement(selector, "press") {
            val node = page.focusOnSelector(selector) ?: return@invokeOnElement
            emulator.click(node, 1, position = "right")
            // Ensure the cursor is at the end of any existing text so that the
            // pressed key appends rather than prepends.  CDP focus + click may
            // leave the cursor at position 0 on some platforms.
            try {
                js.evaluate(
                    "document.querySelector('${selector.replace("'", "\\'")}')" +
                    ".setSelectionRange(99999, 99999)"
                )
            } catch (_: Exception) {
                // Non-text elements (buttons, divs) don't support setSelectionRange.
                // Silently ignore — the press will still work for non-text targets.
            }
            keyboard?.press(key, randomDelayMillis("press"))
            // CDP-dispatched Enter may not trigger implicit form submission (HTML spec §4.10.2.2).
            // Explicitly submit the nearest form as a safety net. See trySubmitFormOnEnter().
            if (key == "Enter") {
                trySubmitFormOnEnter()
            }
            gap("press")
        }
    }

    /**
     * Triggers form submission when the active element is a form-control inside a `<form>`.
     *
     * **Why this exists:**
     *
     * CDP `Input.dispatchKeyEvent` (used by `keyboard?.press("Enter")`) sends trusted
     * `keydown` / `keypress` DOM events, but Chromium does not reliably fire the browser's
     * *implicit form submission* default action (HTML spec §4.10.2.2) for synthesized
     * input — even when the events are marked trusted. The result is that pressing Enter
     * on a search box inside a `<form>` dispatches the correct DOM events, yet the form
     * never submits and the page never navigates.
     *
     * This method is a safety net: after the CDP key events land, it checks whether the
     * active element is a form-control eligible for implicit submission, and if so
     * explicitly calls `form.requestSubmit()` (with fallback to `form.submit()`).
     *
     * **Elements excluded (Enter does *not* implicitly submit for these):**
     * - `<textarea>` — Enter inserts a newline
     * - `<input type="radio|checkbox|file|button|reset|submit|image|hidden">`
     * - Any element not inside a `<form>`
     */
    private suspend fun trySubmitFormOnEnter() {
        runCatching {
            browserProtocol.evaluate(
                expression = TRY_SUBMIT_FORM_ON_ENTER_JS,
                returnByValue = true,
            )
        }.onFailure {
            logger.debug("Safety-net form submission after Enter key failed: {}", it.brief())
        }
    }

    /**
     * Presses and holds a key, like a human keeping it down.
     *
     * The event goes through CDP `Input.dispatchKeyEvent`, so it is trusted and the
     * browser's default actions apply: Tab moves focus, arrow keys scroll, and a held
     * Shift is reflected in the characters typed afterwards. The previous
     * implementation dispatched an untrusted DOM `KeyboardEvent` instead, which
     * notified page listeners but performed none of those actions — `keyDown("Tab")`
     * did not move focus and `keyDown("a")` typed nothing.
     *
     * Release with [keyUp]. The held modifier is tracked by the shared keyboard
     * emulator, so [type]/[fill]/[press] carry it while it is down; mouse actions take
     * their modifier explicitly through [click]'s `modifier` argument.
     *
     * [key] must name a single key (`a`, `Enter`, `Shift`, ...). Combinations such as
     * `Shift+A` are not accepted — use [press] for those.
     */
    @Throws(WebDriverException::class)
    override suspend fun keyDown(key: String) {
        rpc.invokeOnPage("keyDown") {
            val kb = keyboard
                ?: throw IllegalWebDriverStateException("Keyboard not available", driver = this)
            try {
                kb.down(key)
            } catch (e: IllegalArgumentException) {
                throw WebDriverException("Unknown key: >$key<", e, this)
            }
        }
    }

    /**
     * Releases a key previously pressed with [keyDown].
     * See [keyDown] for why the event is dispatched through CDP.
     */
    @Throws(WebDriverException::class)
    override suspend fun keyUp(key: String) {
        rpc.invokeOnPage("keyUp") {
            val kb = keyboard
                ?: throw IllegalWebDriverStateException("Keyboard not available", driver = this)
            try {
                kb.up(key)
            } catch (e: IllegalArgumentException) {
                throw WebDriverException("Unknown key: >$key<", e, this)
            }
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun scrollTo(selector: String): Double {
        rpc.invokeDeferredSilently("scrollTo") { page.scrollIntoViewIfNeeded(selector) }
        return (evaluate("window.scrollY") as? Number)?.toDouble() ?: 0.0
    }

    @Throws(WebDriverException::class)
    override suspend fun dragAndDrop(selector: String, deltaX: Int, deltaY: Int) {
        try {
            val node = rpc.invokeOnPage("scrollIntoViewIfNeeded") {
                page.scrollIntoViewIfNeeded(selector)
            }

            if (node == null) {
                throw WebDriverException("Failed to scroll element into view: $selector", driver = this)
            }

            // Use randomized offset like in click() for better anti-detection
            val deltaOffsetX = 4.0 + Random.nextInt(4)
            val deltaOffsetY = 4.0 + Random.nextInt(4)  // Add randomization to Y offset
            val offset = OffsetD(deltaOffsetX, deltaOffsetY)

            if (!isActive) throw IllegalWebDriverStateException("BrowserProtocol is not active", driver = this)
            val m = mouse ?: throw IllegalWebDriverStateException("Mouse not available", driver = this)

            rpc.invokeOnPage("dragAndDrop") {
                val clickableDOM = ClickableDOM(browserProtocol, node, offset)
                val clickableResult = clickableDOM.clickablePoint()
                val startPoint = clickableResult.value

                if (startPoint == null) {
                    throw WebDriverException(
                        "Element is not clickable/draggable: $selector | ${clickableResult.message}", driver = this
                    )
                }

                // Calculate target point relative to start point
                val targetPoint = PointD(startPoint.x + deltaX, startPoint.y + deltaY)

                // Validate target point coordinates
                if (targetPoint.x < 0 || targetPoint.y < 0) {
                    throw WebDriverException(
                        "Target point has negative coordinates: $targetPoint (from: $startPoint, delta: $deltaX, $deltaY)",
                        driver = this
                    )
                }

                tracer?.trace("dragAndDrop | from: {} to: {} | delta: {}, {}", startPoint, targetPoint, deltaX, deltaY)

                // Use mouse to perform drag-and-drop via BrowserProtocol drag events
                m.dragAndDrop(startPoint, targetPoint, randomDelayMillis("dragAndDrop"))

                gap()
            }
        } catch (e: ChromeDriverException) {
            rpc.interceptChromeException(e, "dragAndDrop")
        }
    }

    /**
     * Returns `true` if [selector] is a snapshot element reference (e.g. `e5`,
     * `e79`) that must be resolved via CDP backend node ID rather than
     * `document.querySelector`.
     */
    private fun isSnapshotRef(selector: String): Boolean {
        val trimmed = selector.trim()
        return trimmed.startsWith("e") && trimmed.length > 1
                && trimmed.substring(1).all { it.isDigit() }
    }

    /**
     * Drags the element identified by [sourceSelector] onto the element identified
     * by [targetSelector].
     *
     * This override resolves both `backend:N` and `eN` (snapshot) node references
     * (which `document.querySelector` cannot handle) via [page.dom.queryLocator]
     * before dispatching the HTML5 drag sequence through CDP.  Plain CSS selectors
     * delegate to the default JS-based implementation in [WebDriver.drag].
     */
    @Throws(WebDriverException::class)
    override suspend fun drag(sourceSelector: String, targetSelector: String) {
        val needsSourceResolution = sourceSelector.startsWith("backend:") || isSnapshotRef(sourceSelector)
        val needsTargetResolution = targetSelector.startsWith("backend:") || isSnapshotRef(targetSelector)

        if (!needsSourceResolution && !needsTargetResolution) {
            super.drag(sourceSelector, targetSelector)
            return
        }

        rpc.invokeOnPage("drag") {
            val sourceNode = page.dom.queryLocator(sourceSelector)
                ?: throw WebDriverException("Source element was not found: $sourceSelector", driver = this@PulsarWebDriver)
            val targetNode = page.dom.queryLocator(targetSelector)
                ?: throw WebDriverException("Target element was not found: $targetSelector", driver = this@PulsarWebDriver)

            withNodeObjectId(browserProtocol, sourceNode) { sourceObjectId ->
                withNodeObjectId(browserProtocol, targetNode) { targetObjectId ->
                    val script = """
                        function() {
                            const source = this;
                            const target = arguments[0];
                            if (typeof DataTransfer === 'undefined' || typeof DragEvent === 'undefined') {
                                return JSON.stringify({
                                    ok: false,
                                    error: 'HTML5 drag-and-drop APIs are not available in the current page context'
                                });
                            }

                            const sourceRect = source.getBoundingClientRect();
                            const targetRect = target.getBoundingClientRect();
                            const sourceX = Math.round(sourceRect.left + sourceRect.width / 2);
                            const sourceY = Math.round(sourceRect.top + sourceRect.height / 2);
                            const targetX = Math.round(targetRect.left + targetRect.width / 2);
                            const targetY = Math.round(targetRect.top + targetRect.height / 2);
                            const dataTransfer = new DataTransfer();

                            const fire = (element, type, clientX, clientY) => {
                                const event = new DragEvent(type, {
                                    bubbles: true,
                                    cancelable: true,
                                    composed: true,
                                    dataTransfer,
                                    clientX,
                                    clientY
                                });
                                element.dispatchEvent(event);
                            };

                            fire(source, 'dragstart', sourceX, sourceY);
                            fire(target, 'dragenter', targetX, targetY);
                            fire(target, 'dragover', targetX, targetY);
                            fire(target, 'drop', targetX, targetY);
                            fire(source, 'dragend', targetX, targetY);

                            return JSON.stringify({ ok: true });
                        }
                    """.trimIndent()

                    val result = browserProtocol.callFunctionOn(
                        script,
                        objectId = sourceObjectId,
                        arguments = listOf(CallArgument(objectId = targetObjectId)),
                        returnByValue = true,
                        userGesture = true,
                        awaitPromise = true
                    )

                    val json = (result.result.value as? String) ?: "{}"
                    val parsed = runCatching { jacksonObjectMapper().readTree(json) }.getOrNull()
                    if (parsed?.get("ok")?.asBoolean() != true) {
                        val error = parsed?.get("error")?.asText() ?: "Unknown drag failure"
                        throw WebDriverException(
                            "Failed to drag '$sourceSelector' to '$targetSelector': $error",
                            driver = this@PulsarWebDriver
                        )
                    }
                }
            }

            gap()
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun outerHTML(selector: String): String? {
        return rpc.invokeOnElement(selector, "outerHTML") { node ->
            when {
                node.isNull() -> null
                // Use the JS serializer to inject vi attributes from the WeakMap
                // during serialization, without mutating the live DOM.
                // Falls back to native outerHTML when no vi data has been computed.
                else -> {
                    val escapedSelector = selector.replace("\\", "\\\\").replace("'", "\\'")
                    val expression = "__pulsar_utils__.getAnnotatedOuterHTML('$escapedSelector')"
                    js.evaluateValue(expression) as? String
                }
            }
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun ariaSnapshot(boxes: Boolean): String {
        return rpc.invokeDeferredSilently("ariaSnapshot") { page.ariaSnapshot() } ?: ""
    }

    @Throws(WebDriverException::class)
    override suspend fun ariaSnapshot(viewports: String, boxes: Boolean): String {
        val viewportIndices = ViewportSpec.parse(viewports) ?: return ariaSnapshot()
        return rpc.invokeDeferredSilently("ariaSnapshot") { page.ariaSnapshot(viewportIndices) } ?: ""
    }

    @Throws(WebDriverException::class)
    override suspend fun ariaSnapshot(options: AriaSnapshotOptions): String {
        return rpc.invokeDeferredSilently("ariaSnapshot") { page.ariaSnapshot(options) } ?: ""
    }

    @Throws(WebDriverException::class)
    override suspend fun querySelectorAll(selector: String): List<NodeRef> {
        return rpc.invokeOnPage("select") { page.dom.queryLocatorAll(selector) } ?: listOf()
    }

    @Throws(WebDriverException::class)
    override suspend fun selectFirstTextOrNull(selector: String): String? {
        return rpc.invokeOnElement(selector, "selectFirstTextOrNull") { node ->
            when {
                node.isNull() -> null
                else -> {
                    withNodeObjectId(browserProtocol, node) { objectId ->
                        val remoteObject = browserProtocol.callFunctionOn(
                            SELECT_FIRST_TEXT_JS, objectId = objectId, returnByValue = true
                        )
                        // TODO: performance issue for large text (memory copy)
                        remoteObject.result.value?.toString()
                    }
                }
            }
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun selectTextAll(selector: String): List<String> {
        val safeSelector = page.dom.normalizeSelector(selector, true) ?: selector
        val json = evaluate("__pulsar_utils__.selectTextAll('$safeSelector')")?.toString() ?: "[]"
        return jsonMapper.readValue(json)
    }

    override suspend fun selectAttributes(selector: String): Map<String, String> {
        val safeSelector = page.dom.normalizeSelector(selector, true) ?: selector
        val json = evaluate("__pulsar_utils__.selectAttributes('$safeSelector')")?.toString() ?: return mapOf()
        val attributes: List<String> = jsonMapper.readValue(json)
        return attributes.zipWithNext().associate { it }
    }

    @Throws(WebDriverException::class)
    override suspend fun selectAttributeAll(selector: String, attrName: String, start: Int, limit: Int): List<String> {
        val end = start + limit
        val safeSelector = page.dom.normalizeSelector(selector, true) ?: selector
        val encodedAttrName = jsonMapper.writeValueAsString(attrName)

        val expression = "__pulsar_utils__.selectAttributeAll('$safeSelector', $encodedAttrName, $start, $end)"
        val json = evaluate(expression)?.toString() ?: return listOf()
        return jsonMapper.readValue(json)
    }

    @Throws(WebDriverException::class)
    override suspend fun setAttribute(selector: String, attrName: String, attrValue: String) {
        val safeSelector = page.dom.normalizeSelector(selector, true) ?: selector
        val encodedName = jsonMapper.writeValueAsString(attrName)
        val encodedValue = jsonMapper.writeValueAsString(attrValue)
        evaluate("__pulsar_utils__.setAttribute('$safeSelector', $encodedName, $encodedValue)")
    }

    @Throws(WebDriverException::class)
    override suspend fun setAttributeAll(selector: String, attrName: String, attrValue: String) {
        val safeSelector = page.dom.normalizeSelector(selector, true) ?: selector
        val encodedName = jsonMapper.writeValueAsString(attrName)
        val encodedValue = jsonMapper.writeValueAsString(attrValue)
        evaluate("__pulsar_utils__.setAttributeAll('$safeSelector', $encodedName, $encodedValue)")
    }

    // --------------------------- Property helpers ---------------------------
    @Throws(WebDriverException::class)
    override suspend fun selectFirstPropertyValueOrNull(selector: String, propName: String): String? {
        val safeSelector = page.dom.normalizeSelector(selector, true) ?: selector
        val encodedPropName = jsonMapper.writeValueAsString(propName)
        return evaluateValue("__pulsar_utils__.selectFirstPropertyValue('$safeSelector', $encodedPropName)")?.toString()
    }

    @Throws(WebDriverException::class)
    override suspend fun selectPropertyValueAll(
        selector: String, propName: String, start: Int, limit: Int
    ): List<String> {
        val end = start + limit
        val safeSelector = page.dom.normalizeSelector(selector, true) ?: selector
        val encodedPropName = jsonMapper.writeValueAsString(propName)
        val expression = "__pulsar_utils__.selectPropertyValueAll('$safeSelector', $encodedPropName, $start, $end)"
        val json = evaluate(expression)?.toString() ?: return listOf()
        return jsonMapper.readValue(json)
    }

    @Throws(WebDriverException::class)
    override suspend fun setProperty(selector: String, propName: String, propValue: String) {
        val safeSelector = page.dom.normalizeSelector(selector, true) ?: selector
        val encodedName = jsonMapper.writeValueAsString(propName)
        val encodedValue = jsonMapper.writeValueAsString(propValue)
        evaluate("__pulsar_utils__.setProperty('$safeSelector', $encodedName, $encodedValue)")
    }

    @Throws(WebDriverException::class)
    override suspend fun setPropertyAll(selector: String, propName: String, propValue: String) {
        val safeSelector = page.dom.normalizeSelector(selector, true) ?: selector
        val encodedName = jsonMapper.writeValueAsString(propName)
        val encodedValue = jsonMapper.writeValueAsString(propValue)
        evaluate("__pulsar_utils__.setPropertyAll('$safeSelector', $encodedName, $encodedValue)")
    }

    @Throws(WebDriverException::class)
    override suspend fun clickTextMatches(selector: String, pattern: String, count: Int) {
        val safeSelector = page.dom.normalizeSelector(selector, true) ?: selector
        val encodedPattern = jsonMapper.writeValueAsString(pattern)
        evaluate("__pulsar_utils__.clickTextMatches('$safeSelector', $encodedPattern)")
    }

    @Throws(WebDriverException::class)
    override suspend fun clickMatches(selector: String, attrName: String, pattern: String, count: Int) {
        val safeSelector = page.dom.normalizeSelector(selector, true) ?: selector
        val encodedAttrName = jsonMapper.writeValueAsString(attrName)
        val encodedPattern = jsonMapper.writeValueAsString(pattern)
        evaluate("__pulsar_utils__.clickMatches('$safeSelector', $encodedAttrName, $encodedPattern)")
    }

    @Throws(WebDriverException::class)
    override suspend fun clickablePoint(selector: String): PointD? {
        try {
            return rpc.invokeOnPage("clickablePoint") {
                val node = page.scrollIntoViewIfNeeded(selector)
                ClickableDOM.create(browserProtocol, node)?.clickablePoint()?.value
            }
        } catch (e: ChromeDriverException) {
            lastError = e
            logger.warn("Failed to get clickablePoint for [{}] | {}", selector, e.message)
            rpc.interceptChromeException(e, "clickablePoint")
        }

        return null
    }

    /**
     * Returns the element's border box in **viewport** CSS pixels.
     *
     * Measuring must not change what is being measured (M3/I4): the previous
     * implementation always scrolled the element into view first, so the number
     * returned was the pre-scroll position while the page ended up somewhere
     * else — a single read could not be trusted, and two reads of the same
     * element disagreed. Now:
     *
     * 1. the element is located **without scrolling**;
     * 2. if the box already intersects the viewport, it is returned as is, so a
     *    visible element costs no scroll and the page stays put;
     * 3. only an off-screen box is scrolled into view, and the measurement then
     *    waits for the scroll to settle (smooth scrolling commits
     *    asynchronously) before reading the box again.
     */
    @Throws(WebDriverException::class)
    override suspend fun boundingBox(selector: String): RectD? {
        try {
            return rpc.invokeOnPage("boundingBox") {
                val node = page.dom.queryLocator(selector) ?: return@invokeOnPage null
                val clickableDOM = ClickableDOM.create(browserProtocol, node) ?: return@invokeOnPage null
                val initialBox = clickableDOM.boundingBox() ?: return@invokeOnPage null
                if (isBoxInViewport(initialBox)) {
                    return@invokeOnPage initialBox
                }
                page.scrollIntoViewIfNeeded(selector)
                waitForScrollSettled(selector)
                clickableDOM.boundingBox() ?: initialBox
            }
        } catch (e: ChromeDriverException) {
            lastError = e
            logger.warn("Failed to get boundingBox for [{}] | {}", selector, e.message)
            rpc.interceptChromeException(e, "boundingBox")
        }

        return null
    }

    /**
     * Whether [box] (viewport CSS pixels) overlaps the current layout viewport.
     *
     * A zero-sized box counts as invisible: a zero-width element still has a
     * measurable border box, but scrolling it into view would not make it
     * observable, and treating it as visible keeps `get box` from moving the
     * page on its behalf.
     */
    private suspend fun isBoxInViewport(box: RectD): Boolean {
        if (!(box.width > 0.0) || !(box.height > 0.0)) {
            return false
        }
        val viewport = browserProtocol.getLayoutMetrics().cssLayoutViewport
        val width = viewport.clientWidth.toDouble()
        val height = viewport.clientHeight.toDouble()
        return box.x < width && box.y < height && box.x + box.width > 0.0 && box.y + box.height > 0.0
    }

    /**
     * This method scrolls element into view if needed, and then uses
     * {@link screenshot.screenshot} to take a screenshot of the element.
     * If the element is detached from DOM, the method throws an error.
     */
    @Throws(WebDriverException::class)
    override suspend fun screenshot(fullPage: Boolean): String? {
        return try {
            rpc.invokeOnPage("screenshot") {
                screenshot.screenshot(fullPage)
            }
        } catch (e: ChromeDriverException) {
            lastError = e
            logger.warn("Failed to take screenshot (fullPage=$fullPage) | {}", e.message)
            rpc.interceptChromeException(e, "screenshot")
            null
        }
    }

    /**
     * This method scrolls element into view if needed, and then uses
     * {@link page.screenshot} to take a screenshot of the element.
     * If the element is detached from DOM, the method throws an error.
     */
    @Throws(WebDriverException::class)
    override suspend fun screenshot(selector: String): String? {
        return try {
            page.scrollIntoViewIfNeeded(selector) ?: return null
            // Force the page stop all navigations and pending resource fetches.
            rpc.invokeOnPage("screenshot") { screenshot.screenshot(selector) }
        } catch (e: ChromeDriverException) {
            lastError = e
            logger.warn("Failed to take screenshot for [{}] | {}", selector, e.message)
            rpc.interceptChromeException(e, "screenshot")
            null
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun screenshot(rect: RectD): String? {
        return try {
            // Force the page stop all navigations and pending resource fetches.
            rpc.invokeOnPage("screenshot") { screenshot.screenshot(rect) }
        } catch (e: ChromeDriverException) {
            lastError = e
            logger.warn("Failed to take screenshot for rect {} | {}", rect, e.message)
            rpc.interceptChromeException(e, "screenshot")
            null
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun pdf(): String? {
        return try {
            rpc.invokeOnPage("pdf") {
                val result = browserProtocol.printToPDF(
                    printBackground = true,
                    transferMode = PrintToPDFTransferMode.RETURN_AS_BASE_64,
                )
                result.data
            }
        } catch (e: ChromeDriverException) {
            rpc.interceptChromeException(e, "pdf")
            null
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun pageSource(): String? {
        return rpc.invokeOnPage("pageSource") {
            // Use the JS serializer that injects vi attributes from a WeakMap
            // during serialization, without mutating the live DOM.
            // Falls back to outerHTML when no vi data has been computed
            // (e.g., content-length estimation before compute() is called).
            val expression = "__pulsar_utils__.getAnnotatedHTML()"
            js.evaluateValue(expression) as? String
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun nanoDOMTree(): NanoDOMTree? {
        return rpc.invokeOnPage("nanoDOMTree") {
            val snapshotOptions = SnapshotOptions()
            val domState = page.snapshot.getDOMState(snapshotOptions = snapshotOptions)
            domState.serializableTree.toNanoTreeInRange()
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun browserUseState(target: PageTarget, snapshotOptions: SnapshotOptions): BrowserUseState {
        // invokeOnPage returns null when the driver's health check fails (e.g. the
        // browser was closed while a session kept the driver). The previous `!!`
        // turned that documented null into a NullPointerException that crashed
        // callers (agent sessions reusing a torn-down driver). Degrade to the
        // dummy state so callers can still proceed (and typically recover by
        // navigating) instead of crashing.
        return rpc.invokeOnPage("browserUseState") {
            page.snapshot.getBrowserUseState(target, snapshotOptions)
        } ?: BrowserUseState.DUMMY
    }

    override suspend fun bringToFront() {
        rpc.invokeDeferredSilently("bringToFront") {
            browserProtocol.bringToFront()
            browser.frontDriver = this
        }
    }

    override fun awaitTermination() {
        browserProtocol.awaitTermination()
    }

    override suspend fun loadResource(url: String): NetworkResourceResponse {
        val options = LoadNetworkResourceOptions(
            disableCache = false, includeCredentials = false
        )

        val response = rpc.invokeOnPage("loadNetworkResource") {
            val frameId = browserProtocol.getFrameTree().frame.id
            val resource = browserProtocol.loadNetworkResource(frameId, url, options)
            NetworkResourceResponse.from(resource)
        }

        return response ?: NetworkResourceResponse()
    }

    /**
     * Close the tab hold by this driver.
     * */
    override fun close() {
        browser.destroyDriver(this)
        closeMe()
    }

    fun closeMe() {
        super.close()

        if (closed.compareAndSet(false, true)) {
            runCatching { browserProtocol.close() }.onFailure { warnForClose(this, it) }
        }
    }

    @Throws(WebDriverException::class)
    override suspend fun pause() {
        rpc.invokeOnPage("pause") { browserProtocol.stopLoading() }
    }

    @Throws(WebDriverException::class)
    override suspend fun stop() {
        navigateEntry.stopped = true
        if (!isActive) {
            return
        }

        try {
            handleRedirect()

            if (browser.isGUI) {
                // in gui mode, just stop the loading, so we can diagnose
                browserProtocol.stopLoading()
            } else {
                // go to about:blank, so the browser stops the previous page and releases all resources
                navigate(ChromeImpl.ABOUT_BLANK_PAGE)
            }
        } catch (e: ChromeIOException) {
            if (!e.isOpen || !browserProtocol.isOpen) {
                // intentionally ignored: the chrome is closed
            }
        } catch (e: ChromeDriverException) {
            try {
                rpc.interceptChromeException(e, "terminate")
            } catch (e: Exception) {
                logger.error("[Unexpected]", e)
            }
        }
    }

    override fun toString() = "Driver#$id"

    @Throws(ChromeIOException::class)
    suspend fun enableAPIAgents() {
        rpc.invokeOnPage("enableAPIAgents") {
            enableAPIAgents0()
        }
    }

    @Throws(ChromeIOException::class)
    private suspend fun enableAPIAgents0() {
        try {
            browserProtocol.pageEnable()
            browserProtocol.domEnable()
            // Runtime.enable is the canonical CDP-leak signal used by bot detection, and the
            // driver does not need it: execution context ids come from Page.createIsolatedWorld,
            // Runtime.evaluate works without it, and no Runtime.* event is consumed anywhere in
            // the library. It is off by default; opt back in with
            // browser.launch.runtime.enable=true only when relying on Runtime.consoleAPICalled,
            // Runtime.exceptionThrown or Runtime.executionContextCreated. See issue #11 section 8.
            if (settings.launchConfig.runtimeEnable) {
                browserProtocol.runtimeEnable()
            } else {
                logger.trace("Runtime.enable is off (browser.launch.runtime.enable=false)")
            }
            browserProtocol.networkEnable()
            browserProtocol.cssEnable()

            if (resourceBlockProbability > 1e-6) {
                browserProtocol.fetchEnable()
            }

            val proxyUsername = browser.id.fingerprint.proxyEntry?.username
            if (!proxyUsername.isNullOrBlank()) {
                // allow all url patterns
                val patterns = listOf(RequestPattern())
                browserProtocol.fetchEnable(patterns, true)
            }
        } catch (e: Exception) {
            logger.warn("Failed to enable CDT agents", e)
            throw ChromeIOException("Failed to enable CDT agents", e)
        }
    }

    /**
     * Navigate to the page and inject scripts.
     * */
    private suspend fun navigateInvaded(entry: NavigateEntry) {
        val url = entry.userTypedUrl

        // Ensure the actual viewport matches the dimensions that will be injected
        // into the JS config via addScriptToEvaluateOnNewDocument. Without this,
        // a pooled tab may have a different viewport from a previous task,
        // causing the JS config values (viewPortWidth/viewPortHeight) to be
        // out of sync with window.innerWidth/innerHeight.
        val viewport = settings.viewportSize
        // Report a screen size together with the viewport: leaving screenWidth/screenHeight
        // unset made the page report innerWidth (1920) > screen.width (1680) on smaller
        // displays, a combination no real browser produces. See issue #11 section 7.
        val screen = ScreenMetrics.effectiveScreen(viewport)
        browserProtocol.setDeviceMetricsOverride(
            mobile = false,
            width = viewport.width,
            height = viewport.height,
            deviceScaleFactor = 0.0,
            screenWidth = screen.width,
            screenHeight = screen.height,
        )

        // The normalisation above replaces the whole override, so a device emulation
        // the caller configured would be gone after a `goto` while surviving a reload —
        // an asymmetry with no explanation in the output.  Re-apply it: on a navigation
        // the caller asked for, the emulation is the more specific instruction.
        deviceMetricsOverride?.let { active ->
            val mobile = active["mobile"] as? Boolean ?: false
            val deviceScaleFactor = active["deviceScaleFactor"] as? Double
                ?: (active["deviceScaleFactor"] as? Number)?.toDouble()
                ?: 0.0
            val emulatedWidth = (active["width"] as? Number)?.toInt() ?: viewport.width
            val emulatedHeight = (active["height"] as? Number)?.toInt() ?: viewport.height
            browserProtocol.setDeviceMetricsOverride(
                mobile = mobile,
                width = emulatedWidth,
                height = emulatedHeight,
                deviceScaleFactor = deviceScaleFactor,
                screenWidth = (active["screenWidth"] as? Number)?.toInt() ?: screen.width,
                screenHeight = (active["screenHeight"] as? Number)?.toInt() ?: screen.height,
            )
            logger.info(
                "Re-applied the active device emulation after navigation: {}x{} @dpr {}, mobile={}",
                emulatedWidth, emulatedHeight, deviceScaleFactor, mobile
            )
        }

        addScriptToEvaluateOnNewDocument()

        if (blockedURLs.isNotEmpty()) {
            // Blocks URLs from loading.
            browserProtocol.setBlockedURLs(blockedURLs)
        }

        prepareNavigationTracking()

        val proxyEntry = browser.id.fingerprint.proxyEntry
        if (proxyEntry?.username != null) {
            credentials = Credentials(proxyEntry.username!!, proxyEntry.password)
            credentials?.let { networkManager.authenticate(it) }
        }

        if (URLUtils.isLocalFile(url)) {
            // serve local file, for example:
            // local file path:
            // C:\Users\pereg\AppData\Local\Temp\pulsar\test.txt
            // converted to:
            // http://localfile.org?path=QzpcVXNlcnNccGVyZWdcQXBwRGF0YVxMb2NhbFxUZW1wXHB1bHNhclx0ZXN0LnR4dA==
            //
            // DISCUSS: support URI format in the system, for example: file:///C:/Users/pereg/AppData/Local/Temp/pulsar/test.txt
            openLocalFile(url)
        } else {
            val result = page.navigate(url, referrer = entry.pageReferrer)
            val errorText = result?.errorText
            if (!errorText.isNullOrBlank()) {
                entry.navigationError = errorText
                logger.warn("Navigation failed | {} | {}", url, errorText)
                throw ChromeDriverException("Failed to navigate to $url: $errorText")
            }
        }
    }

    /**
     * Registers the navigation event listeners once per driver.
     *
     * The handlers resolve [navigateEntry] at event time so they always update the navigation
     * that is currently in progress, without accumulating duplicate handlers across navigations.
     */
    private fun ensureNavigationListeners() {
        if (navigationListenersRegistered) return
        synchronized(this) {
            if (navigationListenersRegistered) return

            networkManager.on1(NetworkEvents.RequestWillBeSent) { event: RequestWillBeSent ->
                val entry = navigateEntry
                rpc.invoke0("onRequestWillBeSent") { onRequestWillBeSent(entry, event) }
            }
            networkManager.on1(NetworkEvents.ResponseReceived) { event: ResponseReceived ->
                val entry = navigateEntry
                rpc.invoke0("onResponseReceived") { onResponseReceived(entry, event) }
            }
            browserProtocol.onFrameNavigated {
                val entry = navigateEntry
                rpc.invoke("onFrameNavigated") { onFrameNavigated(entry, it) }
            }
            browserProtocol.onDocumentOpened {
                val entry = navigateEntry
                rpc.invoke("onDocumentOpened") { entry.mainRequestCookies = getCookies0() }
            }
            browserProtocol.onWindowOpen {
                rpc.invoke("onWindowOpen") { onWindowOpen(it) }
            }

            navigationListenersRegistered = true
        }
    }

    private suspend fun openLocalFile(url: String) {
        val path = URLUtils.localURLToPath(url)
        val uri = path.toUri()
        val result = page.navigate(uri.toString())
        val errorText = result?.errorText
        if (!errorText.isNullOrBlank()) {
            navigateEntry.navigationError = errorText
            logger.warn("Local file navigation failed | {} | {}", url, errorText)
            throw ChromeDriverException("Failed to navigate to $url: $errorText")
        }
    }

    private fun onWindowOpen(event: WindowOpen) {
        logger.debug("Window opened | {} | {}", event.url, outgoingPages.size)

        val driver = browser.runCatching { newDriver(event.url) }.onFailure { warnInterruptible(this, it) }.getOrNull()
        if (driver != null) {
            driver.opener = this
            this.outgoingPages.add(driver)
        }
    }

    private suspend fun onRequestWillBeSent(entry: NavigateEntry, event: RequestWillBeSent) {
        if (!entry.userTypedUrl.startsWith("http")) {
            // This can happen for the following cases:
            // 1. non-http resources, for example, ftp, ws, etc.
            // 2. chrome's internal page, for example, about:blank, chrome://settings/, chrome://settings/system, etc.
            return
        }

        if (!URLUtils.isStandard(entry.userTypedUrl)) {
            logger.warn("Invalid url to sent to the browser | {}", entry.userTypedUrl)
            return
        }

        tracer?.trace("onRequestWillBeSent | driver | requestId: {}", event.requestId)

        // Try to get the RequestWillBeSentExtraInfo which contains cookies
        val extraInfo = networkManager.getRequestWillBeSentExtraInfo(event.requestId)

        val chromeNavigateEntry = ChromeNavigateEntry(entry)
        chromeNavigateEntry.updateStateBeforeRequestSent(event, extraInfo)

        // simulate blocking logic
        val isMinor = chromeNavigateEntry.isMinorResource(event)
        if (isMinor && isBlocked(event.request.url)) {
            browserProtocol.failRequest(event.requestId, ErrorReason.ABORTED)
        }

        // handle user-defined events
    }

    private fun isBlocked(url: String): Boolean {
        if (url in blockedURLs) {
            return true
        }

        if (resourceBlockProbability > 1e-6) {
            // Pre-compile regex patterns once per call; the underlying list rarely changes.
            val regexes = cachedProbabilisticBlockedRegexes
            val patterns = if (regexes != null && regexes.size == probabilisticBlockedURLs.size) {
                regexes
            } else {
                probabilisticBlockedURLs.map { it.toRegex() }.also {
                    cachedProbabilisticBlockedRegexes = it
                }
            }
            if (patterns.any { url.matches(it) }) {
                return Random.nextInt(100) / 100.0f < resourceBlockProbability
            }
        }

        return false
    }

    private suspend fun onResponseReceived(entry: NavigateEntry, event: ResponseReceived) {
        val chromeNavigateEntry = ChromeNavigateEntry(entry)

        tracer?.trace("onResponseReceived | driver | {}", event.requestId)

        chromeNavigateEntry.updateStateAfterResponseReceived(event)

        if (logger.isDebugEnabled) {
            reportInterestingResources(entry, event)
        }

        // handle user-defined events
    }

    private suspend fun onFrameNavigated(entry: NavigateEntry, event: FrameNavigated) {
        try {
            rpc.invoke("onFrameNavigated") { onFrameNavigated0(entry, event) }
        } catch (e: ChromeDriverException) {
            rpc.interceptChromeException(e, "terminate")
        }
    }

    private suspend fun onFrameNavigated0(entry: NavigateEntry, event: FrameNavigated) {
        val chromeNavigateEntry = ChromeNavigateEntry(entry)

        chromeNavigateEntry.updateStateAfterFrameNavigated(event)

        // Only recover isolated world on main-frame navigation.
        // Subframes can navigate/detach frequently; clearing/reinjecting on each one is racy and may use stale frame ids.
        val isMainFrame = event.frame.parentId == null
        if (!isMainFrame) {
            return
        }

        // The main frame navigated: the whole frame tree was replaced, so any
        // frame scope selected via frameSwitch is stale. Reset it so element
        // operations fall back to the main document.
        frameManager.reset()

        // Clear isolated world contexts on top-level navigation
        isolatedWorldManager.clearContexts()

        // Recreate isolated world and reinject runtime for the main frame
        try {
            val isolatedWorldJs = settings.dualWorldScriptLoader.getIsolatedWorldJs(false)
            if (isolatedWorldJs.isNotBlank()) {
                check(browserProtocol.isOpen) { "Underlying browser (BrowserProtocol) is closed" }
                val targetFrameId = browserProtocol.getFrameTree().frame.id
                val contextId = isolatedWorldManager.ensureRuntime(targetFrameId, isolatedWorldJs)
                logger.debug(
                    "Ensured Browser4 runtime in isolated world after main-frame navigation | frame={}", targetFrameId
                )
            } else {
                logger.warn("No isolated world JS found to re-inject after frame navigation")
            }
        } catch (e: Exception) {
            if (quickCheckHealthy().isOK) {
                logger.warn("Failed to re-inject Browser4 runtime after frame navigation", e)
            } else {
                logger.debug("Underlying browser (BrowserProtocol) is closed")
            }
        }
    }

    private suspend fun reportInterestingResources(entry: NavigateEntry, event: ResponseReceived) {
        runCatching { traceInterestingResources0(entry, event) }.onFailure { warnInterruptible(this, it) }
    }

    private suspend fun traceInterestingResources0(entry: NavigateEntry, event: ResponseReceived) {
        val mimeType = event.response.mimeType
        val mimeTypes = listOf("application/json")
        if (mimeType !in mimeTypes) {
            return
        }

        val resourceTypes = listOf(
            ResourceType.FETCH,
            ResourceType.XHR,
            ResourceType.SCRIPT,
        )
        if (event.type !in resourceTypes) {
            // intentionally keep non-return for now (was used as filter in the past)
        }

        // page url is normalized
        val pageUrl = entry.pageUrl
        val resourceUrl = event.response.url
        val host = URLUtils.getHostNameOrNull(pageUrl) ?: "unknown"
        val reportDir = messageWriter.baseDir.resolve("trace").resolve(host)

        if (!Files.exists(reportDir)) {
            withContext(Dispatchers.IO) {
                Files.createDirectories(reportDir)
            }
        }

        val count = withContext(Dispatchers.IO) {
            Files.list(reportDir)
        }.count()
        if (count > 2_000) {
            // TOO MANY tracing
            return
        }

        var suffix = "-" + event.type.name.lowercase() + "-urls.txt"
        var filename = AppPaths.md5Hex(pageUrl) + suffix
        var path = reportDir.resolve(filename)

        val message = String.format("%s\t%s", mimeType, event.response.url)
        messageWriter.writeTo(message, path)

        // configurable
        val saveResourceBody =
            mimeType == "application/json" && event.response.encodedDataLength < 1_000_000 && alwaysFalse()
        if (saveResourceBody) {
            val body = rpc.invokeSilently("getResponseBody") {
                browserProtocol.fetchEnable()
                browserProtocol.getResponseBody(event.requestId).body
            }
            if (!body.isNullOrBlank()) {
                suffix = "-" + event.type.name.lowercase() + "-body.txt"
                filename = AppPaths.fromUri(resourceUrl, suffix = suffix)
                path = reportDir.resolve(filename)
                messageWriter.writeTo(body, path)
            }
        }
    }

    private suspend fun handleRedirect() {
        val finalUrl = currentUrl()
        // redirect
        if (finalUrl.isNotBlank() && finalUrl != navigateUrl) {
            // Update navigateUrl so that currentUrl() can fall back to the
            // correct final URL after a redirect chain, even if document.URL
            // returns blank in edge cases (tab state race, interstitial pages).
            // Without this, htmlsnapshot and other capture-based commands fail
            // with "Nil url is not allowed" after complex redirects.
            navigateUrl = finalUrl
        }
    }

    private suspend fun addScriptToEvaluateOnNewDocument() {
        // Use dual-world script loader (always available in BrowserSettings)
        addDualWorldScripts()
    }

    /**
     * Injects scripts using the dual-world architecture.
     * Page World: stealth patches only
     * Isolated World: full Browser4 runtime
     */
    private suspend fun addDualWorldScripts() {
        val loader = settings.dualWorldScriptLoader

        // 1. Inject Page World scripts (stealth patches)
        val pageWorldJs = loader.getPageWorldJs(false)
        if (pageWorldJs.isNotBlank()) {
            registerPageWorldScript(loader, pageWorldJs)
        }

        // 2. Create isolated world and inject runtime
        try {
            // Create isolated world for the main frame
            val contextId = isolatedWorldManager.createIsolatedWorld()

            // Inject Browser4 runtime into isolated world
            val isolatedWorldJs = loader.getIsolatedWorldJs(false)
            if (isolatedWorldJs.isNotBlank()) {
                isolatedWorldManager.injectRuntime(isolatedWorldJs, contextId)
                logger.debug(
                    "Injected Browser4 runtime into Isolated World (context: {}) | {}",
                    contextId,
                    StringUtils.abbreviateMiddle(navigateUrl, "...", 200)
                )
                val evaluate = browserProtocol.evaluate("typeof(__pulsar_utils__)", contextId = contextId)
                if (evaluate.result.value != "function") {
                    logger.warn(
                        "Failed to verify isolated world injection: typeof(__pulsar_utils__) should be 'function' but got: {}",
                        evaluate.result.value
                    )
                }
            }

            if (logger.isTraceEnabled) {
                reportDualWorldJs(pageWorldJs, isolatedWorldJs)
            }
        } catch (e: Throwable) {
            logger.warn("Failed to inject scripts into isolated world, falling back to page world", e)
        }
    }

    /**
     * Registers the page-world (stealth) payload with `Page.addScriptToEvaluateOnNewDocument`.
     *
     * Registration used to happen on **every** navigation while the returned identifier was
     * discarded, and nothing ever called `Page.removeScriptToEvaluateOnNewDocument`. After N
     * navigations in one tab, N permanent copies of the ~140 KB payload were registered and each
     * of them re-ran on every later document — a memory/latency cost and a behavioural hazard,
     * because re-running the `Function.prototype.toString` proxy non-deterministically is what
     * makes the stealth layer look applied-or-not from one load to the next.
     *
     * The identifier is kept so the payload is registered at most once per target. The
     * registration lives in the browser process, tied to the page target rather than to the CDP
     * session, so it deliberately survives [reconnect]; a [PulsarWebDriver] wraps exactly one tab.
     *
     * See issue #11 section 4.
     */
    private suspend fun registerPageWorldScript(loader: DualWorldScriptLoader, pageWorldJs: String) {
        if (!settings.launchConfig.registerScriptOnce) {
            browserProtocol.addScriptToEvaluateOnNewDocument("\n;;\n$pageWorldJs\n;;\n")
            logger.debug("Injected Page World scripts (stealth patches), per-navigation registration enabled")
            return
        }

        pageWorldScriptId?.let {
            logger.debug("Page World scripts are already registered (identifier: {}), skipping", it)
            return
        }

        val identifier = browserProtocol.addScriptToEvaluateOnNewDocument("\n;;\n$pageWorldJs\n;;\n")
        pageWorldScriptId = identifier
        logger.debug("Registered Page World scripts (stealth patches), identifier: {}", identifier)
    }

    private fun reportDualWorldJs(pageWorldJs: String, isolatedWorldJs: String) {
        val dir = AppPaths.REPORT_DIR.resolve("browser/js/injected")
        Files.createDirectories(dir)
        Files.writeString(dir.resolve("page-world-injected.js"), pageWorldJs)
        Files.writeString(dir.resolve("isolated-world-injected.js"), isolatedWorldJs)
        logger.trace("Dual-world injection report: file://{}", dir)
    }

    /**
     * Reads the browser cookie jar in a transport-agnostic way.
     *
     * The raw CDP payload is preferred over the typed [Cookie] model: over a relayed transport
     * (e.g. `attach --extension`) the very same response deserializes to generic maps, and
     * casting those elements to [Cookie] throws `ClassCastException`, which used to make the
     * whole cookie surface — and therefore `saveStorageState()` — unusable. See issue #10.
     *
     * Transports that cannot execute raw CDP commands fall back to the typed read; if that
     * typed read hits the relay shape, the failure is reported with an actionable message
     * instead of an opaque error.
     */
    @Throws(WebDriverException::class)
    private suspend fun getCookies0(): List<Map<String, String>> {
        var rawPayload: Any? = null
        var rawPayloadAvailable = false

        try {
            rawPayload = browserProtocol.executeCdpCommand("Network.getCookies")
            rawPayloadAvailable = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug("Raw Network.getCookies is unavailable on this transport, falling back to the typed read: {}", e.message)
        }

        if (rawPayloadAvailable) {
            return CookiePayloadNormalizer.normalize(rawPayload)
        }

        return try {
            browserProtocol.getCookies().map { serialize(it) }
        } catch (e: ClassCastException) {
            throw WebDriverException(
                "Failed to read cookies: this transport returned untyped cookie entries that cannot be " +
                        "cast to ${Cookie::class.java.name}. Relayed sessions (e.g. attach --extension) " +
                        "answer raw CDP commands only.",
                e,
                driver = this
            )
        }
    }

    private suspend fun captureCurrentOriginLocalStorage(): Map<String, Any>? {
        val result = evaluateValue(
            """
            (() => {
              try {
                const origin = window.location.origin;
                if (!origin || origin === "null") {
                  return { origin: null, localStorage: [] };
                }
                const localStorageEntries = [];
                for (let index = 0; index < window.localStorage.length; index += 1) {
                  const name = window.localStorage.key(index);
                  if (name == null) continue;
                  localStorageEntries.push({
                    name,
                    value: window.localStorage.getItem(name) ?? ""
                  });
                }
                return { origin, localStorage: localStorageEntries };
              } catch (error) {
                return { origin: null, localStorage: [], error: String(error) };
              }
            })()
            """.trimIndent()
        ) as? Map<*, *> ?: return null

        val error = result["error"]?.toString()?.trim().orEmpty()
        require(error.isEmpty()) { "Failed to capture localStorage: $error" }

        val origin = result["origin"]?.toString()?.trim().orEmpty()
        if (origin.isEmpty() || origin == "null") {
            return null
        }

        val localStorageEntries = (result["localStorage"] as? List<*>).orEmpty().map { entry ->
            val item = entry as? Map<*, *> ?: throw IllegalArgumentException("localStorage entry must be an object")
            val name = item["name"]?.toString()?.trim().orEmpty()
            require(name.isNotEmpty()) { "localStorage entry name must not be blank" }
            mapOf(
                "name" to name,
                "value" to (item["value"]?.toString() ?: ""),
            )
        }

        return mapOf(
            "origin" to origin,
            "localStorage" to localStorageEntries,
        )
    }

    private suspend fun restoreLocalStorage(
        localStorage: List<StorageStateEntryPayload>,
        mapper: ObjectMapper,
    ) {
        val normalizedEntries = localStorage.map { entry ->
            val name = entry.name.trim()
            require(name.isNotEmpty()) { "localStorage entry name must not be blank" }
            mapOf(
                "name" to name,
                "value" to entry.value,
            )
        }
        val entriesJson = mapper.writeValueAsString(normalizedEntries)
        val restoredCount = evaluateValue(
            """
            (() => {
              const entries = $entriesJson;
              window.localStorage.clear();
              for (const entry of entries) {
                window.localStorage.setItem(entry.name, entry.value ?? "");
              }
              return entries.length;
            })()
            """.trimIndent()
        )
        val restored = (restoredCount as? Number)?.toInt()
        require(restored == normalizedEntries.size) {
            "Expected to restore ${normalizedEntries.size} localStorage entries but restored ${restored ?: "none"}"
        }
    }

    private fun serialize(cookie: Cookie): Map<String, String> {
        val mapper = nonNullJsonMapper
        return mapper.readValue(mapper.writeValueAsString(cookie))
    }

    private fun toStorageStateCookie(cookie: Map<String, String>): Map<String, Any> {
        val name = cookie["name"]?.trim().orEmpty()
        require(name.isNotEmpty()) { "Cookie name must not be blank" }

        val normalized = linkedMapOf<String, Any>(
            "name" to name,
            "value" to (cookie["value"] ?: ""),
        )

        cookie["domain"]?.trim()?.takeIf { it.isNotEmpty() }?.let { normalized["domain"] = it }
        cookie["path"]?.trim()?.takeIf { it.isNotEmpty() }?.let { normalized["path"] = it }
        cookie["expires"]?.toDoubleOrNull()?.takeIf { it > 0 }?.let { normalized["expires"] = it }
        cookie["httpOnly"]?.toBooleanStrictOrNull()?.let { normalized["httpOnly"] = it }
        cookie["secure"]?.toBooleanStrictOrNull()?.let { normalized["secure"] = it }
        cookie["sameSite"]?.trim()?.takeIf { it.isNotEmpty() }?.let { normalized["sameSite"] = it }
        return normalized
    }

    private fun normalizeCookieForSet(cookie: Map<String, Any?>): Map<String, Any?> {
        val name = cookie["name"]?.toString()?.trim().orEmpty()
        require(name.isNotEmpty()) { "Storage state cookie name must not be blank" }

        val normalized = linkedMapOf<String, Any?>(
            "name" to name,
            "value" to (cookie["value"]?.toString() ?: ""),
        )

        cookie["url"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { normalized["url"] = it }
        cookie["domain"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { normalized["domain"] = it }
        cookie["path"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { normalized["path"] = it }
        cookie["expires"]?.toString()?.toDoubleOrNull()?.takeIf { it > 0 }?.let { normalized["expires"] = it }
        cookie["httpOnly"]?.toString()?.toBooleanStrictOrNull()?.let { normalized["httpOnly"] = it }
        cookie["secure"]?.toString()?.toBooleanStrictOrNull()?.let { normalized["secure"] = it }
        cookie["sameSite"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { normalized["sameSite"] = it }

        require("url" in normalized || "domain" in normalized) {
            "Storage state cookie '$name' must include either url or domain"
        }
        return normalized
    }

    private suspend fun cdpDeleteCookies(
        name: String, url: String? = null, domain: String? = null, path: String? = null
    ) {
        browserProtocol.deleteCookies(name, url, domain, path)
    }

    private suspend fun waitForScrollSettled(selector: String, timeout: Duration = Duration.ofMillis(5_000)) {
        val safeSelector = page.dom.normalizeSelector(selector, true) ?: selector
        val stateKey = "__ps_scroll_${Random.nextLong(Long.MAX_VALUE).toString(16)}"
        val expression = """
(() => {
  const sel = "$safeSelector";
  const key = "$stateKey";
  const el = document.querySelector(sel);
  if (!el) return true;
  const r = el.getBoundingClientRect();
  const s = document.scrollingElement || document.documentElement;
  const map = window[key] || (window[key] = new WeakMap());
  const curr = {t:r.top,l:r.left,st:s.scrollTop,sl:s.scrollLeft};
  const isFirst = !map.has(el);
  const prev = map.get(el) || curr;
  map.set(el, curr);
  return !isFirst &&
         Math.abs(prev.t - r.top) < 1 &&
         Math.abs(prev.l - r.left) < 1 &&
         Math.abs(prev.st - s.scrollTop) < 1 &&
         Math.abs(prev.sl - s.scrollLeft) < 1;
})()
"""

        try {
            waitUntil(200, timeout) {
                val settled = evaluateDetail(expression)
                settled?.value as? Boolean ?: false
            }
        } finally {
            runCatching {
                evaluateDetail(
                    """
(() => {
  const sel = "$safeSelector";
  const key = "$stateKey";
  const el = document.querySelector(sel);
  if (el && window[key]) {
    window[key].delete(el);
  }
  delete window[key];
  return true;
})()
                    """
                )
            }
        }
    }
}
