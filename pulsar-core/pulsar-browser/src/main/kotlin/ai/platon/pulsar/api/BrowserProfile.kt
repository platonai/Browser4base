package ai.platon.pulsar.api

import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.model.ProfilePaths
import ai.platon.pulsar.common.browser.BrowserProfileMode
import ai.platon.pulsar.common.browser.BrowserType
import ai.platon.pulsar.common.browser.EnginePaths
import ai.platon.pulsar.common.browser.fingerprint.Fingerprint
import ai.platon.pulsar.common.browser.fingerprint.FingerprintLoader
import ai.platon.pulsar.common.config.CapabilityTypes.BROWSER_CONTEXT_NUMBER
import ai.platon.pulsar.common.config.CapabilityTypes.PRIVACY_AGENT_GENERATOR_CLASS
import ai.platon.pulsar.common.getLogger
import ai.platon.pulsar.common.logging.ThrottlingLogger
import java.nio.file.Path

/**
 * A browser profile defines a unique agent to visit websites.
 *
 * Page visits through different browser profiles should not be detected
 * as the same person, even if the visits are from the same host.
 * */
data class BrowserProfile(
    val contextDir: Path,
    var fingerprint: Fingerprint
) : Comparable<BrowserProfile> {
    val id = ProfileId(contextDir, fingerprint.browserType)
    val ident get() = id.ident
    val display get() = id.display
    val browserType get() = fingerprint.browserType
    val isSystemDefault get() = id.isSystemDefault
    val isDefault get() = id.isDefault
    val isPrototype get() = id.isPrototype
    val isGroup get() = id.isGroup
    val isTemporary get() = id.isTemporary
    val isPermanent get() = id.isPermanent
    val isExternal get() = id.isExternal

    constructor(contextDir: Path) : this(contextDir, BrowserType.PULSAR_CHROME)

    constructor(contextDir: Path, browserType: BrowserType) : this(contextDir, Fingerprint(browserType))

    /**
     * The BrowserProfile equality.
     * Note: do not use the default equality function
     * */
    override fun equals(other: Any?) = other is BrowserProfile && other.id == this.id

    override fun hashCode() = id.hashCode()

    override fun compareTo(other: BrowserProfile) = id.compareTo(other.id)

//    override fun toString() = /** AUTO GENERATED **/

    companion object {
        private val logger = getLogger(this)
        private val throttlingLogger = ThrottlingLogger(logger)

        /**
         * The random browser profile opens browser with a random data dir.
         *
         * Deprecated: this property allocates a fresh random profile on every access
         * (and re-configures the runtime profile mode as a side effect). Call the
         * explicit factory [createRandomTemp] instead, so each allocation is visible.
         * */
        @Deprecated(
            "BrowserProfile.RANDOM_TEMP allocates a new random profile on every access. " +
                "Call the explicit factory BrowserProfile.createRandomTemp() instead.",
            ReplaceWith("BrowserProfile.createRandomTemp()")
        )
        val RANDOM_TEMP get() = createRandomTemp()

        fun create(contextDir: Path) = create(BrowserType.PULSAR_CHROME, contextDir)

        fun create(browserType: BrowserType, contextDir: Path): BrowserProfile {
            val fingerprint: Fingerprint = FingerprintLoader(browserType, contextDir).loadOrGenerateFingerprint()
            return BrowserProfile(contextDir, fingerprint)
        }

        fun createSystemDefault(): BrowserProfile {
            return createSystemDefault(BrowserType.DEFAULT)
        }

        fun createSystemDefault(browserType: BrowserType): BrowserProfile {
            throttlingLogger.info("You are creating a SYSTEM_DEFAULT browser context, force set max browser number to be 1")
            throttlingLogger.info("Chrome DevTools remote debugging requires a non-default data directory. Specify this using --user-data-dir.")

            BrowserSettings.withBrowserContextMode(BrowserProfileMode.SYSTEM_DEFAULT, browserType)
            require(System.getProperty(BROWSER_CONTEXT_NUMBER).toIntOrNull() == 1)
            require(System.getProperty(PRIVACY_AGENT_GENERATOR_CLASS).contains("SystemDefaultBrowserProfileGenerator"))
            return create(browserType, ProfilePaths.SYSTEM_DEFAULT_BROWSER_CONTEXT_DIR_PLACEHOLDER)
        }

        fun createDefault(): BrowserProfile {
            return createDefault(BrowserType.DEFAULT)
        }

        fun createDefault(browserType: BrowserType): BrowserProfile {
            throttlingLogger.info("You are creating a DEFAULT browser context, force set max browser number to 1")

            BrowserSettings.withBrowserContextMode(BrowserProfileMode.DEFAULT, browserType)
            require(System.getProperty(BROWSER_CONTEXT_NUMBER).toIntOrNull() == 1)
            require(System.getProperty(PRIVACY_AGENT_GENERATOR_CLASS).contains("DefaultBrowserProfileGenerator"))
            return create(browserType, ProfilePaths.DEFAULT_CONTEXT_DIR)
        }

        fun createPrototype(): BrowserProfile {
            return createPrototype(BrowserType.DEFAULT)
        }

        fun createPrototype(browserType: BrowserType): BrowserProfile {
            throttlingLogger.info("You are creating a PROTOTYPE browser context, force set max browser number to be 1")

            BrowserSettings.withBrowserContextMode(BrowserProfileMode.PROTOTYPE, browserType)
            require(System.getProperty(BROWSER_CONTEXT_NUMBER).toIntOrNull() == 1)
            require(System.getProperty(PRIVACY_AGENT_GENERATOR_CLASS).contains("PrototypeBrowserProfileGenerator"))
            return create(browserType, ProfilePaths.PROTOTYPE_CONTEXT_DIR)
        }

        fun createNextSequential() = createNextSequential(BrowserType.PULSAR_CHROME)

        fun createNextSequential(browserType: BrowserType): BrowserProfile {
            BrowserSettings.withBrowserContextMode(BrowserProfileMode.SEQUENTIAL, browserType)
            return create(browserType, ProfilePaths.NEXT_SEQUENTIAL_CONTEXT_DIR)
        }

        fun createRandomTemp() = createRandomTemp(BrowserType.PULSAR_CHROME)

        fun createRandomTemp(browserType: BrowserType): BrowserProfile {
            BrowserSettings.withBrowserContextMode(BrowserProfileMode.TEMPORARY, browserType)
            return create(browserType, ProfilePaths.createRandom(browserType))
        }

        /**
         * Create the default profile of an engine: `browser/<engine>/default`.
         * Chromium yields the historical `browser/chrome/default`.
         */
        fun createDefault(browserType: BrowserType, engine: EnginePaths): BrowserProfile {
            BrowserSettings.withBrowserContextMode(BrowserProfileMode.DEFAULT, browserType)
            return create(browserType, ProfilePaths.defaultContextDir(engine))
        }

        /**
         * Create the prototype profile of an engine: `browser/<engine>/prototype`.
         */
        fun createPrototype(browserType: BrowserType, engine: EnginePaths): BrowserProfile {
            BrowserSettings.withBrowserContextMode(BrowserProfileMode.PROTOTYPE, browserType)
            return create(browserType, ProfilePaths.prototypeContextDir(engine))
        }

        /**
         * Allocate the next sequential profile of an engine:
         * `context/groups/<g>/<sequentialDirName>/cx.NNN`.
         */
        fun createNextSequential(browserType: BrowserType, engine: EnginePaths): BrowserProfile {
            BrowserSettings.withBrowserContextMode(BrowserProfileMode.SEQUENTIAL, browserType)
            return create(browserType, ProfilePaths.createNextSequential(Fingerprint(browserType), engine))
        }

        /**
         * Allocate a random temporary profile of an engine.
         */
        fun createRandomTemp(browserType: BrowserType, engine: EnginePaths): BrowserProfile {
            BrowserSettings.withBrowserContextMode(BrowserProfileMode.TEMPORARY, browserType)
            return create(browserType, ProfilePaths.createRandom(browserType, engine))
        }
    }
}
