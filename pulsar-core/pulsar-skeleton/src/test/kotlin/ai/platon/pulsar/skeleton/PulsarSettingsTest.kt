package ai.platon.pulsar.skeleton

import ai.platon.pulsar.api.InteractSettings
import ai.platon.pulsar.api.model.DisplayMode
import ai.platon.pulsar.common.browser.BrowserProfileMode
import ai.platon.pulsar.common.browser.InteractLevel
import ai.platon.pulsar.common.config.CapabilityTypes
import ai.platon.pulsar.common.config.MutableConfig
import ai.platon.pulsar.common.config.VolatileConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.Duration

class PulsarSettingsTest {
    @Test
    fun parseAcceptsFastestInteractLevelAlias() {
        val settings = PulsarSettings.parse(
            mapOf(
                "interactLevel" to "FASTEST",
            )
        )

        assertEquals(InteractSettings.create(InteractLevel.FASTEST), settings.interactSettings)
    }

    @Test
    fun parseAcceptsKebabCaseInteractLevelCapability() {
        val settings = PulsarSettings.parse(
            mapOf(
                "interact-level" to "FAST",
            )
        )

        assertEquals(InteractSettings.create(InteractLevel.FAST), settings.interactSettings)
    }

    // -- displayMode / headed -------------------------------------------------

    @Test
    fun parseDisplayModeStringHeadless() {
        val settings = PulsarSettings.parse(mapOf("displayMode" to "HEADLESS"))
        assertEquals(DisplayMode.HEADLESS, settings.displayMode)
    }

    @Test
    fun parseDisplayModeStringGUI() {
        val settings = PulsarSettings.parse(mapOf("displayMode" to "GUI"))
        assertEquals(DisplayMode.GUI, settings.displayMode)
    }

    @Test
    fun parseHeadedBooleanTrue() {
        val settings = PulsarSettings.parse(mapOf("headed" to true))
        assertEquals(DisplayMode.GUI, settings.displayMode)
    }

    @Test
    fun parseHeadedBooleanFalse() {
        val settings = PulsarSettings.parse(mapOf("headed" to false))
        assertEquals(DisplayMode.HEADLESS, settings.displayMode)
    }

    @Test
    fun parseHeadedStringTrue() {
        val settings = PulsarSettings.parse(mapOf("headed" to "true"))
        assertEquals(DisplayMode.GUI, settings.displayMode)
    }

    @Test
    fun parseHeadedStringFalse() {
        val settings = PulsarSettings.parse(mapOf("headed" to "false"))
        assertEquals(DisplayMode.HEADLESS, settings.displayMode)
    }

    @Test
    fun parseDisplayModeTakesPriorityOverHeaded() {
        // displayMode string should win even when headed is also set.
        val settings = PulsarSettings.parse(
            mapOf("displayMode" to "HEADLESS", "headed" to true)
        )
        assertEquals(DisplayMode.HEADLESS, settings.displayMode)
    }

    @Test
    fun parseWithoutDisplayModeOrHeadedReturnsNullDisplayMode() {
        val settings = PulsarSettings.parse(mapOf<String, Any>())
        assertNull(settings.displayMode)
    }

    @Test
    fun parseWithNullCapabilitiesReturnsNullDisplayMode() {
        val settings = PulsarSettings.parse(null)
        assertNull(settings.displayMode)
    }

    @Test
    fun parseWithHeadedInvalidStringReturnsNullDisplayMode() {
        // An unparseable value for "headed" should not blow up; it falls through.
        val settings = PulsarSettings.parse(mapOf("headed" to "not-a-bool"))
        assertNull(settings.displayMode)
    }

    @Test
    fun parseIgnoresUnknownDisplayMode() {
        val settings = PulsarSettings.parse(mapOf("displayMode" to "HEADLSS"))
        assertNull(settings.displayMode)
    }

    @Test
    fun parseIgnoresUnknownProfileMode() {
        val settings = PulsarSettings.parse(mapOf("profileMode" to "BOGUS"))
        assertNull(settings.profileMode)
    }

    @Test
    fun parseProfileModeAcceptsKnownValue() {
        val settings = PulsarSettings.parse(mapOf("profileMode" to "prototype"))
        assertEquals(BrowserProfileMode.PROTOTYPE, settings.profileMode)
    }

    @Test
    fun parseIgnoresUnknownInteractLevel() {
        val settings = PulsarSettings.parse(mapOf("interactLevel" to "BOGUS"))
        assertNull(settings.interactSettings)
    }

    @Test
    fun parseWithoutInteractCapabilitiesLeavesInteractSettingsNull() {
        assertNull(PulsarSettings.parse(null).interactSettings)
        assertNull(PulsarSettings.parse(mapOf("displayMode" to "HEADLESS")).interactSettings)
    }

    @Test
    fun parseLabel() {
        assertEquals("test-label", PulsarSettings.parse(mapOf("label" to " test-label ")).label)
        assertNull(PulsarSettings.parse(mapOf("label" to "  ")).label)
    }

    @Test
    fun interactLevelParsersRejectUnknownValues() {
        assertNull(InteractLevel.fromOrNull("BOGUS"))
        assertNull(InteractLevel.fromOrNull("  "))
        assertEquals(InteractLevel.FAST, InteractLevel.from("fast"))
        assertEquals(InteractLevel.DEFAULT, InteractLevel.from(null))
        assertThrows(IllegalArgumentException::class.java) { InteractLevel.from("BOGUS") }
    }

    @Test
    fun overrideConfigurationDisablesSpaExplicitly() {
        val conf = MutableConfig().apply {
            this[CapabilityTypes.BROWSER_SPA_MODE] = "true"
            this[CapabilityTypes.FETCH_TASK_TIMEOUT] = Duration.ofDays(1000).toString()
        }

        PulsarSettings(spa = false).overrideConfiguration(conf)

        assertEquals("false", conf[CapabilityTypes.BROWSER_SPA_MODE])
        assertNull(conf[CapabilityTypes.FETCH_TASK_TIMEOUT])
    }

    @Test
    fun explicitFieldsOverrideProfileModePreset() {
        val conf = MutableConfig()

        PulsarSettings(
            profileMode = BrowserProfileMode.DEFAULT,
            maxOpenTabs = 8,
            spa = false,
        ).overrideConfiguration(conf)

        assertEquals(BrowserProfileMode.DEFAULT.name, conf[CapabilityTypes.BROWSER_PROFILE_MODE])
        assertEquals("1", conf[CapabilityTypes.BROWSER_CONTEXT_NUMBER])
        assertEquals("8", conf[CapabilityTypes.BROWSER_MAX_OPEN_TABS])
        assertEquals("false", conf[CapabilityTypes.BROWSER_SPA_MODE])
        assertNull(conf[CapabilityTypes.FETCH_TASK_TIMEOUT])
    }

    @Test
    fun unspecifiedInteractSettingsDoNotOverrideExistingConfig() {
        val server = MutableConfig().apply {
            this[CapabilityTypes.BROWSER_INTERACT_SETTINGS] = "server-value"
        }
        val session = VolatileConfig(server)

        PulsarSettings.parse(mapOf("displayMode" to "HEADLESS")).overrideConfiguration(session)

        assertEquals("server-value", session[CapabilityTypes.BROWSER_INTERACT_SETTINGS])
    }

    @Test
    fun llmSettingsWithConfDoNotMutateSystemProperties() {
        val keys = listOf(
            CapabilityTypes.LLM_PROVIDER,
            CapabilityTypes.LLM_NAME,
            CapabilityTypes.LLM_API_KEY,
        )
        val previous = keys.associateWith { System.getProperty(it) }
        keys.forEach { System.clearProperty(it) }
        try {
            val conf = MutableConfig()
            PulsarSettings.withLLM("deepseek", "deepseek-chat", "test-key", conf)

            assertEquals("deepseek", conf[CapabilityTypes.LLM_PROVIDER])
            assertEquals("deepseek-chat", conf[CapabilityTypes.LLM_NAME])
            assertEquals("test-key", conf[CapabilityTypes.LLM_API_KEY])
            keys.forEach { assertNull(System.getProperty(it)) }
        } finally {
            keys.forEach { key ->
                previous[key]?.let { System.setProperty(key, it) } ?: System.clearProperty(key)
            }
        }
    }
}
