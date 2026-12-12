package ai.platon.pulsar.chrome.compat.patch

/**
 * The SPI an engine plugin implements to contribute its CDP compatibility patch.
 *
 * Discovery is standard [java.util.ServiceLoader]: the plugin ships
 * `META-INF/services/ai.platon.pulsar.chrome.compat.patch.CdpPatchProvider` naming its
 * implementation. A patch can also be registered programmatically through
 * [CdpPatchRegistry.register] — tests and Spring wiring use that path.
 *
 * An engine without a provider simply has no patch: [CdpPatchRegistry.patchFor] answers
 * [CdpPatch.NONE], transports are not wrapped, and the engine behaves exactly like Chromium on
 * the wire.
 */
interface CdpPatchProvider {
    /** Stable, lower-case engine id this patch belongs to, e.g. `moli`, `lightpanda`. */
    val engineId: String

    /**
     * Build the patch. Called once per registry lifetime and cached, so it may read the engine
     * version or configuration at most once per session; it must not perform blocking I/O on the
     * CDP path.
     */
    fun createPatch(): CdpPatch
}
