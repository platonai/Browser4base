package ai.platon.pulsar.chrome.compat.patch

/**
 * A patch provider packaged through `META-INF/services`, exactly like a real engine plugin does.
 *
 * It exists so the unit tests exercise the `ServiceLoader` path — the one a plugin jar relies on —
 * instead of only programmatic registration.
 */
class ServiceLoadedCdpPatchProvider : CdpPatchProvider {
    override val engineId: String = "serviceloaded"

    override fun createPatch(): CdpPatch = object : CdpPatch {
        override val commandPatch: CdpCommandPatch = CdpCommandPatch { it.replace("raw", "patched") }
    }
}
