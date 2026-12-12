package ai.platon.pulsar.api.engine

import ai.platon.pulsar.common.browser.BrowserFiles
import ai.platon.pulsar.common.getLogger
import java.util.ServiceLoader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Resolves a browser engine id to its [BrowserEngineProvider] (issue #19).
 *
 * Providers are discovered from the classpath through [ServiceLoader], can be registered
 * programmatically (tests, plugins, Spring), and are deduplicated by [BrowserEngineProvider.engineId].
 * The built-in Chromium provider is always present, so the default behavior never depends on a
 * resource file being packaged correctly.
 *
 * Registration also teaches [BrowserFiles] the provider's directory segments, which is what
 * lets cleanup recognize engine-named user data dirs.
 */
object BrowserEngineRegistry {
    @JvmField
    val CHROMIUM_ENGINE_ID: String = ChromiumEngineProvider.ENGINE_ID

    private val logger = getLogger(BrowserEngineRegistry::class)

    private val providers = ConcurrentHashMap<String, BrowserEngineProvider>()
    private val loadedFromServiceLoader = AtomicBoolean()

    init {
        register(ChromiumEngineProvider())
    }

    /**
     * Register [provider].
     *
     * Registering an id twice is allowed — a test double or a product override must be able to
     * replace the built-in provider — but it is never silent: a class change for the same id is
     * logged as a warning and the newest registration wins.
     *
     * @return `true` when the provider replaced an existing entry with the same id;
     * `false` when it was new.
     * @throws IllegalArgumentException when the engine id is blank or not a path segment.
     */
    @JvmStatic
    @Synchronized
    fun register(provider: BrowserEngineProvider): Boolean {
        val id = normalize(provider.engineId)
        require(id.isNotEmpty()) { "The browser engine id must not be blank" }

        val existing = providers[id]
        if (existing != null && existing.javaClass != provider.javaClass) {
            // A duplicate id would make resolution order-dependent. The built-in provider may be
            // replaced by a test double or a product override only when the caller uses a
            // different class deliberately; keep the newest registration but make it visible.
            logger.warn(
                "Browser engine '{}' is registered twice: {} replaces {}",
                id, provider.javaClass.name, existing.javaClass.name
            )
        }

        providers[id] = provider
        registerSegments(provider)
        return existing != null
    }

    /**
     * The provider for [engineId], or `null` when it is unknown.
     * A blank id means the default Chromium engine.
     */
    @JvmStatic
    fun get(engineId: String?): BrowserEngineProvider? {
        ensureServiceLoaderLoaded()
        val id = normalize(engineId).ifEmpty { CHROMIUM_ENGINE_ID }
        return providers[id]
    }

    /**
     * Resolve [engineId] to a provider.
     *
     * A blank id (and `chrome`) resolves to the built-in Chromium provider. An unknown
     * non-blank id fails loudly — silently falling back to Chrome is what made a
     * misconfigured non-Chromium engine run as Chrome with the wrong data directory.
     *
     * @throws IllegalArgumentException when [engineId] is unknown.
     */
    @JvmStatic
    fun resolve(engineId: String?): BrowserEngineProvider {
        ensureServiceLoaderLoaded()
        val id = normalize(engineId).ifEmpty { CHROMIUM_ENGINE_ID }
        return providers[id] ?: throw IllegalArgumentException(
            "Unknown browser engine '$engineId'. Registered engines: ${providers.keys.sorted()}. " +
                "Register a BrowserEngineProvider for this engine or clear the browser.engine setting."
        )
    }

    /** The resolved default engine (Chromium unless it was replaced). */
    @JvmStatic
    fun defaultEngine(): BrowserEngineProvider = resolve(CHROMIUM_ENGINE_ID)

    /** Every registered provider, ordered by engine id. */
    @JvmStatic
    fun registeredEngines(): List<BrowserEngineProvider> {
        ensureServiceLoaderLoaded()
        return providers.entries.sortedBy { it.key }.map { it.value }
    }

    /**
     * Re-run [ServiceLoader] discovery. Programmatic registrations are kept.
     */
    @JvmStatic
    fun reload() {
        loadedFromServiceLoader.set(false)
        ensureServiceLoaderLoaded()
    }

    /** Test hook: drop every registration and re-install the built-in Chromium provider. */
    @JvmStatic
    @Synchronized
    fun reset() {
        providers.clear()
        register(ChromiumEngineProvider())
        loadedFromServiceLoader.set(false)
    }

    private fun ensureServiceLoaderLoaded() {
        if (!loadedFromServiceLoader.compareAndSet(false, true)) {
            return
        }
        runCatching {
            ServiceLoader.load(BrowserEngineProvider::class.java).forEach { provider ->
                runCatching { register(provider) }
                    .onFailure { logger.warn("Failed to register browser engine provider", it) }
            }
        }.onFailure {
            // A broken provider resource must not break Chromium, which is always registered above.
            logger.warn("Failed to load browser engine providers from the classpath", it)
        }
    }

    private fun registerSegments(provider: BrowserEngineProvider) {
        BrowserFiles.registerEngineDirectoryNames(
            listOfNotNull(provider.profileDirName, provider.sequentialDirName)
        )
    }

    private fun normalize(engineId: String?): String = engineId?.trim()?.lowercase().orEmpty()
}
