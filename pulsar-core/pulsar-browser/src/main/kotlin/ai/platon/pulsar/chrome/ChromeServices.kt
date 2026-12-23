package ai.platon.pulsar.chrome

import ai.platon.pulsar.chrome.compat.patch.CdpPatchRegistry
import ai.platon.pulsar.chrome.protocol.transport.ChromeDevToolsImpl
import ai.platon.pulsar.chrome.protocol.transport.CdpConnectionMux
import ai.platon.pulsar.chrome.protocol.transport.KtorTransport
import ai.platon.pulsar.chrome.util.ChromeIOException
import ai.platon.pulsar.chrome.util.ChromeServiceException
import ai.platon.cdt.kt.protocol.ChromeDevTools
import ai.platon.cdt.kt.protocol.support.types.EventHandler
import ai.platon.cdt.kt.protocol.support.types.EventListener
import ai.platon.pulsar.api.model.BrowserTab
import ai.platon.pulsar.api.model.ChromeVersion
import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.api.model.MethodInvocation
import ai.platon.pulsar.api.model.ProbeResult
import java.net.URI
import java.time.Duration
import java.util.function.Consumer
import kotlin.reflect.KClass

interface Transport : AutoCloseable {
    val isOpen: Boolean

    @Throws(ChromeIOException::class)
    fun connect(uri: URI)

    @Throws(ChromeIOException::class)
    suspend fun send(message: String)

    fun addMessageHandler(consumer: Consumer<String>)

    /**
     * Re-establishes the connection after it was lost (e.g. machine sleep
     * killed the CDP link). Transports that cannot reconnect return false.
     */
    suspend fun reconnect(): Boolean = false
}

interface ChromeService : AutoCloseable {

    val isActive: Boolean

    /**
     * Cheap, I/O-free liveness of this service and its local transport.
     *
     * Unlike [canConnect] and [probe], reading this property never performs a network round
     * trip. A `true` value therefore means "not known to be disconnected", not "the browser
     * is answering"; use [probe] when responsiveness must be established.
     * */
    val isConnected: Boolean get() = isActive

    val version: ChromeVersion

    val host: String

    val port: Int

    /**
     * Check whether the endpoint answers, performing real network I/O.
     *
     * A timeout and a closed socket both yield `false`, so prefer [probe] when the caller
     * has to tell a busy browser from a gone one.
     * */
    fun canConnect(): Boolean

    /**
     * Probe the endpoint with a caller-bounded liveness check.
     *
     * Defaults to [canConnect], which cannot distinguish a timeout from a closed socket.
     * Implementations that own a long-lived transport should override it so a browser that
     * merely missed one probe is reported as [ProbeResult.UNRESPONSIVE] instead of dead.
     *
     * @param timeout The upper bound of the probe; the call returns as soon as the endpoint answers.
     * */
    fun probe(timeout: Duration): ProbeResult = if (canConnect()) ProbeResult.ALIVE else ProbeResult.CLOSED

    @Throws(ChromeServiceException::class)
    fun listTabs(): Array<BrowserTab>

    @Throws(ChromeServiceException::class)
    fun createTab(): BrowserTab

    @Throws(ChromeServiceException::class)
    fun createTab(url: String): BrowserTab

    @Throws(ChromeServiceException::class)
    fun activateTab(tab: BrowserTab)

    @Throws(ChromeServiceException::class)
    fun closeTab(tab: BrowserTab)

    @Throws(ChromeServiceException::class)
    fun createDevTools(tab: BrowserTab, config: DevToolsConfig = DevToolsConfig()): ChromeDevToolsService

    /**
     * Drops any devtools client cached for [tab] so the next [createDevTools] builds a
     * fresh connection instead of handing the closed one back.
     *
     * Called when a recovered target's per-target WebSocket turns out to be dead: the
     * client was already closed, but implementations cache it by tab id (and recovery
     * retries the tab after a backoff).
     */
    fun discardDevTools(tab: BrowserTab) {}

    // Compatibility
    @Throws(ChromeServiceException::class)
    fun createDevToolsService(tab: BrowserTab): ChromeDevToolsService = createDevTools(tab, DevToolsConfig())

    // Compatibility
    @Throws(ChromeServiceException::class)
    fun createDevToolsService(tab: BrowserTab, config: DevToolsConfig = DevToolsConfig()): ChromeDevToolsService =
        createDevTools(tab, config)
}

interface ChromeDevToolsService : ChromeDevTools, AutoCloseable {

    val isOpen: Boolean

    suspend fun <T> invoke(
        clazz: Class<T>,
        returnProperty: String?,
        returnTypeClasses: Array<Class<out Any>>?,
        method: MethodInvocation
    ): T?

    suspend operator fun <T : Any> invoke(
        method: String,
        params: Map<String, Any?>?,
        returnClass: KClass<T>,
        returnProperty: String? = null
    ): T?

    suspend fun <T : Any> execute(
        method: String,
        params: Map<String, Any?>?,
        returnClass: KClass<T>,
        returnProperty: String? = null
    ): T? = invoke(method, params, returnClass, returnProperty)

    fun awaitTermination()

    fun addEventListener(
        domainName: String,
        eventName: String,
        eventHandler: EventHandler<Any>,
        eventType: Class<*>
    ): EventListener

    fun removeEventListener(eventListener: EventListener)

    /**
     * Re-establishes the CDP connections (browser + page) after they were
     * lost, keeping the same Chrome instance and tab. Implementations that
     * cannot reconnect return false.
     */
    suspend fun reconnect(): Boolean = false

    // Compatibility
    fun waitUntilClosed() = awaitTermination()
}

suspend inline operator fun <reified T : Any> RemoteDevTools.invoke(
    method: String, params: Map<String, Any?>?, returnProperty: String? = null
): T? = invoke(method, params, T::class, returnProperty)

/**
 * Creates a [Transport] for a CDP WebSocket URI.
 *
 * This is the stable, public seam for engine plugins (issue #20): the concrete WebSocket
 * implementation stays internal, so the base can swap it without breaking consumers compiled
 * against an older BOM.
 */
interface TransportFactory {
    @Throws(ChromeIOException::class)
    fun create(uri: URI): Transport
}

/** The default [TransportFactory], backed by the Ktor WebSocket client. */
object KtorTransportFactory : TransportFactory {
    override fun create(uri: URI): Transport = KtorTransport.create(uri)
}

/**
 * Create a CDP [Transport] through [factory].
 *
 * @param uri The CDP WebSocket URI.
 * @param factory The transport factory, [KtorTransportFactory] by default.
 */
@Throws(ChromeIOException::class)
fun createTransport(uri: URI, factory: TransportFactory = KtorTransportFactory): Transport = factory.create(uri)

/**
 * Create a CDP [Transport] for [engineId], carrying that engine's compatibility patch.
 *
 * When the engine registered no patch — every Chromium build — the plain transport is returned
 * unchanged, so this overload is a drop-in replacement for [createTransport] with `factory`. Use
 * it when building a CDP session over caller-supplied sockets, e.g. through
 * [createDevToolsService] or [createCdpSessionFactory].
 *
 * @param uri The CDP WebSocket URI.
 * @param engineId The engine that owns the socket, or `null` when unknown.
 * @param factory The transport factory — it must create **raw** transports, i.e. not one that
 *   already carries a patch. Decorating an already decorated transport is a no-op, so passing a
 *   patch-wrapping factory by mistake wastes a layer rather than applying the patch twice.
 */
@Throws(ChromeIOException::class)
fun createTransport(
    uri: URI,
    engineId: String?,
    factory: TransportFactory = KtorTransportFactory,
): Transport = CdpPatchRegistry.decorate(factory.create(uri), engineId)

/**
 * Creates a [RemoteDevTools] over caller-provided transports, e.g. a custom CDP engine,
 * an in-process loopback transport, or tests. The WebSocket implementation wires up the
 * same connection object internally.
 */
fun createDevToolsService(
    browserLevelTransport: Transport,
    pageLevelTransport: Transport,
    config: DevToolsConfig = DevToolsConfig()
): RemoteDevTools = ChromeDevToolsImpl(browserLevelTransport, pageLevelTransport, config)

/**
 * Creates a [RemoteDevTools] for a flattened single-socket CDP session (issue #20).
 *
 * [transport] is one browser-level WebSocket; the returned client sends `Target.*` over the
 * browser channel and every page command over a session channel that injects
 * [targetSessionId]. The multiplexer is owned by the returned client and stops listening when
 * it is closed — the caller keeps ownership of [transport].
 *
 * The session id is fixed, so this overload hosts **exactly one tab**. Use
 * [createCdpSessionFactory] when several tabs must share the socket: it attaches each target
 * with `Target.attachToTarget` and returns one client per tab.
 *
 * **Transport ownership:** the internal multiplexer takes the transport's single message-handler
 * slot for the lifetime of the client. Do not add a message handler to [transport] yourself and
 * do not build a second client over it — every frame would be consumed twice.
 *
 * This overload exists so a plugin can drive an engine that serves only a root socket without
 * `internal` access or reflection.
 *
 * @param transport The caller-owned browser-level CDP transport.
 * @param targetSessionId The session id returned by `Target.attachToTarget(flatten = true)`.
 * @param config The devtools read timeout and related settings.
 */
fun createDevToolsService(
    transport: Transport,
    targetSessionId: String,
    config: DevToolsConfig = DevToolsConfig()
): ChromeDevToolsService {
    val mux = CdpConnectionMux(transport, ownsTransport = false, name = "session-$targetSessionId")
    return ChromeDevToolsImpl(
        browserLevelTransport = mux.browserChannel(),
        pageLevelTransport = mux.sessionChannel(targetSessionId),
        config = config,
        onClose = { mux.close() },
    )
}

// Compatibility
typealias RemoteChrome = ChromeService
typealias RemoteDevTools = ChromeDevToolsService
