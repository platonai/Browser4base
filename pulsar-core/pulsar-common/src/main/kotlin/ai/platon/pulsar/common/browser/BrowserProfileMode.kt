package ai.platon.pulsar.common.browser

enum class BrowserProfileMode {
    DEFAULT,
    SYSTEM_DEFAULT,
    PROTOTYPE,
    SEQUENTIAL,
    TEMPORARY;

    companion object {
        /**
         * Parses a profile mode name case-insensitively, returning `null` when the value is
         * missing or not a known profile mode.
         * */
        @JvmStatic
        fun fromStringOrNull(name: String?): BrowserProfileMode? {
            val trimmed = name?.trim().orEmpty()
            if (trimmed.isEmpty()) {
                return null
            }
            return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
        }

        /**
         * Parses a profile mode name case-insensitively.
         *
         * A missing value falls back to [DEFAULT]. An unknown non-empty value is rejected
         * instead of silently falling back to [DEFAULT].
         * */
        @JvmStatic
        fun fromString(name: String?): BrowserProfileMode {
            val trimmed = name?.trim().orEmpty()
            if (trimmed.isEmpty()) {
                return DEFAULT
            }
            return fromStringOrNull(trimmed)
                ?: throw IllegalArgumentException(
                    "Unknown browser profile mode: '$name', expected one of ${entries.joinToString()}"
                )
        }
    }
}
