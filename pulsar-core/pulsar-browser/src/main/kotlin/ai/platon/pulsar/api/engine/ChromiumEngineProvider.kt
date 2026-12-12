package ai.platon.pulsar.api.engine

import ai.platon.pulsar.api.BrowserLauncher
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.model.CdpEndpoint
import ai.platon.pulsar.api.model.CdpTransportMode
import ai.platon.pulsar.chrome.ChromeService
import ai.platon.pulsar.chrome.manage.PulsarBrowserLauncher
import ai.platon.pulsar.chrome.provider.ChromeServiceProviders
import ai.platon.pulsar.common.browser.BrowserType
import ai.platon.pulsar.common.browser.EnginePaths
import ai.platon.pulsar.common.config.ImmutableConfig

/**
 * The built-in Chromium engine provider.
 *
 * It reproduces the historical directory layout exactly (`chrome` / `PULSAR_CHROME`), so
 * registering the SPI is a no-op for existing Chromium installs.
 */
class ChromiumEngineProvider : BrowserEngineProvider {
    companion object {
        /** The one place the Chromium directory layout is declared. */
        private val CHROMIUM_PATHS: EnginePaths = EnginePaths.chromium()

        @JvmField
        val ENGINE_ID: String = CHROMIUM_PATHS.engineId

        @JvmField
        val PROFILE_DIR_NAME: String = CHROMIUM_PATHS.profileDirName

        @JvmField
        val SEQUENTIAL_DIR_NAME: String = CHROMIUM_PATHS.sequentialDirName
    }

    override val engineId: String = ENGINE_ID

    override val browserType: BrowserType = BrowserType.PULSAR_CHROME

    override val profileDirName: String = PROFILE_DIR_NAME

    override val sequentialDirName: String = SEQUENTIAL_DIR_NAME

    override val defaultCdpTransport: CdpTransportMode = CdpTransportMode.HTTP

    override fun createLauncher(conf: ImmutableConfig, settings: BrowserSettings): BrowserLauncher =
        PulsarBrowserLauncher()

    override fun createBrowserService(endpoint: CdpEndpoint, settings: BrowserSettings): ChromeService =
        ChromeServiceProviders.create(endpoint, settings)
}
