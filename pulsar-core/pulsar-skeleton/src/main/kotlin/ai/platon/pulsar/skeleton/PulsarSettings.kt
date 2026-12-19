package ai.platon.pulsar.skeleton

import ai.platon.pulsar.api.DomSettlePolicy
import ai.platon.pulsar.api.InteractSettings
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.model.DisplayMode
import ai.platon.pulsar.common.browser.BrowserProfileMode
import ai.platon.pulsar.common.browser.BrowserType
import ai.platon.pulsar.common.browser.InteractLevel
import ai.platon.pulsar.common.config.CapabilityTypes.*
import ai.platon.pulsar.common.config.MutableConfig
import ai.platon.pulsar.core.api.PulsarSettings

/**
 * The [PulsarSettings] class defines a convenient interface to control the behavior of Browser4.
 *
 * For example, to run multiple temporary browsers in headless mode, which is usually used in the spider scenario,
 * you can use the following code:
 *
 * ```kotlin
 * PulsarSettings
 *    .headless()
 *    .maxBrowsers(4)
 *    .maxOpenTabs(12)
 *    .enableUrlBlocking()
 * ```
 *
 * The above code will:
 * 1. Run the browser in headless mode
 * 2. Set the number of privacy contexts to 4
 * 3. Set the max number of open tabs in each browser context to 12
 * 4. Enable url blocking
 *
 * If you want to run your system's default browser in GUI mode, and interact with the webpage, you can use the
 * following code:
 *
 * ```kotlin
 * PulsarSettings.withSystemDefaultBrowser().withGUI().withSPA()
 * ```
 *
 * The above code will:
 * 1. Use the system's default browser
 * 2. Run the browser in GUI mode
 * 3. Set the system to work with single page application
 * */
data class PulsarSettings(
    val spa: Boolean? = null,
    val displayMode: DisplayMode? = null,
    val maxBrowsers: Int? = null,
    val maxOpenTabs: Int? = null,
    val interactSettings: InteractSettings? = null,
    val profileMode: BrowserProfileMode? = null,
    val label: String? = null,
) {
    /**
     * Applies these settings to JVM-wide system properties.
     * */
    fun overrideSystemProperties() {
        overrideConfigurationInternal(null)
    }

    /**
     * Applies these settings to [conf].
     *
     * Explicit fields take precedence over the [profileMode] preset: the profile preset is applied
     * first (it may set max contexts, max open tabs and SPA), then every non-null field in this
     * data class overrides those preset values. Null fields leave [conf] untouched.
     * */
    fun overrideConfiguration(conf: MutableConfig) {
        overrideConfigurationInternal(conf)
    }

    private fun overrideConfigurationInternal(conf: MutableConfig? = null) {
        profileMode?.let { withBrowserContextMode(profileMode, conf) }
        when(displayMode) {
            DisplayMode.HEADLESS -> headless(conf)
            DisplayMode.GUI -> headed(conf)
            DisplayMode.SUPERVISED -> supervised(conf)
            else -> {}
        }
        maxBrowsers?.let { maxBrowserContexts(maxBrowsers, conf) }
        maxOpenTabs?.let { maxOpenTabs(maxOpenTabs, conf) }
        spa?.let { withSPA(it, conf) }
        interactSettings?.let { withInteractSettings(interactSettings, conf) }
    }

    /**
     * Fluent configuration helpers.
     *
     * Every helper accepts an optional [MutableConfig] `conf`:
     * * `conf == null` writes JVM-wide system properties (global override).
     * * `conf != null` writes only that config layer without mutating system properties.
     *
     * Unknown enum names are rejected or ignored, never silently coerced into a different mode.
     * */
    companion object {

        /**
         * Parses capabilities into settings. Unspecified or invalid capabilities stay `null` so
         * that [overrideConfiguration] does not overwrite existing configuration with defaults.
         * */
        fun parse(capabilities: Map<String, Any?>? = null): PulsarSettings {
            val spa: Boolean? = capabilities?.get("spa")?.toString()?.trim()?.toBooleanStrictOrNull()
            val displayMode: DisplayMode? = parseDisplayMode(capabilities)
            val maxBrowsers: Int? = capabilities?.get("maxBrowsers")?.toString()?.trim()?.toIntOrNull()
            val maxOpenTabs: Int? = capabilities?.get("maxOpenTabs")?.toString()?.trim()?.toIntOrNull()
            val interactSettings: InteractSettings? = capabilities?.get("interactSettings")?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { InteractSettings.fromJsonOrNull(it) }
                ?: parseInteractLevel(capabilities)?.let { InteractSettings.create(it) }
            val profileMode = capabilities?.get("profileMode")?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { BrowserProfileMode.fromStringOrNull(it) }
            val label = capabilities?.get("label")?.toString()?.trim()?.takeIf { it.isNotEmpty() }

            return PulsarSettings(
                spa = spa,
                displayMode = displayMode,
                maxBrowsers = maxBrowsers,
                maxOpenTabs = maxOpenTabs,
                interactSettings = interactSettings,
                profileMode = profileMode,
                label = label,
            )
        }

        /**
         * Resolves the display mode from capabilities.
         *
         * Priority:
         * 1. `displayMode` string (e.g. "GUI", "HEADLESS", "SUPERVISED") — takes highest priority.
         * 2. `headed` boolean — true → GUI, false → HEADLESS.
         * 3. Neither set → null (let [BrowserSettings] apply its default).
         */
        private fun parseDisplayMode(capabilities: Map<String, Any?>?): DisplayMode? {
            // 1. Explicit displayMode string takes priority.
            val displayMode = capabilities?.get("displayMode")?.toString()
                ?.let { DisplayMode.fromStringOrNull(it) }
            if (displayMode != null) return displayMode

            // 2. Fall back to the headed boolean flag.
            if (capabilities?.containsKey("headed") == true) {
                val headed = when (val v = capabilities["headed"]) {
                    is Boolean -> v
                    else -> v?.toString()?.toBooleanStrictOrNull() ?: return null
                }
                return if (headed) DisplayMode.GUI else DisplayMode.HEADLESS
            }

            // 3. Neither key is present — let BrowserSettings apply its default.
            return null
        }

        private fun parseInteractLevel(capabilities: Map<String, Any?>?): InteractLevel? {
            val rawInteractLevel = sequenceOf("interactLevel", "interact-level")
                .mapNotNull { capabilities?.get(it)?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                .firstOrNull()
                ?: return null

            val normalizedInteractLevel = normalizeInteractLevelAlias(rawInteractLevel)

            return sequenceOf(normalizedInteractLevel, rawInteractLevel)
                .distinct()
                .firstNotNullOfOrNull { InteractLevel.fromOrNull(it) }
        }

        private fun normalizeInteractLevelAlias(value: String): String {
            return value.trim().uppercase().replace('-', '_').replace(' ', '_')
        }

        @JvmStatic
        @JvmOverloads
        fun withBrowserContextMode(browserProfileMode: BrowserProfileMode, conf: MutableConfig? = null): Companion =
            withBrowserContextMode(browserProfileMode, BrowserType.DEFAULT, conf)

        @JvmStatic
        @JvmOverloads
        fun withBrowserContextMode(browserProfileMode: BrowserProfileMode, browserType: BrowserType, conf: MutableConfig? = null): Companion {
            BrowserSettings.withBrowserContextMode(browserProfileMode, browserType, conf)
            return PulsarSettings
        }

        @JvmStatic
        @JvmOverloads
        fun withBrowser(browserType: BrowserType, conf: MutableConfig? = null): Companion {
            BrowserSettings.withBrowser(browserType, conf)
            return PulsarSettings
        }

        /**
         * Use the system's default Chrome browser, so Browser4 visits websites just like you do.
         * Any change to the browser will be kept.
         *
         * No longer supported by Chrome since v143.
         * See https://github.com/platonai/Browser4/issues/162
         * */
        @JvmStatic
        @JvmOverloads
        fun withSystemDefaultBrowser(conf: MutableConfig? = null) = withBrowserContextMode(BrowserProfileMode.SYSTEM_DEFAULT, BrowserType.DEFAULT, conf)

        /**
         * Use the system's default browser with the given type, so Browser4 visits websites just like you do.
         * Any change to the browser will be kept.
         *
         * No longer supported by Chrome since v143.
         * See https://github.com/platonai/Browser4/issues/162
         * */
        @JvmStatic
        @JvmOverloads
        fun withSystemDefaultBrowser(browserType: BrowserType, conf: MutableConfig? = null): Companion {
            return withBrowserContextMode(BrowserProfileMode.SYSTEM_DEFAULT, browserType, conf)
        }

        /**
         * Use the default browser which has an isolated profile and user data directory.
         * Any modifications made to the browser will be preserved, including the cookies, history, etc.
         * */
        @JvmStatic
        @JvmOverloads
        fun withDefaultBrowser(conf: MutableConfig? = null) = withBrowserContextMode(BrowserProfileMode.DEFAULT, BrowserType.DEFAULT, conf)

        /**
         * Use the default browser which has an isolated profile and user data directory.
         * Any modifications made to the browser will be preserved, including the cookies, history, etc.
         *
         *
         * */
        @JvmStatic
        @JvmOverloads
        fun withDefaultBrowser(browserType: BrowserType, conf: MutableConfig? = null): Companion {
            return withBrowserContextMode(BrowserProfileMode.DEFAULT, browserType, conf)
        }

        /**
         * Use Google Chrome with the prototype environment.
         * Any modifications made to the browser will be preserved.
         * Sequential and temporary browsers will inherit the environment from the prototype browser.
         */
        @JvmStatic
        @JvmOverloads
        fun withPrototypeBrowser(conf: MutableConfig? = null) = withBrowserContextMode(BrowserProfileMode.PROTOTYPE, BrowserType.DEFAULT, conf)

        /**
         * Use the specified browser with the prototype environment.
         * Any modifications made to the browser will be preserved.
         * Sequential and temporary browsers will inherit the environment from the prototype browser.
         * */
        @JvmStatic
        @JvmOverloads
        fun withPrototypeBrowser(browserType: BrowserType, conf: MutableConfig? = null): Companion {
            return withBrowserContextMode(BrowserProfileMode.PROTOTYPE, browserType, conf)
        }

        /**
         * Use sequential browsers that inherits the prototype browser’s environment.
         * The sequential browsers are permanent unless the context directories are deleted manually.
         *
         * @return the PulsarSettings itself
         * */
        @JvmStatic
        @JvmOverloads
        fun withSequentialBrowsers(conf: MutableConfig? = null): Companion {
            return withSequentialBrowsers(BrowserType.DEFAULT, 10, conf)
        }

        /**
         * Use sequential browsers that inherits the prototype browser’s environment.
         * The sequential browsers are permanent unless the context directories are deleted manually.
         *
         *
         *
         * @return the PulsarSettings itself
         * */
        @JvmStatic
        @JvmOverloads
        fun withSequentialBrowsers(browserType: BrowserType, conf: MutableConfig? = null): Companion {
            return withSequentialBrowsers(browserType, 10, conf)
        }

        /**
         * Use sequential browsers that inherits from the prototype browser’s environment. The sequential browsers are
         * permanent unless the context directories are deleted manually.
         *
         * @param maxAgents The maximum number of sequential browser profiles, the active privacy contexts is chosen from them.
         * @return the PulsarSettings itself
         * */
        @JvmStatic
        @JvmOverloads
        fun withSequentialBrowsers(browserType: BrowserType, maxAgents: Int, conf: MutableConfig? = null): Companion {
            BrowserSettings.withSequentialBrowsers(browserType, maxAgents, conf)
            return PulsarSettings
        }

        /**
         * Use a temporary browser that inherits from the prototype browser’s environment. The temporary browser
         * will not be used again after it is shut down.
         * */
        @JvmStatic
        @JvmOverloads
        fun withTemporaryBrowser(conf: MutableConfig? = null): Companion {
            return withBrowserContextMode(BrowserProfileMode.TEMPORARY, BrowserType.DEFAULT, conf)
        }

        /**
         * Use a temporary browser that inherits from the prototype browser’s environment. The temporary browser
         * will not be used again after it is shut down.
         * */
        @JvmStatic
        @JvmOverloads
        fun withTemporaryBrowser(browserType: BrowserType, conf: MutableConfig? = null) =
            withBrowserContextMode(BrowserProfileMode.TEMPORARY, browserType, conf)

        /**
         * Launch the browser in GUI mode.
         * */
        @JvmStatic
        @JvmOverloads
        fun withGUI(conf: MutableConfig? = null): Companion {
            BrowserSettings.withGUI(conf)
            return PulsarSettings
        }

        /**
         * Launch the browser in GUI mode.
         * */
        @JvmStatic
        @JvmOverloads
        fun headed(conf: MutableConfig? = null) = withGUI(conf)

        /**
         * Launch the browser in headless mode.
         * */
        @JvmStatic
        @JvmOverloads
        fun headless(conf: MutableConfig? = null): Companion {
            BrowserSettings.headless(conf)
            return PulsarSettings
        }

        /**
         * Launch the browser in supervised mode.
         * */
        @JvmStatic
        @JvmOverloads
        fun supervised(conf: MutableConfig? = null): Companion {
            BrowserSettings.supervised(conf)
            return PulsarSettings
        }

        /**
         * Set the max number of agents
         * */
        @JvmStatic
        @JvmOverloads
        fun maxBrowserContexts(n: Int, conf: MutableConfig? = null): Companion {
            BrowserSettings.maxBrowserContexts(n, conf)
            return PulsarSettings
        }

        /**
         * Set the max number to open tabs in each browser context
         * */
        @JvmStatic
        @JvmOverloads
        fun maxOpenTabs(n: Int, conf: MutableConfig? = null): Companion {
            BrowserSettings.maxOpenTabs(n, conf)
            return PulsarSettings
        }

        /**
         * Tell the system to work with single page application.
         * To collect SPA data, the execution needs to have no timeout limit.
         * */
        @JvmStatic
        @JvmOverloads
        fun withSPA(conf: MutableConfig? = null) = withSinglePageApplication(conf)

        /**
         * Enable or explicitly disable single page application mode.
         * */
        @JvmStatic
        @JvmOverloads
        fun withSPA(enabled: Boolean, conf: MutableConfig? = null): Companion {
            BrowserSettings.withSPA(enabled, conf)
            return PulsarSettings
        }

        /**
         * Tell the system to work with single page application.
         * To collect SPA data, the execution needs to have no timeout limit.
         * */
        @JvmStatic
        @JvmOverloads
        fun withSinglePageApplication(conf: MutableConfig? = null): Companion {
            BrowserSettings.withSPA(conf)
            return PulsarSettings
        }

        /**
         * Disable single page application mode explicitly.
         * */
        @JvmStatic
        @JvmOverloads
        fun disableSPA(conf: MutableConfig? = null): Companion {
            BrowserSettings.disableSPA(conf)
            return PulsarSettings
        }

        /**
         * Defines the level of interaction with a webpage during crawling.
         *
         * Higher levels involve more interaction (e.g., scrolling, clicking),
         * which may improve content extraction quality at the cost of speed.
         * */
        @JvmStatic
        @JvmOverloads
        fun withInteractLevel(level: InteractLevel, conf: MutableConfig? = null): Companion {
            val settings = InteractSettings.create(level)
            BrowserSettings.withInteractSettings(settings, conf)
            return PulsarSettings
        }

        /**
         * Use the specified interact settings to interact with webpages.
         * */
        @JvmStatic
        @JvmOverloads
        fun withInteractSettings(settings: InteractSettings, conf: MutableConfig? = null): Companion {
            BrowserSettings.withInteractSettings(settings, conf)
            return PulsarSettings
        }

        @JvmStatic
        @JvmOverloads
        fun withDOMSettlePolicy(domSettlePolicy: DomSettlePolicy, conf: MutableConfig? = null): Companion {
            val settings = InteractSettings.DEFAULT.copy(domSettlePolicy = domSettlePolicy)
            BrowserSettings.withInteractSettings(settings, conf)
            return PulsarSettings
        }

        /**
         * Sets the Large Language Model (LLM) provider for the Browser4 settings.
         *
         * This function allows specifying the LLM provider to be used. The provider must be a non-null string.
         *
         * Supported LLM providers include:
         * * <a href='https://www.volcengine.com/docs/82379/1399008'>Volcengine API</a>
         * * <a href='https://api-docs.deepseek.com/'>DeepSeek API</a>
         *
         * For example, you can use the following code to set the LLM provider:
         * ```kotlin
         * // use volcengine as the LLM provider
         * PulsarSettings.withLLM("volcengine", "ep-20250218132011-2scs8", apiKey)
         * ```
         *
         * @param provider The name of the LLM provider to be used. Must not be null.
         * @return The current instance of [PulsarSettings] to allow method chaining.
         * @throws IllegalArgumentException If the provided `provider` is null.
         */
        @JvmStatic
        @JvmOverloads
        fun withLLM(provider: String, name: String, apiKey: String, conf: MutableConfig? = null): Companion {
            withLLMProvider(provider, conf)
            withLLMName(name, conf)
            withLLMAPIKey(apiKey, conf)
            return PulsarSettings
        }

        /**
         * Sets the Large Language Model (LLM) provider for the Browser4 settings.
         *
         * This function allows specifying the LLM provider to be used. The provider must be a non-null string.
         *
         * Supported LLM providers include:
         * * <a href='https://www.volcengine.com/docs/82379/1399008'>Volcengine API</a>
         * * <a href='https://api-docs.deepseek.com/'>DeepSeek API</a>
         *
         * For example, you can use the following code to set the LLM provider:
         * ```kotlin
         * PulsarSettings
         *     .withLLMProvider("volcengine") // use volcengine as the LLM provider
         *     .withLLMName("ep-20250218132011-2scs8") // the LLM name, you should change it to your own
         *     .withLLMAPIKey(apiKey) // the LLM api key, you should change it to your own
         * ```
         *
         * @param provider The name of the LLM provider to be used. Must not be null.
         * @return The current instance of [PulsarSettings] to allow method chaining.
         * @throws IllegalArgumentException If the provided `provider` is null.
         */
        @JvmStatic
        @JvmOverloads
        fun withLLMProvider(provider: String?, conf: MutableConfig? = null): Companion {
            requireNotNull(provider) { "$LLM_PROVIDER NOT set" }
            if (conf == null) {
                System.setProperty(LLM_PROVIDER, provider)
            } else {
                conf[LLM_PROVIDER] = provider
            }
            return PulsarSettings
        }

        /**
         * Sets the Large Language Model (LLM) name for the Browser4 settings.
         *
         * Supported LLM providers include:
         * * <a href='https://www.volcengine.com/docs/82379/1399008'>Volcengine API</a>
         * * <a href='https://api-docs.deepseek.com/'>DeepSeek API</a>
         *
         * For example, you can use the following code to set the LLM provider:
         * ```kotlin
         * PulsarSettings
         *     .withLLMProvider("volcengine") // use volcengine as the LLM provider
         *     .withLLMName("ep-20250218132011-2scs8") // the LLM name, you should change it to your own
         *     .withLLMAPIKey(apiKey) // the LLM api key, you should change it to your own
         * ```
         *
         * @param name The name of the Large Language Model (LLM) to be set. This parameter cannot be null.
         * @return The current instance of [PulsarSettings] to allow for method chaining.
         * @throws IllegalArgumentException If the provided name is null.
         */
        @JvmStatic
        @JvmOverloads
        fun withLLMName(name: String?, conf: MutableConfig? = null): Companion {
            requireNotNull(name) { "$LLM_NAME NOT set" }
            if (conf == null) {
                System.setProperty(LLM_NAME, name)
            } else {
                conf[LLM_NAME] = name
            }
            return PulsarSettings
        }

        /**
         * Sets the Large Language Model (LLM) API key for the Browser4 settings.
         *
         * Supported LLM providers include:
         * * <a href='https://www.volcengine.com/docs/82379/1399008'>Volcengine API</a>
         * * <a href='https://api-docs.deepseek.com/'>DeepSeek API</a>
         *
         * For example, you can use the following code to set the LLM provider:
         * ```kotlin
         * PulsarSettings
         *     .withLLMProvider("volcengine") // use volcengine as the LLM provider
         *     .withLLMName("ep-20250218132011-2scs8") // the LLM name, you should change it to your own
         *     .withLLMAPIKey(apiKey) // the LLM api key, you should change it to your own
         * ```
         *
         * @param key The API key to be set. This parameter cannot be null, as the LLM service requires a valid API key.
         * @return The current instance of [PulsarSettings] to allow for method chaining.
         * @throws IllegalArgumentException If the provided API key is null, indicating that a valid key is required.
         */
        @JvmStatic
        @JvmOverloads
        fun withLLMAPIKey(key: String?, conf: MutableConfig? = null): Companion {
            requireNotNull(key) { "$LLM_API_KEY not set" }
            if (conf == null) {
                System.setProperty(LLM_API_KEY, key)
            } else {
                conf[LLM_API_KEY] = key
            }
            return PulsarSettings
        }
    }
}
