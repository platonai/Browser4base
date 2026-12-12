package ai.platon.pulsar.api.engine

import ai.platon.pulsar.api.BrowserLauncher
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.model.CdpEndpoint
import ai.platon.pulsar.api.model.CdpTransportMode
import ai.platon.pulsar.chrome.ChromeService
import ai.platon.pulsar.common.browser.BrowserFiles
import ai.platon.pulsar.common.browser.BrowserType
import ai.platon.pulsar.common.browser.EnginePaths
import ai.platon.pulsar.common.config.ImmutableConfig
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * Issue #19: engine identity is resolved through the SPI. An unknown non-blank engine must fail
 * loudly instead of silently running Chrome with the wrong data directory.
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("the browser engine registry resolves ids and registers directory segments")
class BrowserEngineRegistryTest {

    private val fakeProviders = mutableListOf<FakeEngineProvider>()

    @AfterEach
    fun tearDown() {
        BrowserEngineRegistry.reset()
    }

    @Test
    @DisplayName("a blank or chrome engine resolves to the built-in Chromium provider")
    fun blankOrChromeResolvesToChromium() {
        assertTrue(BrowserEngineRegistry.resolve(null) is ChromiumEngineProvider)
        assertTrue(BrowserEngineRegistry.resolve("") is ChromiumEngineProvider)
        assertTrue(BrowserEngineRegistry.resolve("  ") is ChromiumEngineProvider)
        assertTrue(BrowserEngineRegistry.resolve(" Chrome ") is ChromiumEngineProvider)
        assertEquals("chrome", BrowserEngineRegistry.defaultEngine().engineId)
    }

    @Test
    @DisplayName("an unknown engine fails with the registered engines in the message")
    fun anUnknownEngineFailsLoudly() {
        val failure = assertThrows(IllegalArgumentException::class.java) {
            BrowserEngineRegistry.resolve("no-such-engine")
        }

        assertTrue(failure.message?.contains("no-such-engine") == true, "was: ${failure.message}")
        assertTrue(failure.message?.contains("chrome") == true, "the message must list known engines")
    }

    @Test
    @DisplayName("a registered provider is resolvable and teaches cleanup its segments")
    fun aRegisteredProviderIsResolvableAndRegistersSegments() {
        val provider = FakeEngineProvider("moli")
        fakeProviders.add(provider)
        assertFalse(BrowserEngineRegistry.register(provider))
        assertSame(provider, BrowserEngineRegistry.resolve("MOLI"))

        assertTrue("moli" in BrowserFiles.getEngineDirectoryNames())
        assertTrue("MOLI_SEQ" in BrowserFiles.getEngineDirectoryNames())
        assertTrue(BrowserEngineRegistry.registeredEngines().any { it.engineId == "moli" })
    }

    @Test
    @DisplayName("registering the same engine id again reports the replacement")
    fun registeringAgainReportsTheReplacement() {
        val first = FakeEngineProvider("acme")
        val second = FakeEngineProvider("acme")
        fakeProviders.add(first)
        fakeProviders.add(second)

        assertFalse(BrowserEngineRegistry.register(first))
        assertTrue(BrowserEngineRegistry.register(second))
        assertSame(second, BrowserEngineRegistry.get("acme"))
    }

    @Test
    @DisplayName("the engine's default transport is HTTP unless the provider says otherwise")
    fun theDefaultTransportIsHttp() {
        assertEquals(CdpTransportMode.HTTP, ChromiumEngineProvider().defaultCdpTransport)
        assertEquals(CdpTransportMode.HTTP, FakeEngineProvider("acme").defaultCdpTransport)
    }

    private class FakeEngineProvider(
        override val engineId: String,
        override val defaultCdpTransport: CdpTransportMode = CdpTransportMode.HTTP,
    ) : BrowserEngineProvider {
        override val browserType: BrowserType = BrowserType.PULSAR_CHROME
        override val profileDirName: String = engineId
        override val sequentialDirName: String = "${engineId.uppercase()}_SEQ"
        override val enginePaths: EnginePaths
            get() = EnginePaths(engineId, profileDirName, sequentialDirName)

        override fun createLauncher(conf: ImmutableConfig, settings: BrowserSettings): BrowserLauncher? = null

        override fun createBrowserService(endpoint: CdpEndpoint, settings: BrowserSettings): ChromeService? = null
    }
}
