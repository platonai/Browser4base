package ai.platon.pulsar.api.engine

import ai.platon.pulsar.api.BrowserLauncher
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.model.CdpEndpoint
import ai.platon.pulsar.api.model.CdpTransportMode
import ai.platon.pulsar.chrome.ChromeService
import ai.platon.pulsar.common.browser.BrowserType
import ai.platon.pulsar.common.browser.EnginePaths
import ai.platon.pulsar.common.config.ImmutableConfig

/**
 * The SPI that makes the browser layer engine-agnostic (issue #19).
 *
 * An engine module registers an implementation through
 * `META-INF/services/ai.platon.pulsar.api.engine.BrowserEngineProvider`, a programmatic
 * [BrowserEngineRegistry.register] call, or a Spring bean. Generic code then only receives an
 * engine descriptor or an engine id — it never checks for a product name.
 *
 * Chromium is the built-in provider and reproduces the historical layout:
 * `browser/chrome/{default,prototype}` and `context/groups/<g>/PULSAR_CHROME/cx.NNN`.
 */
interface BrowserEngineProvider {
    /** Stable, lower-case, path-safe engine id, e.g. `chrome`, `moli`, `lightpanda`. */
    val engineId: String

    /** Behavioral family used by the existing driver code. */
    val browserType: BrowserType

    /** Directory segment for browser data roots (default/prototype). Chromium: `chrome`. */
    val profileDirName: String

    /** Directory segment for sequential/group contexts. Chromium: `PULSAR_CHROME`. */
    val sequentialDirName: String

    /** The dependency-free view consumed by `AppPaths` / `BrowserFiles` / `ProfilePaths`. */
    val enginePaths: EnginePaths
        get() = EnginePaths(engineId, profileDirName, sequentialDirName)

    /**
     * The engine's default CDP transport (issue #20). Used only when the user does not set
     * `browser.cdp.transport` and no provider default applies.
     */
    val defaultCdpTransport: CdpTransportMode
        get() = CdpTransportMode.HTTP

    /** Create the launcher for this engine, or `null` if the engine is attach-only. */
    fun createLauncher(conf: ImmutableConfig, settings: BrowserSettings): BrowserLauncher?

    /** Create a browser service for an endpoint, or `null` if the endpoint is unsupported. */
    fun createBrowserService(endpoint: CdpEndpoint, settings: BrowserSettings): ChromeService?
}
