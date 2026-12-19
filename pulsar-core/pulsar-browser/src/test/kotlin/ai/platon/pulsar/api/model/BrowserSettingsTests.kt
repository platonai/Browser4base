package ai.platon.pulsar.api.model

import ai.platon.pulsar.api.BrowserLauncher
import ai.platon.pulsar.api.ChromeDefaults
import ai.platon.pulsar.api.DelayPreset
import ai.platon.pulsar.api.InteractSettings
import ai.platon.pulsar.api.engine.BrowserEngineProvider
import ai.platon.pulsar.api.engine.BrowserEngineRegistry
import ai.platon.pulsar.chrome.ChromeService
import ai.platon.pulsar.common.browser.BrowserProfileMode
import ai.platon.pulsar.common.browser.BrowserType
import ai.platon.pulsar.common.browser.InteractLevel
import ai.platon.pulsar.common.config.CapabilityTypes
import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.common.config.MutableConfig
import ai.platon.pulsar.common.config.VolatileConfig
import ai.platon.pulsar.common.serialize.json.pulsarObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.junit.jupiter.api.DisplayName
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BrowserSettingsTests {

    @Test
    fun testInteractSettings() {
        val settings = InteractSettings()
        settings.overrideSystemProperties()

        val json = System.getProperty(CapabilityTypes.BROWSER_INTERACT_SETTINGS)
        assertNotNull(json)

        val settings2: InteractSettings = pulsarObjectMapper().readValue(json)
        assertEquals(settings.toString(), settings2.toString())
    }

    @Test
    fun testDelayPolicy() {
        val settings = InteractSettings()
        val delayPolicy = settings.generateRestrictedDelayPolicy()

        assertNotNull(delayPolicy[""])
        assertNotNull(delayPolicy["default"])
        delayPolicy.values.forEach { assertTrue(it.first >= 50, "range: $it") }
        delayPolicy.values.forEach { assertTrue(it.last <= 2000, "range: $it") }
    }

    @Test
    fun testDelayPreset() {
        val settings = InteractSettings()
        val defaultPolicy = settings.generateRestrictedDelayPolicy().toMap()
        val fastestPolicy = settings.applyDelayPreset(DelayPreset.FASTEST).generateRestrictedDelayPolicy()

        assertEquals(10..10, fastestPolicy["gap"])
        assertEquals(10..10, fastestPolicy["type"])
        assertEquals(fastestPolicy["default"], fastestPolicy[""])

        val fastPolicy = settings.applyDelayPreset(DelayPreset.FAST).generateRestrictedDelayPolicy()
        assertTrue((fastPolicy["type"]?.last ?: Int.MAX_VALUE) < (defaultPolicy["type"]?.last ?: Int.MIN_VALUE))
        assertEquals(fastPolicy["default"], fastPolicy[""])

        val stealthPolicy = settings.applyDelayPreset(DelayPreset.STEALTH).generateRestrictedDelayPolicy()
        assertTrue((stealthPolicy["gap"]?.first ?: Int.MIN_VALUE) > (defaultPolicy["gap"]?.first ?: Int.MAX_VALUE))
        assertEquals(stealthPolicy["default"], stealthPolicy[""])

        settings.applyDelayPreset(DelayPreset.DEFAULT)
        assertEquals(defaultPolicy["type"], settings.delayPolicy["type"])
        assertEquals(settings.delayPolicy["default"], settings.delayPolicy[""])
    }

    @Test
    fun testFastestDelayPolicy() {
        val policy = InteractSettings.FASTEST_DELAY_POLICY

        assertEquals(10..10, policy["gap"])
        assertEquals(10..10, policy["type"])
        assertEquals(policy["default"], policy[""])
        policy.values.forEach { assertEquals(10..10, it) }
    }

    @Test
    fun testCreateLevelDelayPresetMapping() {
        val fastest = InteractSettings.create(InteractLevel.FASTEST).delayPolicy
        val fast = InteractSettings.create(InteractLevel.FASTER).delayPolicy
        val normal = InteractSettings.create(InteractLevel.DEFAULT).delayPolicy
        val stealth = InteractSettings.create(InteractLevel.BEST_DATA).delayPolicy

        assertEquals(10..10, fastest["gap"])
        assertEquals(10..10, fastest["type"])
        assertEquals(fastest["default"], fastest[""])
        assertTrue((fast["type"]?.last ?: Int.MAX_VALUE) < (normal["type"]?.last ?: Int.MIN_VALUE))
        assertTrue((normal["type"]?.last ?: Int.MAX_VALUE) < (stealth["type"]?.last ?: Int.MIN_VALUE))
        assertEquals(fast["default"], fast[""])
        assertEquals(normal["default"], normal[""])
        assertEquals(stealth["default"], stealth[""])
    }

    @Test
    fun testTimeoutPolicy() {
        val settings = InteractSettings()
        val timeoutPolicy = settings.generateRestrictedTimeoutPolicy()

        assertNotNull(timeoutPolicy[""])
        assertNotNull(timeoutPolicy["default"])
        timeoutPolicy.values.forEach { assertTrue(it >= settings.minTimeout, "timeout: $it") }
        timeoutPolicy.values.forEach { assertTrue(it <= settings.maxTimeout, "timeout: $it") }
    }

    @Test
    fun testInteractSettingsJson() {
        val settings = InteractSettings()
        val json = settings.toJson()
        assertNotNull(json)

        val settings2: InteractSettings = pulsarObjectMapper().readValue(json)
        assertNotNull(settings2)
        assertEquals(settings.toString(), settings2.toString())
    }

    @Test
    fun testOverrideConfiguration() {
        val settings = InteractSettings()
        val conf = MutableConfig()
        settings.overrideConfiguration(conf)

        val json = conf.get(CapabilityTypes.BROWSER_INTERACT_SETTINGS)
        assertNotNull(json)

        val settings2: InteractSettings = pulsarObjectMapper().readValue(json)
        assertEquals(settings.toString(), settings2.toString())
    }

    @Test
    fun testChromeArgumentsReadFromConfig() {
        val conf = MutableConfig()
        conf[CapabilityTypes.BROWSER_LAUNCH_CHROME_ARGS] =
            "--disable-features=Translate --proxy-server=\"http=foopy:80;ftp=foopy2\""

        val settings = BrowserSettings(conf)
        assertEquals(
            listOf("--disable-features=Translate", "--proxy-server=http=foopy:80;ftp=foopy2"),
            settings.chromeArguments
        )
    }

    @Test
    fun testChromeArgumentsEmptyWhenNotConfigured() {
        val settings = BrowserSettings(MutableConfig())
        assertTrue(settings.chromeArguments.isEmpty())
    }

    @Test
    fun testCreateChromeOptionsUsesLaunchConfigFromConfigFile() {
        val conf = MutableConfig()
        conf[CapabilityTypes.BROWSER_LAUNCH_WINDOW_POSITION] = "100,200"
        conf[CapabilityTypes.BROWSER_LAUNCH_PAGE_LOAD_STRATEGY] = "eager"
        conf[CapabilityTypes.BROWSER_LAUNCH_THROW_EXCEPTION_ON_SCRIPT_ERROR] = "false"
        // Keep this test hermetic: do not go looking for an installed Chrome to derive a UA from.
        conf[CapabilityTypes.BROWSER_LAUNCH_USER_AGENT_STEALTH] = "false"

        val settings = BrowserSettings(conf)
        val args = settings.createChromeOptions(emptyMap()).toList()

        assertTrue(args.contains("--window-position=100,200"))
    }

    @Test
    fun testCreateChromeOptionsUsesCodeDefaultsWhenNotConfigured() {
        val conf = MutableConfig()
        conf[CapabilityTypes.BROWSER_LAUNCH_USER_AGENT_STEALTH] = "false"
        val settings = BrowserSettings(conf)
        val args = settings.createChromeOptions(emptyMap()).toList()

        assertTrue(args.contains("--window-position=0,0"))
    }

    @Test
    @DisplayName("Selenium capabilities are not emitted on the Chrome command line")
    fun testSeleniumCapabilitiesAreNotChromeArguments() {
        // --pageLoadStrategy and --throwExceptionOnScriptError are Selenium capabilities, not
        // Chrome switches: on a plain Chrome process they are inert noise visible in
        // chrome://version. See issue #11 section 6.
        val conf = MutableConfig()
        conf[CapabilityTypes.BROWSER_LAUNCH_USER_AGENT_STEALTH] = "false"
        val settings = BrowserSettings(conf)

        val args = settings.createChromeOptions(emptyMap()).toList()

        assertTrue(
            args.none { it.startsWith("--pageLoadStrategy") },
            "pageLoadStrategy must not be passed to Chrome, got: $args"
        )
        assertTrue(
            args.none { it.startsWith("--throwExceptionOnScriptError") },
            "throwExceptionOnScriptError must not be passed to Chrome, got: $args"
        )
        // The values are still part of the settings model, they are just not CLI arguments.
        assertEquals(ChromeDefaults.PAGE_LOAD_STRATEGY, settings.launchConfig.pageLoadStrategy)
    }

    @Test
    @DisplayName("gpu / scrollbar / audio flags are off by default so Chrome decides")
    fun testStealthHostileFlagsAreNotForcedByDefault() {
        val conf = MutableConfig()
        conf[CapabilityTypes.BROWSER_LAUNCH_USER_AGENT_STEALTH] = "false"
        val settings = BrowserSettings(conf)

        val args = settings.createChromeOptions(emptyMap()).toList()

        assertTrue("--disable-gpu" !in args, "--disable-gpu must not be forced, got: $args")
        assertTrue("--hide-scrollbars" !in args, "--hide-scrollbars must not be forced, got: $args")
        assertTrue("--mute-audio" !in args, "--mute-audio must not be forced, got: $args")
    }

    @Test
    @DisplayName("gpu / scrollbar / audio flags can be turned on from configuration")
    fun testStealthHostileFlagsAreConfigurable() {
        val conf = MutableConfig()
        conf[CapabilityTypes.BROWSER_LAUNCH_USER_AGENT_STEALTH] = "false"
        conf[CapabilityTypes.BROWSER_LAUNCH_DISABLE_GPU] = "true"
        conf[CapabilityTypes.BROWSER_LAUNCH_HIDE_SCROLLBARS] = "true"
        conf[CapabilityTypes.BROWSER_LAUNCH_MUTE_AUDIO] = "true"
        val settings = BrowserSettings(conf)

        val args = settings.createChromeOptions(emptyMap()).toList()

        assertTrue("--disable-gpu" in args, "got: $args")
        assertTrue("--hide-scrollbars" in args, "got: $args")
        assertTrue("--mute-audio" in args, "got: $args")
    }

    @Test
    @DisplayName("certificate errors are not ignored by default and can be opted in")
    fun testIgnoreCertificateErrorsDefaultAndOptIn() {
        val plain = MutableConfig()
        plain[CapabilityTypes.BROWSER_LAUNCH_USER_AGENT_STEALTH] = "false"
        val defaultSettings = BrowserSettings(plain)

        assertEquals(false, defaultSettings.launchConfig.ignoreCertificateErrors)
        assertTrue(
            "--ignore-certificate-errors" !in defaultSettings.createChromeOptions(emptyMap()).toList(),
            "certificate errors must not be ignored unless configured"
        )

        val optedIn = MutableConfig()
        optedIn[CapabilityTypes.BROWSER_LAUNCH_USER_AGENT_STEALTH] = "false"
        optedIn[CapabilityTypes.BROWSER_LAUNCH_IGNORE_CERTIFICATE_ERRORS] = "true"
        val settings = BrowserSettings(optedIn)

        assertEquals(true, settings.launchConfig.ignoreCertificateErrors)
        assertTrue(
            "--ignore-certificate-errors" in settings.createChromeOptions(emptyMap()).toList(),
            "the opt-in key must reach the command line"
        )
    }

    @Test
    @DisplayName("no-sandbox follows the launch config and an explicit key wins")
    fun testNoSandboxFollowsLaunchConfig() {
        val forcedOn = MutableConfig()
        forcedOn[CapabilityTypes.BROWSER_LAUNCH_USER_AGENT_STEALTH] = "false"
        forcedOn[CapabilityTypes.BROWSER_LAUNCH_NO_SANDBOX] = "true"
        val onSettings = BrowserSettings(forcedOn)

        assertTrue(onSettings.noSandbox)
        assertTrue("--no-sandbox" in onSettings.createChromeOptions(emptyMap()).toList())

        val forcedOff = MutableConfig()
        forcedOff[CapabilityTypes.BROWSER_LAUNCH_USER_AGENT_STEALTH] = "false"
        forcedOff[CapabilityTypes.BROWSER_LAUNCH_NO_SANDBOX] = "false"
        val offSettings = BrowserSettings(forcedOff)

        assertEquals(false, offSettings.noSandbox)
        assertTrue("--no-sandbox" !in offSettings.createChromeOptions(emptyMap()).toList())
    }

    @Test
    @DisplayName("a configured user agent is passed to Chrome with the headless token reduced")
    fun testConfiguredUserAgentIsReducedAndPassed() {
        val conf = MutableConfig()
        conf[CapabilityTypes.BROWSER_LAUNCH_USER_AGENT] =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) HeadlessChrome/153.0.0.0 Safari/537.36"
        val settings = BrowserSettings(conf)

        val args = settings.createChromeOptions(emptyMap()).toList()

        val userAgentArg = args.firstOrNull { it.startsWith("--user-agent=") }
        assertNotNull(userAgentArg, "a configured user agent must reach the command line, got: $args")
        assertTrue("HeadlessChrome" !in userAgentArg, "the headless token must be dropped: $userAgentArg")
        assertTrue(userAgentArg.contains("Chrome/153.0.0.0"), "got: $userAgentArg")
    }

    @Test
    @DisplayName("no user agent is forced when stealth is disabled and none is configured")
    fun testNoUserAgentWhenStealthDisabled() {
        val conf = MutableConfig()
        conf[CapabilityTypes.BROWSER_LAUNCH_USER_AGENT_STEALTH] = "false"
        val settings = BrowserSettings(conf)

        val args = settings.createChromeOptions(emptyMap()).toList()

        assertTrue(
            args.none { it.startsWith("--user-agent") },
            "no user agent must be forced, got: $args"
        )
    }

    @Test
    @DisplayName("the CDP transport is explicit config, then the engine default, then HTTP")
    fun testCdpTransportResolutionOrder() = withCleanCdpSettings {
        registerSocketEngine()
        try {
            val explicit = MutableConfig().apply {
                this[CapabilityTypes.BROWSER_ENGINE] = SOCKET_ENGINE_ID
                this[CapabilityTypes.BROWSER_CDP_TRANSPORT] = "browser-ws"
            }
            assertEquals(CdpTransportMode.BROWSER_WS, BrowserSettings(explicit).cdpTransport)

            val engineDefault = MutableConfig().apply {
                this[CapabilityTypes.BROWSER_ENGINE] = SOCKET_ENGINE_ID
            }
            assertEquals(CdpTransportMode.BROWSER_WS_FLATTEN, BrowserSettings(engineDefault).cdpTransport)

            assertEquals(CdpTransportMode.HTTP, BrowserSettings(MutableConfig()).cdpTransport)
        } finally {
            BrowserEngineRegistry.reset()
        }
    }

    @Test
    @DisplayName("an unknown non-blank engine id fails loudly instead of falling back to Chromium")
    fun testUnknownEngineIdFailsLoudly(): Unit = withCleanCdpSettings {
        val engineConf = MutableConfig().apply {
            this[CapabilityTypes.BROWSER_ENGINE] = "no-such-engine"
        }
        val settings = BrowserSettings(engineConf)
        assertFailsWith<IllegalArgumentException> { settings.engineId }
        assertFailsWith<IllegalArgumentException> { settings.cdpTransport }

        val socketConf = MutableConfig().apply {
            this[CapabilityTypes.BROWSER_ENGINE] = "no-such-engine"
            this[CapabilityTypes.BROWSER_CDP_ENDPOINT] = SOCKET_URL
        }
        assertFailsWith<IllegalArgumentException> { BrowserSettings(socketConf).cdpEndpoint }
        Unit
    }

    @Test
    @DisplayName("a ws endpoint never falls back to HTTP discovery")
    fun testWebSocketEndpointResolution() = withCleanCdpSettings {
        registerSocketEngine()
        try {
            val plain = MutableConfig().apply {
                this[CapabilityTypes.BROWSER_CDP_ENDPOINT] = SOCKET_URL
            }
            assertEquals(
                CdpTransportMode.BROWSER_WS,
                BrowserSettings(plain).cdpEndpoint?.transportMode,
                "a socket endpoint must not be driven over HTTP discovery",
            )

            val engineBacked = MutableConfig().apply {
                this[CapabilityTypes.BROWSER_ENGINE] = SOCKET_ENGINE_ID
                this[CapabilityTypes.BROWSER_CDP_ENDPOINT] = SOCKET_URL
            }
            assertEquals(
                CdpTransportMode.BROWSER_WS_FLATTEN,
                BrowserSettings(engineBacked).cdpEndpoint?.transportMode,
                "a non-HTTP engine default wins for a socket endpoint",
            )

            val explicit = MutableConfig().apply {
                this[CapabilityTypes.BROWSER_CDP_ENDPOINT] = SOCKET_URL
                this[CapabilityTypes.BROWSER_CDP_TRANSPORT] = "browser_ws_flatten"
            }
            assertEquals(CdpTransportMode.BROWSER_WS_FLATTEN, BrowserSettings(explicit).cdpEndpoint?.transportMode)

            val httpEndpoint = MutableConfig().apply {
                this[CapabilityTypes.BROWSER_CDP_ENDPOINT] = "http://127.0.0.1:9222"
            }
            assertEquals(CdpTransportMode.HTTP, BrowserSettings(httpEndpoint).cdpEndpoint?.transportMode)
        } finally {
            BrowserEngineRegistry.reset()
        }
    }

    @Test
    @DisplayName("displayMode getter is side-effect free")
    fun testDisplayModeGetterDoesNotMutateSystemProperties() {
        val keys = listOf(
            CapabilityTypes.BROWSER_DISPLAY_MODE,
            CapabilityTypes.BROWSER_LAUNCH_SUPERVISOR_PROCESS,
            CapabilityTypes.BROWSER_LAUNCH_SUPERVISOR_PROCESS_ARGS,
        )
        val previous = keys.associateWith { System.getProperty(it) }
        keys.forEach { System.clearProperty(it) }
        System.setProperty(CapabilityTypes.BROWSER_LAUNCH_SUPERVISOR_PROCESS, "/usr/bin/xvfb-run")
        try {
            val conf = MutableConfig().apply {
                this[CapabilityTypes.BROWSER_DISPLAY_MODE] = DisplayMode.HEADLESS.name
            }
            val settings = BrowserSettings(conf)

            assertEquals(DisplayMode.HEADLESS, settings.displayMode)
            assertNull(System.getProperty(CapabilityTypes.BROWSER_DISPLAY_MODE))
            assertEquals(
                "/usr/bin/xvfb-run",
                System.getProperty(CapabilityTypes.BROWSER_LAUNCH_SUPERVISOR_PROCESS)
            )
        } finally {
            keys.forEach { key ->
                previous[key]?.let { System.setProperty(key, it) } ?: System.clearProperty(key)
            }
        }
    }

    @Test
    @DisplayName("maxOpenTabs writes to the target config without touching system properties")
    fun testMaxOpenTabsWithConfDoesNotMutateSystemProperties() {
        val key = CapabilityTypes.BROWSER_MAX_OPEN_TABS
        val previous = System.getProperty(key)
        System.clearProperty(key)
        try {
            val conf = MutableConfig()
            BrowserSettings.maxOpenTabs(12, conf)

            assertEquals("12", conf[key])
            assertNull(System.getProperty(key))
        } finally {
            restoreSystemProperties(mapOf(key to previous))
        }
    }

    @Test
    @DisplayName("profile mode helpers write only to the provided config")
    fun testProfileModeHelpersDoNotMutateSystemProperties() {
        val keys = listOf(
            CapabilityTypes.BROWSER_PROFILE_MODE,
            CapabilityTypes.BROWSER_TYPE,
            CapabilityTypes.PRIVACY_AGENT_GENERATOR_CLASS,
            CapabilityTypes.PRIVACY_CONTEXT_NUMBER,
            CapabilityTypes.BROWSER_CONTEXT_NUMBER,
            CapabilityTypes.BROWSER_MAX_OPEN_TABS,
            CapabilityTypes.FETCH_TASK_TIMEOUT,
            CapabilityTypes.PRIVACY_CONTEXT_IDLE_TIMEOUT,
            CapabilityTypes.BROWSER_SPA_MODE,
        )
        val previous = keys.associateWith { System.getProperty(it) }
        keys.forEach { System.clearProperty(it) }
        try {
            val conf = MutableConfig()
            BrowserSettings.withBrowserContextMode(BrowserProfileMode.DEFAULT, BrowserType.DEFAULT, conf)

            assertEquals(BrowserProfileMode.DEFAULT.name, conf[CapabilityTypes.BROWSER_PROFILE_MODE])
            assertEquals("50", conf[CapabilityTypes.BROWSER_MAX_OPEN_TABS])
            assertEquals("true", conf[CapabilityTypes.BROWSER_SPA_MODE])
            keys.forEach { key ->
                assertNull(System.getProperty(key), "System property $key must not be mutated")
            }
        } finally {
            restoreSystemProperties(previous)
        }
    }

    @Test
    @DisplayName("SPA mode can be explicitly disabled with conf masking semantics")
    fun testDisableSpaMasksFallbackValues() {
        val server = MutableConfig().apply {
            this[CapabilityTypes.BROWSER_SPA_MODE] = "true"
            this[CapabilityTypes.FETCH_TASK_TIMEOUT] = Duration.ofDays(1000).toString()
            this[CapabilityTypes.PRIVACY_CONTEXT_IDLE_TIMEOUT] = Duration.ofDays(1000).toString()
        }
        val session = VolatileConfig(server)

        BrowserSettings.withSPA(false, session)

        assertEquals("false", session[CapabilityTypes.BROWSER_SPA_MODE])
        assertNull(session[CapabilityTypes.FETCH_TASK_TIMEOUT])
        assertNull(session[CapabilityTypes.PRIVACY_CONTEXT_IDLE_TIMEOUT])
        // The server configuration itself is untouched.
        assertEquals("true", server[CapabilityTypes.BROWSER_SPA_MODE])
        assertEquals(Duration.ofDays(1000).toString(), server[CapabilityTypes.FETCH_TASK_TIMEOUT])
    }

    @Test
    @DisplayName("SPA mode can still be enabled through the conf overload")
    fun testEnableSpaWithConf() {
        val conf = MutableConfig()
        BrowserSettings.withSPA(true, conf)

        assertEquals("true", conf[CapabilityTypes.BROWSER_SPA_MODE])
        assertNotNull(conf[CapabilityTypes.FETCH_TASK_TIMEOUT])
        assertNotNull(conf[CapabilityTypes.PRIVACY_CONTEXT_IDLE_TIMEOUT])
    }

    @Test
    @DisplayName("unknown display modes are rejected instead of silently becoming GUI")
    fun testDisplayModeParsers() {
        assertEquals(DisplayMode.HEADLESS, DisplayMode.fromString("headless"))
        assertEquals(DisplayMode.GUI, DisplayMode.fromString(null))
        assertNull(DisplayMode.fromStringOrNull("HEADLSS"))
        assertFailsWith<IllegalArgumentException> { DisplayMode.fromString("HEADLSS") }
    }

    private fun restoreSystemProperties(previous: Map<String, String?>) {
        previous.forEach { (key, value) ->
            value?.let { System.setProperty(key, it) } ?: System.clearProperty(key)
        }
    }

    /** Run [block] without leaked `browser.engine` / CDP system properties from other tests. */
    private fun <T> withCleanCdpSettings(block: () -> T): T {
        val keys = listOf(
            CapabilityTypes.BROWSER_ENGINE,
            CapabilityTypes.BROWSER_CDP_TRANSPORT,
            CapabilityTypes.BROWSER_CDP_ENDPOINT,
        )
        val previous = keys.associateWith { System.getProperty(it) }
        keys.forEach { System.clearProperty(it) }
        return try {
            block()
        } finally {
            restoreSystemProperties(previous)
        }
    }

    private fun registerSocketEngine() {
        BrowserEngineRegistry.register(SocketEngine())
    }

    private class SocketEngine : BrowserEngineProvider {
        override val engineId: String = SOCKET_ENGINE_ID
        override val browserType: BrowserType = BrowserType.PULSAR_CHROME
        override val profileDirName: String = SOCKET_ENGINE_ID
        override val sequentialDirName: String = SOCKET_ENGINE_ID
        override val defaultCdpTransport: CdpTransportMode = CdpTransportMode.BROWSER_WS_FLATTEN

        override fun createLauncher(conf: ImmutableConfig, settings: BrowserSettings): BrowserLauncher? = null

        override fun createBrowserService(endpoint: CdpEndpoint, settings: BrowserSettings): ChromeService? = null
    }

    private companion object {
        private const val SOCKET_ENGINE_ID = "test-socket"
        private const val SOCKET_URL = "ws://127.0.0.1:9333/devtools/browser/abc"
    }
}
