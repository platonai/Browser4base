package ai.platon.pulsar.protocol.browser.impl

import ai.platon.pulsar.api.ChromeOptions
import ai.platon.pulsar.api.LauncherOptions
import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.BrowserLauncher
import ai.platon.pulsar.api.engine.BrowserEngineProvider
import ai.platon.pulsar.api.engine.BrowserEngineRegistry
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.manage.AbstractBrowserFactory
import ai.platon.pulsar.common.browser.BrowserType
import ai.platon.pulsar.common.config.ImmutableConfig

class DefaultBrowserFactory(
    conf: ImmutableConfig = ImmutableConfig(loadDefaults = true),
    settings: BrowserSettings = BrowserSettings(conf)
) : AbstractBrowserFactory(conf, settings) {
    /** The providers and their launchers, both keyed by engine id. */
    private class EngineLaunchers(
        val providers: Map<String, BrowserEngineProvider>,
        val launchers: Map<String, BrowserLauncher>,
    )

    /**
     * Launchers contributed by the registered engine providers (issue #19).
     *
     * Built lazily on first use, so a provider registered after this factory (a Spring bean, a
     * plugin) still contributes, and each provider is asked for a launcher exactly once — a
     * launcher owns browser processes, so building one per launch call would leak them.
     * */
    private val engineLaunchers: EngineLaunchers by lazy {
        val providers = BrowserEngineRegistry.registeredEngines().associateBy { it.engineId }
        val launchers = providers.values
            .mapNotNull { provider -> provider.createLauncher(conf, settings)?.let { provider.engineId to it } }
            .toMap()
        EngineLaunchers(providers, launchers)
    }

    constructor(conf: ImmutableConfig) : this(conf, BrowserSettings(conf))

    @Synchronized
    override fun launch(
        browserId: BrowserId, launcherOptions: LauncherOptions, launchOptions: ChromeOptions
    ): Browser =
        launcherOf(browserId).launch(browserId, launcherOptions, launchOptions)

    @Synchronized
    override fun connect(browserType: BrowserType, port: Int, settings: BrowserSettings): Browser =
        launcherOfEngineOf(browserType).connect(port, settings)

    /**
     * Resolve the launcher for [browserId] through the engine provider that owns its context
     * root, so an engine-named directory launches through its own engine (issue #19).
     * */
    private fun launcherOf(browserId: BrowserId): BrowserLauncher {
        val segment = browserId.contextDir.parent?.fileName?.toString()
        val provider = segment?.let { name ->
            engineLaunchers.providers.values.firstOrNull {
                it.profileDirName.equals(name, ignoreCase = true) ||
                    it.sequentialDirName.equals(name, ignoreCase = true)
            }
        }
        return launcherOf(provider?.engineId ?: engineIdOf(browserId.browserType))
    }

    private fun launcherOfEngineOf(browserType: BrowserType): BrowserLauncher =
        launcherOf(engineIdOf(browserType))

    private fun engineIdOf(browserType: BrowserType): String? =
        engineLaunchers.providers.values.firstOrNull { it.browserType == browserType }?.engineId

    private fun launcherOf(engineId: String?): BrowserLauncher {
        return engineId?.let { engineLaunchers.launchers[it] }
            ?: throw IllegalArgumentException(
                "No browser launcher for engine '$engineId'. Registered engines: " +
                    "${engineLaunchers.launchers.keys.sorted()}"
            )
    }
}
