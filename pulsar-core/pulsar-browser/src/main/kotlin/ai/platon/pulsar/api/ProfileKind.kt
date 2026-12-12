package ai.platon.pulsar.api

import ai.platon.pulsar.api.model.ProfilePaths
import ai.platon.pulsar.common.AppPaths
import java.nio.file.Path

/**
 * The role of a browser context directory (issue #19).
 *
 * Lifecycle decisions used to be expressed as path equality with a single Chrome constant
 * (`contextDir == DEFAULT_CONTEXT_DIR`). That made every non-Chromium engine-named directory
 * look like a custom/temporary profile. A [ProfileKind] replaces path equality with an explicit
 * classification inferred from the documented path shapes, so `browser/moli/default` is a
 * default profile exactly like `browser/chrome/default`.
 */
enum class ProfileKind {
    /** The user's real daily browser; no data dir is specified. */
    SYSTEM_DEFAULT,

    /** A permanent, isolated default context (`browser/<engine>/default`). */
    DEFAULT,

    /** The prototype context every temporary profile is copied from. */
    PROTOTYPE,

    /** A context from the pre-created group pool (`context/groups/<g>/<engine>/cx.NNN`). */
    SEQUENTIAL,

    /** A disposable temporary context (`context/tmp/...`). */
    TEMPORARY,

    /** A virtual context of an externally-attached browser (`context/external/...`). */
    EXTERNAL,

    /** Anything else. */
    CUSTOM;

    companion object {
        /**
         * Classify a context directory from its shape.
         *
         * The inference deliberately depends on prefixes and on the engine-agnostic browser
         * root (`browser/<any-engine>/{default,prototype}`), never on a product name.
         */
        @JvmStatic
        fun infer(contextDir: Path): ProfileKind {
            if (contextDir.startsWith(ProfilePaths.EXTERNAL_CONTEXT_DIR)) {
                return EXTERNAL
            }
            if (contextDir == AppPaths.SYSTEM_DEFAULT_BROWSER_CONTEXT_DIR_PLACEHOLDER) {
                return SYSTEM_DEFAULT
            }
            if (contextDir.startsWith(AppPaths.CONTEXT_TMP_DIR)) {
                return TEMPORARY
            }
            if (contextDir.startsWith(AppPaths.CONTEXT_GROUP_BASE_DIR)) {
                return SEQUENTIAL
            }

            // `browser/<engine>/default` and `browser/<engine>/prototype`: the browser root is
            // the parent of the engine segment, so the engine name is never compared.
            val browserRoot = contextDir.parent?.parent
            if (browserRoot == AppPaths.BROWSER_DATA_DIR) {
                when (contextDir.fileName?.toString()) {
                    "default" -> return DEFAULT
                    "prototype" -> return PROTOTYPE
                }
            }

            return CUSTOM
        }
    }
}
