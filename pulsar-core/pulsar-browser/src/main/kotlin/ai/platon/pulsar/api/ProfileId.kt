package ai.platon.pulsar.api

import ai.platon.pulsar.api.engine.ChromiumEngineProvider
import ai.platon.pulsar.api.model.ProfilePaths
import ai.platon.pulsar.common.browser.BrowserType
import java.nio.file.Path

data class ProfileId(
    val contextDir: Path,
    val browserType: BrowserType,
    /**
     * Metadata only: the engine that owns this profile, used for display and diagnostics.
     * It never participates in equality, hash code or ordering — two profiles with different
     * paths must not compare equal just because one field is `chrome`.
     */
    val engineId: String = ChromiumEngineProvider.ENGINE_ID,
    /**
     * The profile role, inferred from the path shape when not supplied explicitly.
     * Lifecycle flags below are kind-based, so an engine-named `browser/<engine>/default`
     * is permanent exactly like the Chromium default.
     */
    val kind: ProfileKind = ProfileKind.infer(contextDir),
) : Comparable<ProfileId> {

    val ident = contextDir.last().toString()

    val display = when {
        isExternal -> ident.substringAfter(ProfilePaths.CONTEXT_DIR_PREFIX)
        isSystemDefault -> "system.default"
        isDefault -> "default"
        isPrototype -> "prototype"
        ident.length <= 5 -> ident
        else -> ident.substringAfter(ProfilePaths.CONTEXT_DIR_PREFIX)
    }

    /**
     * If true, the browser profile belongs to an externally-attached browser (CDP attach,
     * Chrome extension relay, etc.). The context dir of such a profile is purely virtual:
     * it is never created on disk and it must never be passed to a browser launcher — the
     * physical browser owns its own user data dir on its own machine.
     * */
    val isExternal get() = kind == ProfileKind.EXTERNAL

    /**
     * If true, the browser profile opens browser just like a real user does every day.
     * */
    val isSystemDefault get() = kind == ProfileKind.SYSTEM_DEFAULT

    /**
     * If true, the browser profile opens browser with the default data dir, the default data dir will not be removed
     * after the browser closes.
     * */
    val isDefault get() = kind == ProfileKind.DEFAULT

    /**
     * If true, the browser profile opens browser with the prototype data dir.
     * Every change to the browser will be kept in the prototype data dir, and every temporary browser profile
     * uses a copy of the prototype data dir.
     * */
    val isPrototype get() = kind == ProfileKind.PROTOTYPE

    /**
     * If true, the browser profile opens browser with one of a set of pre-created data dirs, the pre-created data dirs will
     * not be removed after the browser closes.
     * */
    val isGroup get() = kind == ProfileKind.SEQUENTIAL

    /**
     * Check if this browser is permanent.
     *
     * If a browser is temporary:
     * - it will be closed when the browser is idle
     * - the user data will be deleted after the browser is closed
     * */
    val isTemporary get() = kind == ProfileKind.TEMPORARY

    /**
     * Check if this browser is permanent.
     *
     * If a browser is permanent:
     * - it will not be closed when the browser is idle
     * - the user data will be kept after the browser is closed
     * */
    val isPermanent get() = kind == ProfileKind.SYSTEM_DEFAULT
        || kind == ProfileKind.DEFAULT
        || kind == ProfileKind.PROTOTYPE

    /**
     * The BrowserProfile equality.
     * Note: do not use the default equality function
     * */
    override fun equals(other: Any?): Boolean {
        if (this === other) {
            return true
        }

        return other is ProfileId
                && other.contextDir == contextDir
                && other.browserType.name == browserType.name
    }

    override fun hashCode(): Int {
        return 31 * contextDir.hashCode() + browserType.name.hashCode()
    }

    override fun compareTo(other: ProfileId): Int {
        val b = contextDir.compareTo(other.contextDir)
        if (b != 0) {
            return b
        }

        return browserType.name.compareTo(other.browserType.name)
    }
}

