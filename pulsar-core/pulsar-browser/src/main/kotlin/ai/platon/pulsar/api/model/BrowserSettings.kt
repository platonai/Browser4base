package ai.platon.pulsar.api.model

import ai.platon.pulsar.api.ChromeDefaults
import ai.platon.pulsar.api.ChromeLaunchConfig
import ai.platon.pulsar.api.ChromeOptions
import ai.platon.pulsar.api.InteractSettings
import ai.platon.pulsar.api.engine.BrowserEngineRegistry
import ai.platon.pulsar.api.scripting.DualWorldScriptLoader
import ai.platon.pulsar.api.scripting.ScriptConfuser
import ai.platon.pulsar.api.scripting.ScriptLoader
import ai.platon.pulsar.api.scripting.SimpleScriptConfuser
import ai.platon.pulsar.common.Runtimes
import ai.platon.pulsar.common.browser.BrowserProfileMode
import ai.platon.pulsar.common.browser.BrowserType
import ai.platon.pulsar.common.config.AppConstants.*
import ai.platon.pulsar.common.config.CapabilityTypes.*
import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.common.config.MutableConfig
import ai.platon.pulsar.common.getLogger
import ai.platon.pulsar.common.proxy.ProxyEntry
import java.net.URI
import java.time.Duration

open class BrowserSettings constructor(
    /**
     * The configuration.
     * */
    val config: ImmutableConfig = ImmutableConfig(loadDefaults = true)
) {
    /**
     * Settings helpers.
     *
     * Every setter accepts an optional [MutableConfig] `conf`:
     * * `conf == null` writes JVM-wide system properties (global override, affects all sessions).
     * * `conf != null` writes only the given config layer and never mutates system properties.
     *
     * Clearing a value on a config layer records a tombstone, so the cleared value also hides a
     * fallback configuration value for that layer.
     * */
    companion object {
        private val logger = getLogger(BrowserSettings::class)

        /**
         * The viewport size for browser to rendering all webpages.
         * */
        var VIEWPORT = DEFAULT_VIEWPORT!!

        /**
         * The screenshot quality.
         * Compression quality from range [0..100] (jpeg only) to capture screenshots.
         * */
        var SCREENSHOT_QUALITY = ChromeDefaults.SCREENSHOT_QUALITY

        /**
         * The default script confuser, which is used to confuse the javascript that will be injected to the webpage.
         *
         * If you want to use a custom script confuser, you need to set the field before the BrowserSettings object is created.
         * If you are using spring boot, you should set the field in a ApplicationContextInitializer.
         * */
        var SCRIPT_CONFUSER: ScriptConfuser = SimpleScriptConfuser()

        var RANDOM_BROWSER_PROFILE_GENERATOR_CLASS_NAME =
            "ai.platon.pulsar.browser.privacy.RandomBrowserProfileGenerator"
        var SEQUENTIAL_BROWSER_PROFILE_GENERATOR_CLASS_NAME =
            "ai.platon.pulsar.browser.privacy.SequentialBrowserProfileGenerator"
        var PROTOTYPE_BROWSER_PROFILE_GENERATOR_CLASS_NAME =
            "ai.platon.pulsar.browser.privacy.PrototypeBrowserProfileGenerator"
        var DEFAULT_BROWSER_PROFILE_GENERATOR_CLASS_NAME =
            "ai.platon.pulsar.browser.privacy.DefaultBrowserProfileGenerator"
        var SYSTEM_DEFAULT_BROWSER_PROFILE_GENERATOR_CLASS_NAME =
            "ai.platon.pulsar.browser.privacy.SystemDefaultBrowserProfileGenerator"

        /**
         * Specify the browser type to fetch webpages.
         * */
        @JvmStatic
        fun withBrowser(browserType: BrowserType, conf: MutableConfig? = null): Companion {
            if (browserType == BrowserType.PLAYWRIGHT_CHROME) {
                System.err.println("Warning: PLAYWRIGHT support is deprecated")
            }

            if (conf == null) {
                System.setProperty(BROWSER_TYPE, browserType.name)
            } else {
                conf[BROWSER_TYPE] = browserType.name
            }
            return BrowserSettings
        }

        /**
         * Applies the profile mode and browser type from [sourceConf] using [withBrowserContextMode].
         *
         * Note: when [targetConf] is `null`, the resolved preset (profile mode, browser type,
         * contexts, max tabs, SPA) is written to JVM-wide system properties. Pass an explicit
         * [targetConf] to keep the override scoped to one session.
         * */
        @JvmStatic
        fun overrideBrowserContextMode(sourceConf: ImmutableConfig, targetConf: MutableConfig? = null): Companion {
            val modeString = sourceConf[BROWSER_PROFILE_MODE]?.uppercase()
            val browserType = sourceConf.getEnum(BROWSER_TYPE, BrowserType.DEFAULT)
            val mode = BrowserProfileMode.fromString(modeString)
            return withBrowserContextMode(mode, browserType, targetConf)
        }

        @JvmStatic
        fun withBrowserContextMode(contextMode: BrowserProfileMode, conf: MutableConfig? = null): Companion =
            withBrowserContextMode(contextMode, BrowserType.DEFAULT, conf)

        /**
         * Applies a browser profile preset.
         *
         * `DEFAULT`, `SYSTEM_DEFAULT` and `PROTOTYPE` presets configure one browser context,
         * 50 open tabs and SPA mode. Explicit setters called afterwards override these preset
         * values.
         * */
        @JvmStatic
        fun withBrowserContextMode(
            profileMode: BrowserProfileMode,
            browserType: BrowserType,
            conf: MutableConfig? = null
        ): Companion {
            if (conf == null) {
                System.setProperty(BROWSER_PROFILE_MODE, profileMode.name)
            } else {
                conf[BROWSER_PROFILE_MODE] = profileMode.name
            }

            when (profileMode) {
                BrowserProfileMode.SYSTEM_DEFAULT -> {
                    withSystemDefaultBrowserInternal(browserType, conf)
                }

                BrowserProfileMode.DEFAULT -> {
                    withDefaultBrowserInternal(browserType, conf)
                }

                BrowserProfileMode.PROTOTYPE -> {
                    withPrototypeBrowserInternal(browserType, conf)
                }

                BrowserProfileMode.TEMPORARY -> {
                    withTemporaryBrowserInternal(browserType, conf)
                }

                BrowserProfileMode.SEQUENTIAL -> {
                    withSequentialBrowsersInternal(browserType, 10, conf)
                }
            }

            return BrowserSettings
        }

        private fun withSystemDefaultBrowserInternal(browserType: BrowserType, conf: MutableConfig? = null): Companion {
            val classReference = SYSTEM_DEFAULT_BROWSER_PROFILE_GENERATOR_CLASS_NAME
            if (conf == null) {
                System.setProperty(PRIVACY_AGENT_GENERATOR_CLASS, classReference)
            } else {
                conf[PRIVACY_AGENT_GENERATOR_CLASS] = classReference
            }
            withBrowser(browserType, conf).maxBrowserContexts(1, conf).maxOpenTabs(50, conf).withSPA(conf)
            return BrowserSettings
        }

        private fun withDefaultBrowserInternal(browserType: BrowserType, conf: MutableConfig? = null): Companion {
            val classReference = DEFAULT_BROWSER_PROFILE_GENERATOR_CLASS_NAME
            if (conf == null) {
                System.setProperty(PRIVACY_AGENT_GENERATOR_CLASS, classReference)
            } else {
                conf[PRIVACY_AGENT_GENERATOR_CLASS] = classReference
            }
            withBrowser(browserType, conf).maxBrowserContexts(1, conf).maxOpenTabs(50, conf).withSPA(conf)
            return BrowserSettings
        }

        private fun withPrototypeBrowserInternal(browserType: BrowserType, conf: MutableConfig? = null): Companion {
            val classReference = PROTOTYPE_BROWSER_PROFILE_GENERATOR_CLASS_NAME
            if (conf == null) {
                System.setProperty(PRIVACY_AGENT_GENERATOR_CLASS, classReference)
            } else {
                conf[PRIVACY_AGENT_GENERATOR_CLASS] = classReference
            }
            withBrowser(browserType, conf).maxBrowserContexts(1, conf).maxOpenTabs(50, conf).withSPA(conf)
            return BrowserSettings
        }

        fun withSequentialBrowsers(maxAgents: Int, conf: MutableConfig? = null): Companion {
            return withSequentialBrowsersInternal(BrowserType.PULSAR_CHROME, maxAgents, conf)
        }

        fun withSequentialBrowsers(browserType: BrowserType, maxAgents: Int, conf: MutableConfig? = null): Companion {
            return withSequentialBrowsersInternal(browserType, maxAgents, conf)
        }

        private fun withSequentialBrowsersInternal(
            browserType: BrowserType,
            maxAgents: Int,
            conf: MutableConfig? = null
        ): Companion {
            withBrowser(browserType, conf)
            if (conf == null) {
                System.setProperty(BROWSER_PROFILE_MODE, "SEQUENTIAL")
                System.setProperty(MAX_SEQUENTIAL_PRIVACY_AGENT_NUMBER, "$maxAgents")
            } else {
                conf[BROWSER_PROFILE_MODE] = "SEQUENTIAL"
                conf[MAX_SEQUENTIAL_PRIVACY_AGENT_NUMBER] = "$maxAgents"
            }
            val classReference = SEQUENTIAL_BROWSER_PROFILE_GENERATOR_CLASS_NAME
            if (conf == null) {
                System.setProperty(PRIVACY_AGENT_GENERATOR_CLASS, classReference)
            } else {
                conf[PRIVACY_AGENT_GENERATOR_CLASS] = classReference
            }
            return BrowserSettings
        }

        private fun withTemporaryBrowserInternal(browserType: BrowserType, conf: MutableConfig? = null): Companion {
            val classReference = RANDOM_BROWSER_PROFILE_GENERATOR_CLASS_NAME
            if (conf == null) {
                System.setProperty(PRIVACY_AGENT_GENERATOR_CLASS, classReference)
            } else {
                conf[PRIVACY_AGENT_GENERATOR_CLASS] = classReference
            }
            withBrowser(browserType, conf)
            return BrowserSettings
        }

        /**
         * Launch the browser in GUI mode.
         *
         * Clears/masks the supervisor process configuration and sets display mode to GUI. Falls
         * back to [headless] when the current environment does not support a GUI.
         * */
        @JvmStatic
        fun withGUI(conf: MutableConfig? = null): Companion {
            if (Runtimes.hasOnlyHeadlessBrowser()) {
                logger.warn("The current environment has no GUI support, fallback to headless mode")
                headless(conf)
                return BrowserSettings
            }

            listOf(
                BROWSER_LAUNCH_SUPERVISOR_PROCESS,
                BROWSER_LAUNCH_SUPERVISOR_PROCESS_ARGS
            ).forEach {
                if (conf == null) System.clearProperty(it) else conf.unset(it)
            }

            if (conf == null) {
                System.setProperty(BROWSER_DISPLAY_MODE, DisplayMode.GUI.name)
            } else {
                conf[BROWSER_DISPLAY_MODE] = DisplayMode.GUI.name
            }

            return BrowserSettings
        }

        /**
         * Launch the browser in GUI mode.
         * */
        @JvmStatic
        fun headed(conf: MutableConfig? = null) = withGUI(conf)

        /**
         * Launch the browser in headless mode.
         *
         * Clears/masks the supervisor process configuration and sets display mode to HEADLESS.
         * */
        @JvmStatic
        fun headless(conf: MutableConfig? = null): Companion {
            listOf(
                BROWSER_LAUNCH_SUPERVISOR_PROCESS,
                BROWSER_LAUNCH_SUPERVISOR_PROCESS_ARGS
            ).forEach { if (conf == null) System.clearProperty(it) else conf.unset(it) }

            if (conf == null) {
                System.setProperty(BROWSER_DISPLAY_MODE, DisplayMode.HEADLESS.name)
            } else {
                conf[BROWSER_DISPLAY_MODE] = DisplayMode.HEADLESS.name
            }

            return BrowserSettings
        }

        /**
         * Launch the browser in supervised mode.
         * */
        @JvmStatic
        fun supervised(conf: MutableConfig? = null): Companion {
            if (conf == null) {
                System.setProperty(BROWSER_DISPLAY_MODE, DisplayMode.SUPERVISED.name)
            } else {
                conf[BROWSER_DISPLAY_MODE] = DisplayMode.SUPERVISED.name
            }
            return BrowserSettings
        }

        @Deprecated("Use maxBrowserContexts instead", ReplaceWith("BrowserSettings.maxBrowserContexts(n)"))
        @JvmStatic
        fun maxBrowsers(n: Int, conf: MutableConfig? = null): Companion = maxBrowserContexts(n, conf)

        /**
         * Set the max number of browser contexts, each browser context has a separate profile.
         * */
        @JvmStatic
        fun maxBrowserContexts(n: Int, conf: MutableConfig? = null): Companion {
            if (n <= 0) {
                throw IllegalArgumentException("The number of browser contexts has to be greater than 0")
            }
            if (n > 50) {
                System.err.println("Browser4: The number of browser contexts is too large, it may cause out of disk space")
            }

            // PRIVACY_CONTEXT_NUMBER is deprecated, use BROWSER_CONTEXT_NUMBER instead
            if (conf == null) {
                System.setProperty(PRIVACY_CONTEXT_NUMBER, "$n")
                System.setProperty(BROWSER_CONTEXT_NUMBER, "$n")
            } else {
                conf[PRIVACY_CONTEXT_NUMBER] = "$n"
                conf[BROWSER_CONTEXT_NUMBER] = "$n"
            }

            return BrowserSettings
        }

        /**
         * Set the max number to open tabs in each browser context.
         *
         * Writes `browser.max.open.tabs` to [conf] when provided, otherwise to JVM system
         * properties. The value must be in `1..50`.
         * */
        @JvmStatic
        @JvmOverloads
        fun maxOpenTabs(n: Int, conf: MutableConfig? = null): Companion {
            require(n > 0) { "The number of open tabs has to be > 0" }
            require(n <= 50) { "The number of open tabs has to be <= 50" }

            if (conf == null) {
                System.setProperty(BROWSER_MAX_OPEN_TABS, "$n")
            } else {
                conf[BROWSER_MAX_OPEN_TABS] = "$n"
            }
            return BrowserSettings
        }

        /**
         * Tell the system to work with single page application.
         * To collect SPA data, the execution needs to have no timeout limit.
         * */
        @JvmStatic
        fun withSPA(conf: MutableConfig? = null): Companion = withSPA(true, conf)

        /**
         * Enable or explicitly disable single page application mode.
         *
         * Disabling SPA writes `browser.spa.mode=false` and clears/masks the SPA timeouts, so a
         * session-level config can override a server-level or profile-level SPA default.
         * */
        @JvmStatic
        @JvmOverloads
        fun withSPA(enabled: Boolean, conf: MutableConfig? = null): Companion {
            if (enabled) {
                if (conf == null) {
                    System.setProperty(FETCH_TASK_TIMEOUT, Duration.ofDays(1000).toString())
                    System.setProperty(PRIVACY_CONTEXT_IDLE_TIMEOUT, Duration.ofDays(1000).toString())
                    System.setProperty(BROWSER_SPA_MODE, "true")
                } else {
                    conf[FETCH_TASK_TIMEOUT] = Duration.ofDays(1000).toString()
                    conf[PRIVACY_CONTEXT_IDLE_TIMEOUT] = Duration.ofDays(1000).toString()
                    conf[BROWSER_SPA_MODE] = "true"
                }
            } else {
                if (conf == null) {
                    System.setProperty(BROWSER_SPA_MODE, "false")
                    System.clearProperty(FETCH_TASK_TIMEOUT)
                    System.clearProperty(PRIVACY_CONTEXT_IDLE_TIMEOUT)
                } else {
                    conf[BROWSER_SPA_MODE] = "false"
                    conf.unset(FETCH_TASK_TIMEOUT)
                    conf.unset(PRIVACY_CONTEXT_IDLE_TIMEOUT)
                }
            }
            return BrowserSettings
        }

        /**
         * Disable single page application mode explicitly.
         * */
        @JvmStatic
        @JvmOverloads
        fun disableSPA(conf: MutableConfig? = null): Companion = withSPA(false, conf)

        /**
         * Use the specified interact settings to interact with webpages.
         * */
        fun withInteractSettings(settings: InteractSettings, conf: MutableConfig? = null): Companion {
            if (conf == null) {
                settings.overrideSystemProperties()
            } else {
                settings.overrideConfiguration(conf)
            }

            return BrowserSettings
        }

        /**
         * Enable url blocking. If url blocking is enabled and the blocking rules are set,
         * resources matching the rules will be blocked by the browser.
         * */
        @JvmStatic
        fun enableUrlBlocking(conf: MutableConfig? = null): Companion {
            if (conf == null) {
                System.setProperty(BROWSER_RESOURCE_BLOCK_PROBABILITY, "1.0")
            } else {
                conf[BROWSER_RESOURCE_BLOCK_PROBABILITY] = "1.0"
            }
            return BrowserSettings
        }

        /**
         * Enable url blocking with the given probability.
         * The probability must be in [0, 1].
         * */
        @JvmStatic
        fun enableUrlBlocking(probability: Float, conf: MutableConfig? = null): Companion {
            require(probability in 0.0f..1.0f)
            if (conf == null) {
                System.setProperty(BROWSER_RESOURCE_BLOCK_PROBABILITY, "$probability")
            } else {
                conf[BROWSER_RESOURCE_BLOCK_PROBABILITY] = "$probability"
            }
            return BrowserSettings
        }

        /**
         * Disable url blocking. If url blocking is disabled, blocking rules are ignored.
         * */
        @JvmStatic
        fun disableUrlBlocking(conf: MutableConfig? = null): Companion {
            if (conf == null) {
                System.setProperty(BROWSER_RESOURCE_BLOCK_PROBABILITY, "0.0")
            } else {
                conf[BROWSER_RESOURCE_BLOCK_PROBABILITY] = "0.0"
            }
            return BrowserSettings
        }

        /**
         * Block all images.
         * */
        @JvmStatic
        fun blockImages(conf: MutableConfig? = null): Companion {
            enableUrlBlocking(conf)
            return BrowserSettings
        }

        /**
         * Enable user agent overriding.
         *
         * Inappropriate user agent overriding will be detected by the target website and
         * the visits will be blocked.
         * */
        @JvmStatic
        fun enableUserAgentOverriding(conf: MutableConfig? = null): Companion {
            if (conf == null) {
                System.setProperty(BROWSER_ENABLE_UA_OVERRIDING, "true")
            } else {
                conf[BROWSER_ENABLE_UA_OVERRIDING] = "true"
            }
            return BrowserSettings
        }

        /**
         * Disable user agent overriding.
         *
         * Inappropriate user agent overriding will be detected by the target website and
         * the visits will be blocked.
         * */
        @JvmStatic
        fun disableUserAgentOverriding(conf: MutableConfig? = null): Companion {
            if (conf == null) {
                System.setProperty(BROWSER_ENABLE_UA_OVERRIDING, "false")
            } else {
                conf[BROWSER_ENABLE_UA_OVERRIDING] = "false"
            }
            return BrowserSettings
        }

        /**
         * Export all pages automatically once they are fetched.
         *
         * The export directory is under AppPaths.WEB_CACHE_DIR.
         * A typical export path is:
         *
         * * AppPaths.WEB_CACHE_DIR/default/pulsar_chrome/OK/amazon-com
         * * C:\Users\pereg\AppData\Local\Temp\pulsar-pereg\cache\web\default\pulsar_chrome\OK\amazon-com
         * */
        @JvmStatic
        fun enableOriginalPageContentAutoExporting(conf: MutableConfig? = null): Companion {
            if (conf == null) {
                System.setProperty(FETCH_PAGE_AUTO_EXPORT_LIMIT, Int.MAX_VALUE.toString())
            } else {
                conf[FETCH_PAGE_AUTO_EXPORT_LIMIT] = Int.MAX_VALUE.toString()
            }
            return BrowserSettings
        }

        /**
         * Export at most [limit] pages once they are fetched.
         *
         * The export directory is under AppPaths.WEB_CACHE_DIR.
         * A typical export path is:
         *
         * * AppPaths.WEB_CACHE_DIR/default/pulsar_chrome/OK/amazon-com
         * * C:\Users\pereg\AppData\Local\Temp\pulsar-pereg\cache\web\default\pulsar_chrome\OK\amazon-com
         * */
        @JvmStatic
        fun enableOriginalPageContentAutoExporting(limit: Int, conf: MutableConfig? = null): Companion {
            if (conf == null) {
                System.setProperty(FETCH_PAGE_AUTO_EXPORT_LIMIT, limit.toString())
            } else {
                conf[FETCH_PAGE_AUTO_EXPORT_LIMIT] = limit.toString()
            }
            return BrowserSettings
        }

        /**
         * Disable original page content exporting.
         * */
        @JvmStatic
        fun disableOriginalPageContentAutoExporting(conf: MutableConfig? = null): Companion {
            if (conf == null) {
                System.setProperty(FETCH_PAGE_AUTO_EXPORT_LIMIT, "0")
            } else {
                conf[FETCH_PAGE_AUTO_EXPORT_LIMIT] = "0"
            }
            return BrowserSettings
        }
    }

    /**
     * The javascript to execute by Web browsers.
     * */
    private val jsPropertyNames: List<String>
        get() = config[FETCH_CLIENT_JS_COMPUTED_STYLES, CLIENT_JS_PROPERTY_NAMES].split(", ")

    /**
     * The screen viewport.
     * */
    val viewportSize get() = VIEWPORT

    /**
     * The supervisor process
     * */
    val supervisorProcess get() = config.get(BROWSER_LAUNCH_SUPERVISOR_PROCESS)

    /**
     * The supervisor process arguments
     * */
    val supervisorProcessArgs get() = config.getTrimmedStringCollection(BROWSER_LAUNCH_SUPERVISOR_PROCESS_ARGS)

    /**
     * Extra Chrome command-line arguments read from the configuration file, configured by
     * `browser.launch.chrome.args` (see [CapabilityTypes.BROWSER_LAUNCH_CHROME_ARGS]).
     *
     * Arguments are whitespace-separated; double quotes group an argument that contains
     * whitespace. They are appended to the Chrome command line exactly as written when the
     * browser is launched.
     * */
    val chromeArguments: List<String>
        get() {
            val configured = config.get(BROWSER_LAUNCH_CHROME_ARGS)?.trim().orEmpty()
            return if (configured.isBlank()) emptyList() else ChromeOptions.parseArguments(configured)
        }

    /**
     * Add a --no-sandbox flag to launch the chrome if we are running inside a virtual machine,
     * for example, virtualbox, vmware or WSL.
     *
     * The value comes from [ChromeLaunchConfig.noSandbox]: the environment is detected
     * (Linux root/container/WSL) and an explicit `browser.launch.no.sandbox` always wins.
     * */
    val noSandbox get() = launchConfig.noSandbox

    /**
     * The browser's display mode, can be one of the following values:
     * * headless
     * * GUI
     * * supervised
     * */
    val displayMode
        get() = when {
            // Force headless mode if there is no display, without mutating global system properties.
            Runtimes.hasOnlyHeadlessBrowser() -> DisplayMode.HEADLESS
            config[BROWSER_DISPLAY_MODE] != null -> config.getEnum(BROWSER_DISPLAY_MODE, DisplayMode.HEADLESS)
            else -> DisplayMode.GUI
        }

    /**
     * If true, the browser will run in supervised mode.
     * */
    val isSupervised get() = displayMode == DisplayMode.SUPERVISED

    /**
     * If true, the browser will run in headless mode.
     * */
    val isHeadless get() = displayMode == DisplayMode.HEADLESS

    /**
     * If true, the browser will run in GUI mode as normal.
     * */
    val isGUI get() = displayMode == DisplayMode.GUI

    /**
     * Check if it's SPA mode, SPA stands for Single Page Application.
     *
     * If PulsarPRA works in SPA mode:
     * 1. execution of loads and fetches has no timeout limit, so we can interact with the page as long as we want.
     * */
    val isSPA get() = config.getBoolean(BROWSER_SPA_MODE, false)

    /**
     * The resolved browser engine id, `chrome` when `browser.engine` is unset.
     *
     * The value is a lookup key only — for [BrowserEngineRegistry] and for
     * `ai.platon.pulsar.chrome.compat.patch.CdpPatchRegistry`. Behavior is never selected by
     * comparing it against an engine name; capability values such as [cdpTransport] already
     * encode everything engine-specific.
     */
    val engineId: String
        get() = runCatching { BrowserEngineRegistry.resolve(config[BROWSER_ENGINE]) }
            .getOrNull()?.engineId
            ?: BrowserEngineRegistry.CHROMIUM_ENGINE_ID

    /**
     * The CDP transport mode of this browser (issue #20).
     *
     * Resolution order:
     * 1. an explicit `browser.cdp.transport` value,
     * 2. the resolved engine provider's `defaultCdpTransport`,
     * 3. [CdpTransportMode.HTTP] (the Chromium behavior).
     *
     * Selection is capability-based: no engine name is compared here.
     */
    val cdpTransport: CdpTransportMode
        get() {
            CdpTransportMode.fromStringOrNull(config[BROWSER_CDP_TRANSPORT])?.let { return it }
            val engine = runCatching { BrowserEngineRegistry.resolve(config[BROWSER_ENGINE]) }.getOrNull()
            return engine?.defaultCdpTransport ?: CdpTransportMode.HTTP
        }

    /**
     * The explicit browser-level CDP endpoint from `browser.cdp.endpoint`, or `null`.
     *
     * The transport is resolved from the URL itself when `browser.cdp.transport` is unset, see
     * [endpointTransport].
     */
    val cdpEndpoint: CdpEndpoint?
        get() {
            val url = config[BROWSER_CDP_ENDPOINT]?.trim().orEmpty()
            if (url.isEmpty()) {
                return null
            }
            return CdpEndpoint.of(url, endpointTransport(url))
        }

    /**
     * The transport an endpoint URL implies.
     *
     * An explicit `browser.cdp.transport` always wins. Otherwise an `http(s)://` endpoint is
     * driven over HTTP discovery, while a `ws(s)://` endpoint cannot be: it has to use a socket
     * mode — the engine default when that is a socket mode, else plain `BROWSER_WS`. Falling
     * back to [CdpTransportMode.HTTP] would make the HTTP provider ignore the URL and probe
     * port 9222 instead.
     */
    private fun endpointTransport(url: String): CdpTransportMode {
        CdpTransportMode.fromStringOrNull(config[BROWSER_CDP_TRANSPORT])?.let { return it }
        if (!isSocketUrl(url)) {
            return CdpTransportMode.HTTP
        }
        val engineDefault = runCatching { BrowserEngineRegistry.resolve(config[BROWSER_ENGINE]) }
            .getOrNull()?.defaultCdpTransport
        return engineDefault?.takeIf { it != CdpTransportMode.HTTP } ?: CdpTransportMode.BROWSER_WS
    }

    private fun isSocketUrl(url: String): Boolean {
        val scheme = url.substringBefore("://", "").trim().lowercase()
        return scheme == "ws" || scheme == "wss"
    }

    /**
     * The probability to block resource requests.
     * The probability must be in [0, 1].
     * */
    val resourceBlockProbability get() = config.getFloat(BROWSER_RESOURCE_BLOCK_PROBABILITY, 0.0f)

    /**
     * Check if user agent overriding is enabled. User agent overriding is disabled by default,
     * because inappropriate user agent overriding can be detected by the website,
     * furthermore, there is no obvious benefits to rotate the user agent.
     *
     * Note: this only gates the `userAgentOverride` label on `AbstractBrowser`, a JVM-side value
     * that never reaches the wire. User agent rotation and the headless-token fix are applied at
     * launch instead — see [resolveUserAgent], `browser.launch.user.agent` and
     * `browser.launch.user.agent.stealth`.
     * */
    val isUserAgentOverridingEnabled get() = config.getBoolean(BROWSER_ENABLE_UA_OVERRIDING, false)

    val fetchTaskTimeout get() = config.getDuration(FETCH_TASK_TIMEOUT, FETCH_TASK_TIMEOUT_DEFAULT)

    val pollingDriverTimeout get() = config.getDuration(POLLING_DRIVER_TIMEOUT, POLLING_DRIVER_TIMEOUT_DEFAULT)

    /**
     * The interaction settings. Interaction settings define how the system
     * interacts with webpages to mimic the behavior of real people.
     * */
    val interactSettings get() = InteractSettings.fromJson(config[BROWSER_INTERACT_SETTINGS], InteractSettings.DEFAULT)

    /**
     * The browser launch config, loaded once from the configuration file.
     *
     * Code defaults come from [ChromeDefaults]; configurable items (e.g.
     * browser.launch.window.position) are overridden at load time, so the
     * effective values are stable during the whole lifetime of this settings.
     * */
    val launchConfig: ChromeLaunchConfig = ChromeLaunchConfig.load(config)

    /**
     * Page load strategy.
     *
     * Browser4 checks document ready using javascript so just set the strategy to be none.
     *
     * @see <a href='https://blog.knoldus.com/page-loading-strategy-in-the-selenium-webdriver/'>
     *     Page Loading Strategy</a>
     * */
    var pageLoadStrategy = launchConfig.pageLoadStrategy

    /**
     * The user agent to use.
     * */
    val userAgent = UserAgent()

    /**
     * The script confuser.
     * */
    val confuser = BrowserSettings.SCRIPT_CONFUSER

    /**
     * The script loader (legacy, single-world).
     * @deprecated Use dualWorldScriptLoader for dual-world architecture
     * */
    @Deprecated("Use dualWorldScriptLoader for dual-world architecture")
    val scriptLoader = ScriptLoader(confuser, jsPropertyNames)

    /**
     * The dual-world script loader.
     * Separates Page World scripts (stealth) from Isolated World scripts (runtime).
     * */
    val dualWorldScriptLoader = DualWorldScriptLoader(confuser, jsPropertyNames)

    open fun formatViewPort(delimiter: String = ","): String {
        return "${VIEWPORT.width}$delimiter${VIEWPORT.height}"
    }

    open fun createChromeOptions(generalOptions: Map<String, Any>): ChromeOptions {
        val chromeOptions = ChromeOptions()
        chromeOptions.merge(generalOptions)

        // rewrite proxy argument
        chromeOptions.removeArgument("proxy")
        when (val proxy = generalOptions["proxy"]) {
            is String -> chromeOptions.proxyServer = proxy
            is URI -> chromeOptions.proxyServer = proxy.host + ":" + proxy.port
            is ProxyEntry -> chromeOptions.proxyServer = proxy.hostPort
        }

        chromeOptions.headless = isHeadless
        chromeOptions.noSandbox = noSandbox
        // --no-startup-window tells Chrome to skip creating its initial window.
        // That is correct for headless mode (no window is wanted) but wrong for
        // headed mode: with the default noStartupWindow=true, a headed browser
        // starts with a process and a CDP endpoint but no visible window, which
        // looks like a hang to users (issue: headed window silently missing).
        chromeOptions.noStartupWindow = isHeadless

        // Flags that used to be forced on. They are now driven by configuration so the program
        // does not "effectively set" the key, which is what let them override
        // browser.launch.chrome.args. See issue #11 section 6.
        chromeOptions.disableGpu = launchConfig.disableGpu
        chromeOptions.hideScrollbars = launchConfig.hideScrollbars
        chromeOptions.muteAudio = launchConfig.muteAudio
        chromeOptions.ignoreCertificateErrors = launchConfig.ignoreCertificateErrors

        // Replace the HeadlessChrome token at launch: the only mechanism that reaches every
        // JavaScript scope (page, iframes, dedicated/shared/service workers) while leaving the
        // Client Hints intact. See issue #11 section 1.
        resolveUserAgent()?.let { chromeOptions.userAgent = it }

        chromeOptions
            .addArgument("window-position", launchConfig.windowPosition)
            .addArgument("window-size", formatViewPort())
            .addArgument("disable-blink-features", ChromeDefaults.DISABLE_BLINK_FEATURES)
        // NOTE: --pageLoadStrategy and --throwExceptionOnScriptError are intentionally NOT added.
        // They are Selenium capabilities, not Chrome switches; on the command line of a plain
        // Chrome process they are inert noise that shows up in chrome://version.
//            .addArgument("start-maximized")

        return chromeOptions
    }

    /**
     * The user agent to pass to `--user-agent`, or `null` to let Chrome decide.
     *
     * A configured [ChromeLaunchConfig.userAgent] wins. Otherwise, when
     * [ChromeLaunchConfig.userAgentStealth] is enabled, a reduced user agent is derived from the
     * installed Chrome version so the session does not advertise `HeadlessChrome/<version>`.
     */
    open fun resolveUserAgent(): String? {
        val configured = launchConfig.userAgent.trim().takeIf { it.isNotEmpty() }
        if (configured != null) {
            return ReducedUserAgent.reduce(configured)
        }
        if (!launchConfig.userAgentStealth) {
            return null
        }

        return ReducedUserAgent.buildOrNull()
    }
}
