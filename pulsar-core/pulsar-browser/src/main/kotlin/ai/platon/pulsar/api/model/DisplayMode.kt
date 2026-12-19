package ai.platon.pulsar.api.model

/**
 * The browser display mode.
 *
 * Three display modes are supported:
 * 1. GUI: open as a normal browser
 * 2. HEADLESS: open in headless mode
 * 3. SUPERVISED: supervised by other programs
 * */
enum class DisplayMode {
    SUPERVISED, GUI, HEADLESS;

    companion object {
        /**
         * Parses a display mode name case-insensitively, returning `null` when the value is
         * missing or not a known display mode.
         * */
        @JvmStatic
        fun fromStringOrNull(name: String?): DisplayMode? {
            val trimmed = name?.trim().orEmpty()
            if (trimmed.isEmpty()) {
                return null
            }
            return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
        }

        /**
         * Parses a display mode name case-insensitively.
         *
         * A missing value falls back to [GUI]. An unknown non-empty value is rejected instead
         * of silently opening a visible GUI browser.
         * */
        @JvmStatic
        fun fromString(name: String?): DisplayMode {
            val trimmed = name?.trim().orEmpty()
            if (trimmed.isEmpty()) {
                return GUI
            }
            return fromStringOrNull(trimmed)
                ?: throw IllegalArgumentException(
                    "Unknown display mode: '$name', expected one of ${entries.joinToString()}"
                )
        }
    }
}
