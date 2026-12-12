package ai.platon.pulsar.chrome.manage

import ai.platon.pulsar.chrome.ChromeLauncher
import ai.platon.pulsar.chrome.PulsarBrowser
import ai.platon.pulsar.chrome.compat.patch.CdpPatchRegistry
import ai.platon.pulsar.chrome.util.ChromeLaunchException
import ai.platon.pulsar.api.ChromeOptions
import ai.platon.pulsar.api.LauncherOptions
import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.BrowserLauncher
import ai.platon.pulsar.api.model.BrowserLaunchException
import ai.platon.pulsar.api.model.BrowserSettings

/**
 * A factory implementation to create browser instances.
 * */
open class PulsarBrowserLauncher : BrowserLauncher {

    override fun connect(port: Int, settings: BrowserSettings): Browser {
        return PulsarBrowser(port, settings = settings)
    }

    @Throws(BrowserLaunchException::class)
    override fun launch(
        browserId: BrowserId, launcherOptions: LauncherOptions, launchOptions: ChromeOptions
    ): Browser {
        require(!browserId.isExternal) {
            "Cannot launch an external browser id '$browserId' — it names a browser attached " +
                "from another process (CDP attach or Chrome extension relay). " +
                "Use connect(port, ...) to attach to the running browser instead of launching a new one."
        }
        return launchPulsarBrowser0(browserId, launcherOptions, launchOptions)
    }

    @Throws(BrowserLaunchException::class)
    private fun launchPulsarBrowser0(
        browserId: BrowserId, launcherOptions: LauncherOptions, launchOptions: ChromeOptions
    ): Browser {
        val browserSettings = launcherOptions.settings
        val browser = launchPulsarBrowser1(browserId, launcherOptions, launchOptions)

        if (!browserSettings.isGUI) {
            // Web drivers are in GUI mode, please close it manually
            // browser.registerShutdownHook()
        }

        return browser
    }

    @Synchronized
    @Throws(BrowserLaunchException::class)
    private fun launchPulsarBrowser1(
        browserId: BrowserId, launcherOptions: LauncherOptions, browserOptions: ChromeOptions
    ): PulsarBrowser {
        try {
            val launcher = createChromeLauncher(browserId, launcherOptions)
            val chrome = launcher.launch(browserOptions)
            return PulsarBrowser(browserId, chrome, launcherOptions.settings, launcher)
        } catch (e: ChromeLaunchException) {
            throw BrowserLaunchException(
                "Failed to launch browser | $browserId | ${e.message}", e
            )
        }
    }

    /**
     * The [ChromeLauncher] used to start the browser named by [browserId].
     *
     * The only engine-specific input is the transport factory: it carries the engine's CDP
     * compatibility patch, so a **launched** engine gets the same repairs as an attached one. No
     * engine name is compared here — the id is only a registry lookup key.
     */
    internal open fun createChromeLauncher(
        browserId: BrowserId, launcherOptions: LauncherOptions
    ): ChromeLauncher = ChromeLauncher(
        userDataDir = browserId.userDataDir,
        options = launcherOptions,
        transportFactory = CdpPatchRegistry.transportFactoryFor(launcherOptions.settings.engineId),
    )
}
