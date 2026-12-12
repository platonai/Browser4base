package ai.platon.pulsar.chrome.manage

import ai.platon.pulsar.api.ChromeOptions
import ai.platon.pulsar.api.LauncherOptions
import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.BrowserLauncher
import ai.platon.pulsar.api.engine.BrowserEngineProvider
import ai.platon.pulsar.api.engine.BrowserEngineRegistry
import ai.platon.pulsar.api.model.BrowserLaunchException
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.manage.AbstractBrowserFactory
import ai.platon.pulsar.common.browser.BrowserType
import ai.platon.pulsar.common.config.CapabilityTypes.BROWSER_ENGINE
import ai.platon.pulsar.common.config.ImmutableConfig

/**
 * The forwarding factory used when the product wants the engine resolved from configuration.
 *
 * It is the Chromium factory for an unset/`chrome` engine and delegates to the registered
 * provider for any other engine, so no engine name is baked into the factory.
 * */
class PulsarBrowserFactory(
    conf: ImmutableConfig = ImmutableConfig(),
    settings: BrowserSettings = BrowserSettings(conf),
) : AbstractBrowserFactory(conf, settings) {
    private val engine: BrowserEngineProvider = BrowserEngineRegistry.resolve(conf[BROWSER_ENGINE])

    private val launcher: BrowserLauncher = engine.createLauncher(conf, settings)
        ?: throw BrowserLaunchException("The browser engine '${engine.engineId}' cannot launch browsers")

    val browserType: BrowserType = engine.browserType

    /**
     * Connect to a browser instance, the browser instance should be open with Chrome devtools open.
     * */
    override fun connect(browserType: BrowserType, port: Int, settings: BrowserSettings): Browser =
        launcher.connect(port, settings)

    /**
     * Launch a browser with the given browser id, the browser id is used to identify the browser instance.
     * */
    @Throws(BrowserLaunchException::class)
    override fun launch(
        browserId: BrowserId, launcherOptions: LauncherOptions, launchOptions: ChromeOptions
    ): Browser {
        require(browserId.browserType == browserType) {
            "Browser type mismatch, expected $browserType, actual ${browserId.browserType}"
        }

        return launcher.launch(browserId, launcherOptions, launchOptions)
    }

    /**
     * Launch the system default browser, the system default browser is your daily used browser.
     * */
    @Throws(BrowserLaunchException::class)
    override fun launchSystemDefaultBrowser(): Browser =
        launcher.launch(BrowserId.createSystemDefault(browserType), LauncherOptions(settings), ChromeOptions())

    /**
     * Launch the default browser, notice, the default browser is not the one you used daily.
     * */
    @Throws(BrowserLaunchException::class)
    override fun launchDefaultBrowser(): Browser =
        launcher.launch(
            BrowserId.createDefault(browserType, engine.enginePaths),
            LauncherOptions(settings),
            ChromeOptions(),
        )

    /**
     * Launch the prototype browser, the prototype browser is a browser instance with default settings.
     * */
    @Throws(BrowserLaunchException::class)
    override fun launchPrototypeBrowser(): Browser =
        launcher.launch(
            BrowserId.createPrototype(browserType, engine.enginePaths),
            LauncherOptions(settings),
            ChromeOptions(),
        )

    /**
     * Launch the next sequential browser, the browser's user data dir rotates between a group of dirs.
     * */
    @Throws(BrowserLaunchException::class)
    override fun launchNextSequentialBrowser(): Browser =
        launcher.launch(
            BrowserId.createNextSequential(browserType, engine.enginePaths),
            LauncherOptions(settings),
            ChromeOptions(),
        )

    /**
     * Launch a random temporary browser, the browser's user data dir is a random temporary dir.
     * */
    @Throws(BrowserLaunchException::class)
    override fun launchRandomTempBrowser(): Browser =
        launcher.launch(
            BrowserId.createRandomTemp(browserType, engine.enginePaths),
            LauncherOptions(settings),
            ChromeOptions(),
        )
}
