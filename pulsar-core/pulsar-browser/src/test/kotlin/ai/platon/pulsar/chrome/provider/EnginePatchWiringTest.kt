package ai.platon.pulsar.chrome.provider

import ai.platon.pulsar.api.BrowserLauncher
import ai.platon.pulsar.api.engine.BrowserEngineProvider
import ai.platon.pulsar.api.engine.BrowserEngineRegistry
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.model.CdpEndpoint
import ai.platon.pulsar.api.model.CdpTransportMode
import ai.platon.pulsar.chrome.ChromeService
import ai.platon.pulsar.chrome.KtorTransportFactory
import ai.platon.pulsar.chrome.TransportFactory
import ai.platon.pulsar.chrome.compat.patch.CdpCommandPatch
import ai.platon.pulsar.chrome.compat.patch.CdpPatch
import ai.platon.pulsar.chrome.compat.patch.CdpPatchProvider
import ai.platon.pulsar.chrome.compat.patch.CdpPatchRegistry
import ai.platon.pulsar.chrome.compat.patch.CdpPatchTransportFactory
import ai.platon.pulsar.common.browser.BrowserType
import ai.platon.pulsar.common.config.CapabilityTypes.BROWSER_ENGINE
import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.common.config.MutableConfig
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * The single application point of an engine's CDP patch: the service factory resolves the engine
 * once and hands its wrapping transport factory to the provider, so the classes that open sockets
 * never look at an engine id.
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("A Chrome service is built with its engine's patched transport factory")
class EnginePatchWiringTest {

    @BeforeEach
    fun setUp() {
        reset()
        // Load the packaged providers first: a capturing provider registered afterwards must not be
        // replaced by ServiceLoader discovery.
        ChromeServiceProviders.get(CdpTransportMode.HTTP)
    }

    @AfterEach
    fun tearDown() {
        reset()
    }

    @Test
    @DisplayName("an engine with a registered patch receives a wrapping factory")
    fun patchedEngineReceivesAWrappingFactory() {
        BrowserEngineRegistry.register(AcmeEngine())
        CdpPatchRegistry.register(object : CdpPatchProvider {
            override val engineId: String = ACME_ENGINE
            override fun createPatch(): CdpPatch = object : CdpPatch {
                override val commandPatch: CdpCommandPatch = CdpCommandPatch { it }
            }
        })
        val capturing = CapturingProvider()
        ChromeServiceProviders.register(capturing)

        ChromeServiceProviders.create(endpoint(), settingsFor(ACME_ENGINE))

        val factory = requireNotNull(capturing.transportFactory) { "the provider must receive a factory" }
        assertFalse(factory === KtorTransportFactory, "a patched engine must not get the plain factory")
        assertTrue(
            factory is CdpPatchTransportFactory,
            "the factory must wrap the transports it creates, got ${factory.javaClass.name}"
        )
    }

    @Test
    @DisplayName("Chromium receives the plain factory, so its behavior is unchanged")
    fun chromiumReceivesThePlainFactory() {
        val capturing = CapturingProvider()
        ChromeServiceProviders.register(capturing)

        ChromeServiceProviders.create(endpoint(), BrowserSettings(MutableConfig()))

        assertSame(KtorTransportFactory, capturing.transportFactory)
    }

    private fun reset() {
        ChromeServiceProviders.reset()
        CdpPatchRegistry.reset()
        BrowserEngineRegistry.reset()
    }

    @Test
    @DisplayName("the two-argument convenience overload never drops the transport factory")
    fun convenienceOverloadKeepsTheFactory() {
        val capturing = CapturingProvider()

        capturing.create(endpoint(), BrowserSettings(MutableConfig()))

        assertSame(KtorTransportFactory, capturing.transportFactory)
    }

    private fun endpoint() = CdpEndpoint.of("127.0.0.1", 9222)

    private fun settingsFor(engineId: String): BrowserSettings =
        BrowserSettings(MutableConfig().apply { set(BROWSER_ENGINE, engineId) })

    /** Captures the transport factory the registry hands to a provider. */
    private class CapturingProvider : ChromeServiceProvider {
        override val transportMode: CdpTransportMode = CdpTransportMode.HTTP

        var transportFactory: TransportFactory? = null

        override fun create(
            endpoint: CdpEndpoint,
            settings: BrowserSettings,
            transportFactory: TransportFactory,
        ): ChromeService {
            this.transportFactory = transportFactory
            return HttpDiscoveryProvider().create(endpoint, settings)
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
