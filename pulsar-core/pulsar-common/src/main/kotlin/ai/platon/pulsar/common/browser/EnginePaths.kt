package ai.platon.pulsar.common.browser

/**
 * The dependency-free view of a browser engine's directory layout.
 *
 * This object is intentionally declared in `pulsar-common` so that the path helpers
 * ([ai.platon.pulsar.common.AppPaths], [BrowserFiles]) never depend on `pulsar-browser`.
 * The browser engine SPI (issue #19, `BrowserEngineProvider`) exposes an instance of this
 * type and generic code only ever sees the segments it contains — never a product name.
 *
 * @property engineId A stable, lower-case, path-safe engine id, e.g. `chrome`, `moli`.
 * @property profileDirName The directory segment for browser data roots
 * (default/prototype), e.g. `chrome`.
 * @property sequentialDirName The directory segment for sequential/group contexts.
 * Chromium keeps the legacy upper-case `PULSAR_CHROME` so existing paths do not move.
 */
data class EnginePaths(
    val engineId: String,
    val profileDirName: String,
    val sequentialDirName: String,
) {
    init {
        require(engineId.isNotBlank()) { "The engine id must not be blank" }
        requireLegalSegment(profileDirName, "profileDirName")
        requireLegalSegment(sequentialDirName, "sequentialDirName")
    }

    companion object {
        /**
         * The historical Chromium layout. Kept here as a constant — and nowhere else — so that
         * legacy aliases in `pulsar-common` stay byte-for-byte compatible while every other
         * engine is resolved through the registry.
         */
        @JvmStatic
        fun chromium() = EnginePaths(
            engineId = "chrome",
            profileDirName = "chrome",
            sequentialDirName = BrowserType.PULSAR_CHROME.name,
        )

        /**
         * Normalize and validate an engine id so it can be used as a directory segment.
         *
         * This is the single place that decides which engine ids are legal, shared by the
         * registry, `ProfilePaths` and the path helpers, so an id accepted by one is accepted by
         * all of them.
         *
         * @throws IllegalArgumentException when [engineId] is blank or not a plain path segment.
         */
        @JvmStatic
        fun normalizeEngineId(engineId: String): String {
            val id = engineId.trim().lowercase()
            requireLegalSegment(id, "engineId")
            return id
        }

        /**
         * The layout of an engine that is known by id only: every directory segment is the
         * normalized engine id itself.
         */
        @JvmStatic
        fun ofEngineId(engineId: String): EnginePaths {
            val id = normalizeEngineId(engineId)
            return EnginePaths(id, id, id)
        }

        private fun requireLegalSegment(segment: String, name: String) {
            require(segment.isNotBlank()) { "The engine '$name' must not be blank" }
            require(segment != "." && segment != "..") {
                "The engine '$name' must be a plain path segment, got '$segment'"
            }
            require(segment.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }) {
                "The engine '$name' must be a plain path segment, got '$segment'"
            }
        }
    }
}
