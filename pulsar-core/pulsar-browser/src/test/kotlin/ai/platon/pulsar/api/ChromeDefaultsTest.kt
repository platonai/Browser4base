package ai.platon.pulsar.api

import ai.platon.pulsar.common.Runtimes
import ai.platon.pulsar.common.config.CapabilityTypes
import ai.platon.pulsar.common.config.MutableConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChromeDefaultsTest {

    @Test
    fun testLaunchConfigLoadsCodeDefaultsWhenNotConfigured() {
        val config = ChromeLaunchConfig.load(MutableConfig())

        assertEquals(ChromeDefaults.WINDOW_POSITION, config.windowPosition)
        assertEquals(ChromeDefaults.PAGE_LOAD_STRATEGY, config.pageLoadStrategy)
        assertEquals(ChromeDefaults.THROW_EXCEPTION_ON_SCRIPT_ERROR, config.throwExceptionOnScriptError)
    }

    @Test
    fun testLaunchConfigLoadsOverridesFromConfigFile() {
        val conf = MutableConfig()
        conf[CapabilityTypes.BROWSER_LAUNCH_WINDOW_POSITION] = "100,200"
        conf[CapabilityTypes.BROWSER_LAUNCH_PAGE_LOAD_STRATEGY] = "eager"
        conf[CapabilityTypes.BROWSER_LAUNCH_THROW_EXCEPTION_ON_SCRIPT_ERROR] = "false"

        val config = ChromeLaunchConfig.load(conf)

        assertEquals("100,200", config.windowPosition)
        assertEquals("eager", config.pageLoadStrategy)
        assertEquals(false, config.throwExceptionOnScriptError)
    }

    @Test
    fun testChromeOptionsDefaultsAreCentralizedInChromeDefaults() {
        val options = ChromeOptions()

        assertEquals(ChromeDefaults.HEADLESS, options.headless)
        assertEquals(ChromeDefaults.REMOTE_DEBUGGING_PORT, options.remoteDebuggingPort)
        assertEquals(ChromeDefaults.DISABLE_BLINK_FEATURES, options.disableBlinkFeatures)
        assertEquals(ChromeDefaults.REMOTE_ALLOW_ORIGINS, options.remoteAllowOrigins)
        assertEquals(ChromeDefaults.NO_SANDBOX, options.noSandbox)
        assertEquals(ChromeDefaults.PROXY_SERVER, options.proxyServer)
    }

    @Test
    fun testLaunchLogicDefaultsAreCentralized() {
        assertTrue(ChromeDefaults.LAUNCH_RETRY_COUNT > 0)
        assertTrue(ChromeDefaults.LAUNCH_RETRY_INTERVAL_MS > 0)
        assertEquals(5, ChromeDefaults.LAUNCH_RETRY_COUNT)
        assertEquals(3000L, ChromeDefaults.LAUNCH_RETRY_INTERVAL_MS)
        assertEquals(
            listOf("--remote-debugging-port=0", "--remote-allow-origins=*", "about:blank"),
            ChromeDefaults.SYSTEM_DEFAULT_BROWSER_ARGS
        )
    }

    @Test
    fun testRuntimeEnableIsOffByDefaultAndCanBeOptedIn() {
        // Runtime.enable is the canonical CDP-leak signal; the driver does not need it, so it
        // must not be sent unless a caller explicitly opts in. See issue #11 section 8.
        assertEquals(false, ChromeDefaults.RUNTIME_ENABLE)
        assertEquals(false, ChromeLaunchConfig.load(MutableConfig()).runtimeEnable)

        val conf = MutableConfig()
        conf[CapabilityTypes.BROWSER_LAUNCH_RUNTIME_ENABLE] = "true"

        assertEquals(true, ChromeLaunchConfig.load(conf).runtimeEnable)
    }

    @Test
    fun testIgnoreCertificateErrorsIsOffByDefaultAndCanBeOptedIn() {
        // Ignoring certificate errors loads invalid-certificate subresources, which a page can
        // observe. It must not be forced; the key is the opt-in. See issue #14.
        assertEquals(false, ChromeDefaults.IGNORE_CERTIFICATE_ERRORS)
        assertEquals(false, ChromeLaunchConfig.load(MutableConfig()).ignoreCertificateErrors)

        val conf = MutableConfig()
        conf[CapabilityTypes.BROWSER_LAUNCH_IGNORE_CERTIFICATE_ERRORS] = "true"

        assertEquals(true, ChromeLaunchConfig.load(conf).ignoreCertificateErrors)
    }

    @Test
    fun testNoSandboxConfigOverridesEnvironmentDetection() {
        val conf = MutableConfig()
        conf[CapabilityTypes.BROWSER_LAUNCH_NO_SANDBOX] = "true"
        assertEquals(true, ChromeLaunchConfig.load(conf).noSandbox)

        conf[CapabilityTypes.BROWSER_LAUNCH_NO_SANDBOX] = "false"
        assertEquals(false, ChromeLaunchConfig.load(conf).noSandbox)

        // Without the key the constructor default is the environment check, not a literal true.
        // Use the data class default, not load(): environments such as CI may set the key.
        assertEquals(Runtimes.isNoSandboxRequired(), ChromeLaunchConfig().noSandbox)
    }
}
