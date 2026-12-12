package ai.platon.pulsar.chrome.provider

import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.model.CdpEndpoint
import ai.platon.pulsar.api.model.CdpTransportMode
import ai.platon.pulsar.chrome.ChromeService
import ai.platon.pulsar.chrome.KtorTransportFactory
import ai.platon.pulsar.chrome.TransportFactory
import ai.platon.pulsar.chrome.compat.patch.CdpPatchRegistry
import ai.platon.pulsar.chrome.protocol.transport.ChromeImpl
import ai.platon.pulsar.chrome.protocol.transport.WebSocketChromeImpl
import ai.platon.pulsar.common.getLogger
import java.util.ServiceLoader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Builds a [ChromeService] for a capability, not an engine name (issue #20).
 *
 * A product plugin can register its own provider for an engine quirk without touching the base
 * factory. The built-in providers cover the three transport modes the base understands.
 */
interface ChromeServiceProvider {
    /** The transport mode this provider implements. */
    val transportMode: CdpTransportMode

    /**
     * Create the service for [endpoint], opening every socket through [transportFactory].
     *
     * The factory carries the engine's CDP compatibility patch (see `CdpPatchRegistry`), which is
     * the only engine-specific input a provider receives — it never sees an engine name. Providers
     * that open no socket can ignore it.
     *
     * This is the single abstract method on purpose: a provider that only implements the
     * convenience overload below would silently drop the factory and lose the patch, so the
     * engine-aware form is the one every provider must implement.
     *
     * @throws IllegalArgumentException when the endpoint lacks the information this mode needs.
     */
    fun create(
        endpoint: CdpEndpoint,
        settings: BrowserSettings,
        transportFactory: TransportFactory,
    ): ChromeService

    /**
     * Create the service for [endpoint] with the plain WebSocket factory.
     *
     * Kept for callers that only know a capability; it delegates to the engine-aware form, so a
     * patch never gets dropped.
     */
    fun create(endpoint: CdpEndpoint, settings: BrowserSettings): ChromeService =
        create(endpoint, settings, KtorTransportFactory)
}

/** `HTTP`: Chromium HTTP discovery plus one WebSocket per page. */
class HttpDiscoveryProvider : ChromeServiceProvider {
    override val transportMode: CdpTransportMode = CdpTransportMode.HTTP

    override fun create(
        endpoint: CdpEndpoint,
        settings: BrowserSettings,
        transportFactory: TransportFactory,
    ): ChromeService = ChromeImpl(endpoint.host, endpoint.port, transportFactory)
}

/** `BROWSER_WS`: browser-socket discovery plus one WebSocket per page. */
class BrowserWebSocketProvider : ChromeServiceProvider {
    override val transportMode: CdpTransportMode = CdpTransportMode.BROWSER_WS

    override fun create(
        endpoint: CdpEndpoint,
        settings: BrowserSettings,
        transportFactory: TransportFactory,
    ): ChromeService {
        val url = browserWebSocketUrl(endpoint)
        return WebSocketChromeImpl(
            endpoint.host, endpoint.port, url, CdpTransportMode.BROWSER_WS, transportFactory
        )
    }

    private fun browserWebSocketUrl(endpoint: CdpEndpoint): String =
        endpoint.browserWebSocketUrl?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException(
                "The BROWSER_WS transport requires a browser web socket URL, got none for " +
                    "${endpoint.host}:${endpoint.port}"
            )
}

/** `BROWSER_WS_FLATTEN`: one browser socket, `Target.attachToTarget` sessions. */
class FlattenedSessionProvider : ChromeServiceProvider {
    override val transportMode: CdpTransportMode = CdpTransportMode.BROWSER_WS_FLATTEN

    override fun create(
        endpoint: CdpEndpoint,
        settings: BrowserSettings,
        transportFactory: TransportFactory,
    ): ChromeService {
        val url = endpoint.browserWebSocketUrl?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException(
                "The BROWSER_WS_FLATTEN transport requires a browser web socket URL, got none for " +
                    "${endpoint.host}:${endpoint.port}"
            )
        return WebSocketChromeImpl(
            endpoint.host, endpoint.port, url, CdpTransportMode.BROWSER_WS_FLATTEN, transportFactory
        )
    }
}

/**
 * Resolves a [CdpTransportMode] to its provider.
 *
 * The built-in providers are always registered, so HTTP/Chromium keeps working even when no
 * resource file is packaged. A plugin can add a provider through
 * `META-INF/services/ai.platon.pulsar.chrome.provider.ChromeServiceProvider` or
 * [register] at runtime.
 */
object ChromeServiceProviders {
    private val logger = getLogger(ChromeServiceProviders::class)

    private val providers = ConcurrentHashMap<CdpTransportMode, ChromeServiceProvider>()
    private val loadedFromServiceLoader = AtomicBoolean()

    init {
        registerBuiltIns()
    }

    /** Register [provider], replacing any existing provider for its mode. */
    @JvmStatic
    fun register(provider: ChromeServiceProvider) {
        providers[provider.transportMode] = provider
    }

    /** The provider for [mode], or `null` when the mode is not supported. */
    @JvmStatic
    fun get(mode: CdpTransportMode): ChromeServiceProvider? {
        ensureServiceLoaderLoaded()
        return providers[mode]
    }

    /**
     * Create a [ChromeService] for [endpoint].
     *
     * @throws IllegalArgumentException when no provider is registered for the endpoint's mode.
     */
    @JvmStatic
    fun create(endpoint: CdpEndpoint, settings: BrowserSettings): ChromeService {
        ensureServiceLoaderLoaded()
        val provider = providers[endpoint.transportMode]
            ?: throw IllegalArgumentException(
                "No ChromeServiceProvider registered for transport '${endpoint.transportMode}'. " +
                    "Registered transports: ${providers.keys.sorted()}."
            )
        logger.debug("Creating a Chrome service | transport={} | {}:{}", endpoint.transportMode, endpoint.host, endpoint.port)
        // The engine is resolved once, here: providers receive the patch-wrapping factory and
        // never look at an engine id themselves.
        return provider.create(endpoint, settings, CdpPatchRegistry.transportFactoryFor(settings.engineId))
    }

    /** Test hook: restore the built-in providers. */
    @JvmStatic
    fun reset() {
        providers.clear()
        registerBuiltIns()
        loadedFromServiceLoader.set(false)
    }

    private fun registerBuiltIns() {
        register(HttpDiscoveryProvider())
        register(BrowserWebSocketProvider())
        register(FlattenedSessionProvider())
    }

    private fun ensureServiceLoaderLoaded() {
        if (!loadedFromServiceLoader.compareAndSet(false, true)) {
            return
        }
        runCatching {
            ServiceLoader.load(ChromeServiceProvider::class.java).forEach { provider ->
                runCatching { register(provider) }
                    .onFailure { logger.warn("Failed to register a CDP service provider", it) }
            }
        }.onFailure {
            // A broken provider resource must not break the built-in transports.
            logger.warn("Failed to load CDP service providers from the classpath", it)
        }
    }
}
