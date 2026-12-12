package ai.platon.pulsar.chrome.manage

import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.BrowserLauncher
import ai.platon.pulsar.api.LauncherOptions
import ai.platon.pulsar.api.engine.BrowserEngineProvider
import ai.platon.pulsar.api.engine.BrowserEngineRegistry
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.model.CdpEndpoint
import ai.platon.pulsar.chrome.ChromeService
import ai.platon.pulsar.chrome.KtorTransportFactory
import ai.platon.pulsar.chrome.compat.patch.CdpCommandPatch
import ai.platon.pulsar.chrome.compat.patch.CdpPatch
import ai.platon.pulsar.chrome.compat.patch.CdpPatchProvider
import ai.platon.pulsar.chrome.compat.patch.CdpPatchRegistry
import ai.platon.pulsar.chrome.compat.patch.CdpPatchTransportFactory
import ai.platon.pulsar.chrome.protocol.transport.ChromeImpl
import ai.platon.pulsar.common.browser.BrowserType
import ai.platon.pulsar.common.config.CapabilityTypes.BROWSER_ENGINE
import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.common.config.MutableConfig
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * The launch path is a CDP path too: a browser started by this JVM must carry the same engine patch
 * as one attached over a socket, otherwise `browser.engine=<non-chromium>` would be repaired on
 * attach and broken on launch.
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("A launched engine carries its CDP patch like an attached one")
class PulsarBrowserLauncherPatchTest {

    @TempDir
    lateinit var tempDir: Path

    @BeforeEach
    @AfterEach
    fun reset() {
        CdpPatchRegistry.reset()
        BrowserEngineRegistry.reset()
    }

    @Test
    @DisplayName("the launch path builds its Chrome service with the engine's patched factory")
    fun launchPathCarriesTheEnginePatch() {
        BrowserEngineRegistry.register(AcmeEngine())
        CdpPatchRegistry.register(AcmePatchProvider())

        val launcher = PulsarBrowserLauncher().createChromeLauncher(browserId(), launcherOptions(ACME_ENGINE))

        assertTrue(
            launcher.transportFactory is CdpPatchTransportFactory,
            "the launcher must open sockets through the engine's patch, got ${launcher.transportFactory}"
        )

        val chrome = launcher.chromeService(9222)
        assertTrue(chrome is ChromeImpl, "the launch path must keep building ChromeImpl, got ${chrome.javaClass.name}")
        assertTrue((chrome as ChromeImpl).transportFactory is CdpPatchTransportFactory)
    }

    @Test
    @DisplayName("Chromium's launch path keeps the plain factory")
    fun chromiumLaunchKeepsThePlainFactory() {
        val launcher = PulsarBrowserLauncher()
            .createChromeLauncher(browserId(), LauncherOptions(BrowserSettings(MutableConfig())))

        assertSame(KtorTransportFactory, launcher.transportFactory)
        assertSame(KtorTransportFactory, (launcher.chromeService(9222) as ChromeImpl).transportFactory)
    }

    private fun browserId() = BrowserId(tempDir.resolve("cx.1"), BrowserType.PULSAR_CHROME)

    private fun launcherOptions(engineId: String) =
        LauncherOptions(BrowserSettings(MutableConfig().apply { set(BROWSER_ENGINE, engineId) }))

    private class AcmePatchProvider : CdpPatchProvider {
        override val engineId: String = ACME_ENGINE

        override fun createPatch(): CdpPatch = object : CdpPatch {
            override val commandPatch: CdpCommandPatch =
                CdpCommandPatch { it.replace("\"params\":{}", "\"params\":{\"patched\":true}") }
        }
    }

    /** A minimal non-Chromium engine descriptor; the test needs only its id. */
    private class AcmeEngine : BrowserEngineProvider {
        override val engineId: String = ACME_ENGINE
        override val browserType: BrowserType = BrowserType.PULSAR_CHROME
        override val profileDirName: String = ACME_ENGINE
        override val sequentialDirName: String = "${ACME_ENGINE.uppercase()}_SEQ"

        override fun createLauncher(conf: ImmutableConfig, settings: BrowserSettings): BrowserLauncher? = null

        override fun createBrowserService(endpoint: CdpEndpoint, settings: BrowserSettings): ChromeService? = null
    }

    companion object {
        private const val ACME_ENGINE = "acme"
    }
}
