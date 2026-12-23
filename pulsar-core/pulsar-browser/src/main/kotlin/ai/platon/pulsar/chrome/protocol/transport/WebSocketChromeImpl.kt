package ai.platon.pulsar.chrome.protocol.transport

import ai.platon.pulsar.api.model.BrowserTab
import ai.platon.pulsar.api.model.CdpTransportMode
import ai.platon.pulsar.api.model.ChromeVersion
import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.api.model.ProbeResult
import ai.platon.pulsar.chrome.ChromeService
import ai.platon.pulsar.chrome.KtorTransportFactory
import ai.platon.pulsar.chrome.RemoteDevTools
import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.TransportFactory
import ai.platon.pulsar.chrome.util.ChromeIOException
import ai.platon.pulsar.common.getLogger
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.net.URI
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Consumer

/**
 * Minimal request/response CDP client for a **browser-level** WebSocket.
 *
 * [KtorTransport] carries the frames; what discovery needs on top is id
 * correlation, which is all this class adds — no domain proxies, no event
 * listeners. It is deliberately small so it can run before a
 * [ChromeDevToolsImpl] exists (that is, before any page is known).
 */
internal class CdpWsRpc(
    private val url: String,
    private val defaultTimeoutMillis: Long = 10_000,
    transportFactory: TransportFactory = KtorTransportFactory,
) : AutoCloseable {

    private val logger = getLogger(this)
    private val ids = AtomicLong()
    private val pending = ConcurrentHashMap<Long, CompletableFuture<JsonNode>>()
    private val closed = AtomicBoolean()

    private val transport: Transport = transportFactory.create(URI.create(url)).also { transport ->
        transport.addMessageHandler(Consumer { text -> onMessage(text) })
    }

    val isOpen: Boolean get() = !closed.get() && transport.isOpen

    /**
     * Send one CDP command and wait for its reply.
     *
     * @throws ChromeIOException when the socket is closed, the reply does not
     *   arrive in time, or CDP returns an `error` object.
     */
    fun command(
        method: String,
        params: Map<String, Any?> = emptyMap(),
        timeoutMillis: Long = defaultTimeoutMillis,
    ): JsonNode {
        if (!isOpen) {
            throw ChromeIOException("Web socket is not open | $method | $url", null, false)
        }

        val id = ids.incrementAndGet()
        val future = CompletableFuture<JsonNode>()
        pending[id] = future
        val payload = MAPPER.writeValueAsString(mapOf("id" to id, "method" to method, "params" to params))

        try {
            runBlocking(Dispatchers.IO) { transport.send(payload) }
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            throw ChromeIOException("Timed out waiting for $method | $url", e, isOpen)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw ChromeIOException("Interrupted waiting for $method | $url", e, isOpen)
        } catch (e: java.util.concurrent.ExecutionException) {
            val cause = e.cause ?: e
            throw ChromeIOException("$method failed: ${cause.message} | $url", cause, isOpen)
        } finally {
            pending.remove(id)
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            pending.values.forEach { it.completeExceptionally(ChromeIOException("Web socket closed | $url")) }
            pending.clear()
            runCatching { transport.close() }
                .onFailure { logger.debug("Failed to close the browser web socket | {}", url) }
        }
    }

    override fun toString(): String = "CdpWsRpc($url, open=$isOpen)"

    private fun onMessage(text: String) {
        val node = runCatching { MAPPER.readTree(text) }.getOrNull() ?: return
        val id = node.get("id")?.asLong() ?: return
        val future = pending.remove(id) ?: return

        val error = node.get("error")
        if (error != null && !error.isNull) {
            val code = error.get("code")?.asLong() ?: 0
            val message = error.get("message")?.asText() ?: "unknown CDP error"
            future.completeExceptionally(ChromeIOException("CDP error $code: $message | $url"))
        } else {
            future.complete(node.get("result") ?: MAPPER.createObjectNode())
        }
    }

    companion object {
        private val MAPPER = ObjectMapper()
    }
}

/**
 * A minimal request/response CDP client over an already-open [Transport] (a browser channel of
 * a [CdpConnectionMux]).
 *
 * The flatten handshake (`Target.attachToTarget`) has to run before any `ChromeDevToolsImpl`
 * exists, which is exactly what this class provides. It stays internal: the public construction
 * path is `createDevToolsService(transport, sessionId, config)`.
 */
internal class CdpChannelRpc(
    private val channel: Transport,
    private val url: String,
    private val defaultTimeoutMillis: Long = 10_000,
) : AutoCloseable {

    private val logger = getLogger(this)
    private val ids = AtomicLong()
    private val pending = ConcurrentHashMap<Long, CompletableFuture<JsonNode>>()
    private val closed = AtomicBoolean()

    init {
        channel.addMessageHandler(Consumer { text -> onMessage(text) })
    }

    val isOpen: Boolean get() = !closed.get() && channel.isOpen

    fun command(
        method: String,
        params: Map<String, Any?> = emptyMap(),
        timeoutMillis: Long = defaultTimeoutMillis,
    ): JsonNode {
        if (!isOpen) {
            throw ChromeIOException("CDP session channel is not open | $method | $url", null, false)
        }

        val id = ids.incrementAndGet()
        val future = CompletableFuture<JsonNode>()
        pending[id] = future
        val payload = MAPPER.writeValueAsString(mapOf("id" to id, "method" to method, "params" to params))

        try {
            runBlocking(Dispatchers.IO) { channel.send(payload) }
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            throw ChromeIOException("Timed out waiting for $method | $url", e, isOpen)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw ChromeIOException("Interrupted waiting for $method | $url", e, isOpen)
        } catch (e: java.util.concurrent.ExecutionException) {
            val cause = e.cause ?: e
            throw ChromeIOException("$method failed: ${cause.message} | $url", cause, isOpen)
        } finally {
            pending.remove(id)
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            pending.values.forEach { it.completeExceptionally(ChromeIOException("CDP session closed | $url")) }
            pending.clear()
            runCatching { channel.close() }
                .onFailure { logger.debug("Failed to close the CDP session channel | {}", url) }
        }
    }

    private fun onMessage(text: String) {
        val node = runCatching { MAPPER.readTree(text) }.getOrNull() ?: return
        val id = node.get("id")?.asLong() ?: return
        val future = pending.remove(id) ?: return

        val error = node.get("error")
        if (error != null && !error.isNull) {
            val code = error.get("code")?.asLong() ?: 0
            val message = error.get("message")?.asText() ?: "unknown CDP error"
            future.completeExceptionally(ChromeIOException("CDP error $code: $message | $url"))
        } else {
            future.complete(node.get("result") ?: MAPPER.createObjectNode())
        }
    }

    companion object {
        private val MAPPER = ObjectMapper()
    }
}

/**
 * A [ChromeService] for a browser that publishes a **browser-level CDP
 * WebSocket** but no DevTools HTTP discovery endpoints.
 *
 * `ChromeImpl` resolves everything through `/json/version` and `/json/list`,
 * which Chrome's built-in remote debugging
 * (`chrome://inspect/#remote-debugging`, recent Chrome versions) does not serve:
 * it writes `DevToolsActivePort` (port + `/devtools/browser/<uuid>`) and answers
 * every `/json*` request with HTTP 404, so no page target can be discovered over
 * HTTP. The same shape appears in other CDP providers that hand out a
 * `ws://…/devtools/browser/<uuid>` URL directly.
 *
 * This implementation never touches HTTP:
 *
 * - the browser connection is the given WebSocket URL,
 * - tabs come from `Target.getTargets` over that socket,
 * - each page is driven through `ws://<host>:<port>/devtools/page/<targetId>`,
 *   the standard per-page DevTools socket that Chrome serves in both modes,
 * - `version` comes from `Browser.getVersion`.
 *
 * @param host The host of the CDP endpoint, parsed from the WebSocket URL.
 * @param port The port of the CDP endpoint, parsed from the WebSocket URL.
 * @param browserWebSocketUrl The browser-level WebSocket URL.
 * @param cdpTransportMode `BROWSER_WS` (per-page sockets, default) or `BROWSER_WS_FLATTEN`
 *   (single socket).
 * @param transportFactory Opens every socket. The engine-aware seam passes a factory that applies
 *   that engine's CDP compatibility patch; the default creates plain WebSockets, i.e. the
 *   historical Chromium behavior.
 */
internal class WebSocketChromeImpl(
    override val host: String,
    override val port: Int,
    val browserWebSocketUrl: String,
    val cdpTransportMode: CdpTransportMode = CdpTransportMode.BROWSER_WS,
    private val transportFactory: TransportFactory = KtorTransportFactory,
) : ChromeService {

    private val logger = getLogger(this)
    private val closed = AtomicBoolean()
    private val remoteDevTools = ConcurrentHashMap<String, RemoteDevTools>()

    @Volatile
    private var rpc: CdpWsRpc? = null

    @Volatile
    private var flattenMux: CdpConnectionMux? = null

    @Volatile
    private var flattenRpc: CdpChannelRpc? = null

    /** One lock for [flattenMux] and [flattenRpc]: they must always describe the same socket. */
    private val flattenLock = Any()

    /** Flattened session id per page target, so a discarded client can detach its session. */
    private val sessionIdsByTab = ConcurrentHashMap<String, String>()

    private val isFlatten get() = cdpTransportMode == CdpTransportMode.BROWSER_WS_FLATTEN

    override val isActive: Boolean get() = !closed.get()

    /**
     * Transport-level state only: no CDP round trip is performed, so this stays cheap enough
     * for readiness/health polling loops (issue #29).
     *
     * `true` means "no socket of this service is known to be closed" — a browser that is
     * merely slow still reports connected. Use [probe] to establish responsiveness.
     */
    override val isConnected: Boolean
        get() {
            if (!isActive) {
                return false
            }
            return if (isFlatten) {
                flattenMux?.isOpen ?: true
            } else {
                rpc?.isOpen ?: true
            }
        }

    override val version: ChromeVersion get() = browserVersion()

    override fun canConnect(): Boolean = probe(CAN_CONNECT_TIMEOUT).isAlive

    /**
     * Send one `Browser.getVersion` bounded by [timeout] and classify the outcome.
     *
     * A transport that is open but silent is [ProbeResult.UNRESPONSIVE] — not dead: engines
     * can miss one probe while busy (background throttling, GC, a single-threaded non-Chromium
     * engine) and answer the next one. Only a closed/unreachable transport is
     * [ProbeResult.CLOSED].
     * */
    override fun probe(timeout: Duration): ProbeResult {
        if (!isActive) {
            return ProbeResult.CLOSED
        }
        return try {
            probeBrowserCommand("Browser.getVersion", timeoutMillis = timeout.toMillis().coerceAtLeast(1))
            ProbeResult.ALIVE
        } catch (e: ChromeIOException) {
            if (e.isOpen) ProbeResult.UNRESPONSIVE else ProbeResult.CLOSED
        } catch (e: Exception) {
            ProbeResult.UNRESPONSIVE
        }
    }

    /**
     * Probe without triggering the flattened self-healing rebuild.
     *
     * A flattened socket that was already closed means every cached session is gone; a probe
     * must report that state as closed instead of silently opening a new socket, dropping
     * cached devtools clients and then claiming the browser is alive.
     */
    private fun probeBrowserCommand(method: String, timeoutMillis: Long): JsonNode {
        if (!isFlatten) {
            return browserCommand(method, timeoutMillis = timeoutMillis)
        }
        val client = synchronized(flattenLock) {
            val mux = flattenMux
            if (mux != null) {
                if (!mux.isOpen) {
                    throw ChromeIOException(
                        "The flattened CDP connection is closed | $browserWebSocketUrl",
                        isOpen = false,
                    )
                }
                flattenRpc?.takeIf { it.isOpen } ?: CdpChannelRpc(
                    mux.browserChannel(receivesBrowserEvents = false),
                    browserWebSocketUrl,
                ).also { flattenRpc = it }
            } else {
                CdpChannelRpc(
                    flattenMux().browserChannel(receivesBrowserEvents = false),
                    browserWebSocketUrl,
                ).also { flattenRpc = it }
            }
        }
        return client.command(method, emptyMap(), timeoutMillis)
    }

    /**
     * Page targets of the browser, as reported by `Target.getTargets`.
     *
     * Only `page` targets are returned — the DevTools HTTP API filters the same
     * way. Each tab carries a synthesized `webSocketDebuggerUrl` pointing at the
     * browser's page socket, which [createDevTools] uses.
     */
    override fun listTabs(): Array<BrowserTab> {
        return try {
            val result = browserCommand("Target.getTargets")
            val targetInfos = result.get("targetInfos") ?: return emptyArray()
            targetInfos.mapNotNull { browserTabOf(it) }.toTypedArray()
        } catch (e: ChromeIOException) {
            if (isActive) throw e else emptyArray()
        }
    }

    override fun createTab(): BrowserTab = createTab(ABOUT_BLANK_PAGE)

    override fun createTab(url: String): BrowserTab {
        val result = browserCommand("Target.createTarget", mapOf("url" to url))
        val targetId = result.get("targetId")?.asText()
            ?: throw ChromeIOException("Target.createTarget returned no targetId | $url")

        // The new target may not be listed yet; fall back to a tab built from
        // the request so callers always get a usable handle.
        return listTabs().firstOrNull { it.id == targetId } ?: BrowserTab().apply {
            id = targetId
            type = BrowserTab.PAGE_TYPE
            this.url = url
            webSocketDebuggerUrl = pageWebSocketUrl(host, port, targetId)
        }
    }

    override fun activateTab(tab: BrowserTab) {
        browserCommand("Target.activateTarget", mapOf("targetId" to tab.id))
    }

    override fun closeTab(tab: BrowserTab) {
        if (!isActive) {
            return
        }
        // Drop the page session first: a flattened session lives on the shared socket, so it
        // has to be detached explicitly instead of leaking until the target disappears.
        discardDevTools(tab)
        runCatching { browserCommand("Target.closeTarget", mapOf("targetId" to tab.id)) }
            .onFailure { logger.debug("Failed to close tab over the browser web socket | {}", it.message) }
    }

    override fun createDevTools(tab: BrowserTab, config: DevToolsConfig): RemoteDevTools {
        // A cached client of a dead socket has been detached, so it would fail every command
        // forever: replace it instead of returning it.
        val existing = remoteDevTools[tab.id]
        if (existing != null) {
            if (existing.isOpen) {
                return existing
            }
            detachSession(tab.id)
            remoteDevTools.remove(tab.id, existing)
            runCatching { existing.close() }
        }

        // Not a `compute` block on purpose: creating the client may rebuild the shared mux,
        // which closes (and clears) every cached client, and that is a recursive map update.
        val created = createDevTools0(tab, config)
        val raced = remoteDevTools.putIfAbsent(tab.id, created.devTools)
        if (raced == null) {
            created.sessionId?.let { sessionIdsByTab[tab.id] = it }
            return created.devTools
        }
        if (raced.isOpen) {
            created.sessionId?.let { detachSessionId(it) }
            runCatching { created.devTools.close() }
            return raced
        }
        detachSession(tab.id)
        remoteDevTools[tab.id] = created.devTools
        created.sessionId?.let { sessionIdsByTab[tab.id] = it }
        runCatching { raced.close() }
        return created.devTools
    }

    override fun discardDevTools(tab: BrowserTab) {
        detachSession(tab.id)
        remoteDevTools.remove(tab.id)?.runCatching { close() }
    }

    /** Detach the flattened session of [tabId], if this service still owns one. */
    private fun detachSession(tabId: String) {
        val sessionId = sessionIdsByTab.remove(tabId) ?: return
        detachSessionId(sessionId)
    }

    private fun detachSessionId(sessionId: String) {
        runCatching { flattenRpc?.command("Target.detachFromTarget", mapOf("sessionId" to sessionId)) }
            .onFailure {
                logger.debug("Failed to detach the flattened session | {} | {}", sessionId, it.message)
            }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        remoteDevTools.values.forEach { it.runCatching { close() } }
        remoteDevTools.clear()
        synchronized(flattenLock) {
            flattenRpc?.runCatching { close() }
            flattenRpc = null
            flattenMux?.runCatching { close() }
            flattenMux = null
            sessionIdsByTab.clear()
        }
        rpc?.runCatching { close() }
        rpc = null
    }

    override fun toString(): String = "WebSocketChromeImpl($browserWebSocketUrl)"

    /**
     * `Browser.getVersion` reshaped into the `/json/version` payload, so
     * [ChromeVersion.webSocketDebuggerUrl] keeps carrying the browser socket and
     * every consumer of the version keeps working unchanged.
     */
    private fun browserVersion(): ChromeVersion {
        val result = browserCommand("Browser.getVersion")
        val payload = mapOf(
            "Browser" to (result.get("product")?.asText() ?: ""),
            "Protocol-Version" to (result.get("protocolVersion")?.asText() ?: ""),
            "User-Agent" to (result.get("userAgent")?.asText() ?: ""),
            "V8-Version" to (result.get("jsVersion")?.asText() ?: ""),
            "webSocketDebuggerUrl" to browserWebSocketUrl,
        )
        return MAPPER.readerFor(ChromeVersion::class.java)
            .readValue(MAPPER.writeValueAsString(payload))
    }

    private fun browserTabOf(node: JsonNode): BrowserTab? = browserTabOf(node, host, port)

    private fun createDevTools0(tab: BrowserTab, config: DevToolsConfig): AttachedDevTools {
        if (isFlatten) {
            return createFlattenedDevTools(tab, config)
        }

        val browserLevelTransport = transportFactory.create(URI.create(browserWebSocketUrl))
        val pageUrl = tab.webSocketDebuggerUrl?.takeIf { it.isNotBlank() }
            ?: pageWebSocketUrl(host, port, tab.id)
        val pageLevelTransport = transportFactory.create(URI.create(pageUrl))
        return AttachedDevTools(ChromeDevToolsImpl(browserLevelTransport, pageLevelTransport, config))
    }

    /**
     * Flattened single-socket session: attach to the target over the shared browser socket and
     * build the devtools client over a session channel that carries the returned `sessionId`.
     *
     * Targets of such an engine are connection-scoped, so discovery, attach and page commands
     * must all use the same [CdpConnectionMux].
     *
     * The returned session id is recorded by the caller only once the client wins the cache
     * slot, so a losing or replaced client can still detach its own session without corrupting
     * the tab→session mapping of the client that stays cached.
     */
    private fun createFlattenedDevTools(tab: BrowserTab, config: DevToolsConfig): AttachedDevTools {
        val result = browserCommand(
            "Target.attachToTarget",
            mapOf("targetId" to tab.id, "flatten" to true),
        )
        val sessionId = result.get("sessionId")?.asText()?.takeIf { it.isNotBlank() }
            ?: throw ChromeIOException("Target.attachToTarget returned no sessionId | ${tab.id}")

        val mux = flattenMux()
        val browserChannel = mux.browserChannel()
        val sessionChannel = mux.sessionChannel(sessionId)
        logger.debug("Attached to target {} on the flattened connection | session {}", tab.id, sessionId)
        return AttachedDevTools(ChromeDevToolsImpl(browserChannel, sessionChannel, config), sessionId)
    }

    /** A freshly created client plus the flattened session it owns, recorded only when cached. */
    private data class AttachedDevTools(
        val devTools: RemoteDevTools,
        val sessionId: String? = null,
    )

    private fun browserCommand(
        method: String,
        params: Map<String, Any?> = emptyMap(),
        timeoutMillis: Long = DEFAULT_COMMAND_TIMEOUT_MILLIS,
    ): JsonNode {
        if (closed.get()) {
            throw ChromeIOException("Chrome service is closed | $browserWebSocketUrl")
        }
        if (isFlatten) {
            return flattenRpc().command(method, params, timeoutMillis)
        }
        val client = synchronized(this) {
            rpc?.takeIf { it.isOpen }
                ?: CdpWsRpc(browserWebSocketUrl, transportFactory = transportFactory).also { rpc = it }
        }
        return client.command(method, params, timeoutMillis)
    }

    /**
     * The shared single connection.
     *
     * A dead mux is never reused: every session of it is connection-scoped and therefore gone,
     * so [dropFlattenState] closes the old connection, its control client and every devtools
     * client built on it before a new socket is opened. That is the self-healing entry point —
     * whichever call notices the dead socket first pays for the rebuild, and the caller still
     * has to re-list tabs and re-attach.
     */
    private fun flattenMux(): CdpConnectionMux = synchronized(flattenLock) {
        flattenMux?.takeIf { it.isOpen } ?: createFlattenMux()
    }

    private fun createFlattenMux(): CdpConnectionMux {
        dropFlattenState()
        val transport = transportFactory.create(URI.create(browserWebSocketUrl))
        return CdpConnectionMux(transport, ownsTransport = true, name = "ws-flatten").also {
            flattenMux = it
            flattenRpc = null
        }
    }

    /**
     * Close everything that depends on the current flattened connection.
     *
     * Every session of the old socket is gone, so its devtools clients must be closed rather
     * than reused, and the tab→session map is reset with them.
     */
    private fun dropFlattenState() {
        val hadConnection = flattenMux != null
        flattenRpc?.runCatching { close() }
        flattenRpc = null
        flattenMux?.runCatching { close() }
        flattenMux = null
        sessionIdsByTab.clear()
        if (hadConnection) {
            logger.warn("The flattened CDP connection is dead, dropping it | {}", browserWebSocketUrl)
            remoteDevTools.values.forEach { it.runCatching { close() } }
            remoteDevTools.clear()
        }
    }

    private fun flattenRpc(): CdpChannelRpc = synchronized(flattenLock) {
        val existing = flattenRpc
        if (existing != null && existing.isOpen) {
            existing
        } else {
            CdpChannelRpc(
                flattenMux().browserChannel(receivesBrowserEvents = false),
                browserWebSocketUrl,
            ).also { flattenRpc = it }
        }
    }

    companion object {
        private val MAPPER = ObjectMapper()

        /** Default upper bound of one browser-level CDP command. */
        private const val DEFAULT_COMMAND_TIMEOUT_MILLIS = 10_000L

        /** Upper bound of [canConnect]'s probe, the historical browser-probe timeout. */
        internal val CAN_CONNECT_TIMEOUT: Duration = Duration.ofSeconds(2)

        /** Every character an external key — and hence a directory name — may not contain. */
        private val UNSAFE_HOST_CHAR = Regex("[^A-Za-z0-9.-]")

        const val ABOUT_BLANK_PAGE = "about:blank"

        /** Default CDP port when a WebSocket URL carries none. */
        const val DEFAULT_CDP_PORT = 9222

        /** `ws://<host>:<port>/devtools/page/<targetId>` — the per-page socket. */
        fun pageWebSocketUrl(host: String, port: Int, targetId: String): String =
            "ws://$host:$port/devtools/page/$targetId"

        /** Host of a browser-level CDP WebSocket URL, defaulting to IPv4 loopback. */
        fun hostOf(browserWebSocketUrl: String): String =
            runCatching { URI.create(browserWebSocketUrl.trim()).host }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: "127.0.0.1"

        /** Port of a browser-level CDP WebSocket URL, defaulting to [DEFAULT_CDP_PORT]. */
        fun portOf(browserWebSocketUrl: String): Int =
            runCatching { URI.create(browserWebSocketUrl.trim()).port }
                .getOrNull()
                ?.takeIf { it > 0 }
                ?: DEFAULT_CDP_PORT

        /** `host:port` of a browser-level CDP WebSocket URL. */
        fun hostPortOf(browserWebSocketUrl: String): String =
            "${hostOf(browserWebSocketUrl)}:${portOf(browserWebSocketUrl)}"

        /**
         * Path-safe external identity key for a browser socket, e.g.
         * `attach.ws.127.0.0.1.9222`.
         *
         * The key becomes a directory name under the external context dir
         * (`cx.ext.<key>`), so it must satisfy the external-key grammar of
         * `ProfilePaths`: ASCII letters, digits, `_`, `-` and `.` only. Hence dots
         * instead of the `host:port` form [hostPortOf] returns, and hence
         * [fileSafeHost] flattens an IPv6 literal (`[::1]` -> `--1`).
         */
        fun externalKeyOf(browserWebSocketUrl: String): String =
            "attach.ws.${fileSafeHost(hostOf(browserWebSocketUrl))}.${portOf(browserWebSocketUrl)}"

        /**
         * Flatten a URL host into an external-key-safe token by replacing every
         * character the key grammar rejects with `-`, so `[::1]` becomes `--1`.
         * Only the key is flattened: the host kept for the page socket URLs
         * (`ws://[::1]:9222/...`) must stay a legal URL host, which is what
         * [hostOf] returns.
         */
        private fun fileSafeHost(host: String): String =
            UNSAFE_HOST_CHAR.replace(host.removeSurrounding("[", "]"), "-")

        /**
         * Map one `Target.getTargets` entry to a [BrowserTab].
         *
         * Returns `null` for every non-page target (service workers, iframes,
         * browser UI) — the same filter the DevTools HTTP `/json/list` applies.
         * The `webSocketDebuggerUrl` is synthesized because `Target.getTargets`
         * does not report one.
         */
        fun browserTabOf(node: JsonNode, host: String, port: Int): BrowserTab? {
            val type = node.get("type")?.asText() ?: return null
            if (type != BrowserTab.PAGE_TYPE) {
                return null
            }
            val targetId = node.get("targetId")?.asText() ?: return null
            return BrowserTab().apply {
                id = targetId
                this.type = type
                title = node.get("title")?.asText()
                url = node.get("url")?.asText()
                webSocketDebuggerUrl = pageWebSocketUrl(host, port, targetId)
            }
        }
    }
}
