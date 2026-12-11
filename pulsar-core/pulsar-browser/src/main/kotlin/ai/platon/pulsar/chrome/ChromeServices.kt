package ai.platon.pulsar.chrome

import ai.platon.pulsar.chrome.protocol.transport.ChromeDevToolsImpl
import ai.platon.pulsar.chrome.util.ChromeIOException
import ai.platon.pulsar.chrome.util.ChromeServiceException
import ai.platon.cdt.kt.protocol.ChromeDevTools
import ai.platon.cdt.kt.protocol.support.types.EventHandler
import ai.platon.cdt.kt.protocol.support.types.EventListener
import ai.platon.pulsar.api.model.BrowserTab
import ai.platon.pulsar.api.model.ChromeVersion
import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.api.model.MethodInvocation
import java.net.URI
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

    val version: ChromeVersion

    val host: String

    val port: Int

    fun canConnect(): Boolean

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
 * Creates a [RemoteDevTools] over caller-provided transports, e.g. a custom CDP engine,
 * an in-process loopback transport, or tests. The WebSocket implementation wires up the
 * same connection object internally.
 */
fun createDevToolsService(
    browserLevelTransport: Transport,
    pageLevelTransport: Transport,
    config: DevToolsConfig = DevToolsConfig()
): RemoteDevTools = ChromeDevToolsImpl(browserLevelTransport, pageLevelTransport, config)

// Compatibility
typealias RemoteChrome = ChromeService
typealias RemoteDevTools = ChromeDevToolsService
