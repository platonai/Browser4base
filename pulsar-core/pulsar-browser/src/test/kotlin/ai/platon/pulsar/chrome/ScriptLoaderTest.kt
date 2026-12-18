package ai.platon.pulsar.chrome

import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.scripting.ScriptLoader
import ai.platon.pulsar.common.config.ImmutableConfig
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Tests for the legacy single-world injected script bundle.
 */
class ScriptLoaderTest {

    private val config = ImmutableConfig(loadDefaults = true)

    @Test
    @DisplayName("test preload scripts contain the text node rect runtime")
    fun testPreloadScriptsContainTextNodeRectRuntime() {
        val js = BrowserSettings(config).scriptLoader.getPreloadJs()

        assertTrue(js.contains("getTextNodeDocumentRect"),
            "the preload bundle must define the Range measurement helper")
        assertTrue(js.contains("storeTextNodeRect"),
            "the preload bundle must record text node rects on their parents")
        assertTrue(js.contains("\"TEXT_NODE_RECT\":\"parent\""),
            "the preload bundle must receive the default text node rect mode")
        assertTrue(js.contains("\"ATTR_TEXT_NODE_VI_TRUNCATED\":\"tvt\""),
            "the preload bundle must know the truncation attribute")
        assertTrue(js.contains("\"TEXT_NODE_RECT_MAX_PER_ELEMENT\":0"),
            "the preload bundle must leave the per-element tvN budget unlimited by default")
        assertTrue(js.contains("\"TEXT_NODE_RECT_MAX_TOTAL\":0"),
            "the preload bundle must disable the document-wide cap by default")
        assertTrue(js.contains("\"TEXT_NODE_RECT_SKIP_WHITESPACE\":true"),
            "the preload bundle must skip collapsible whitespace")
    }

    @Test
    @DisplayName("test preload scripts honor an explicit text node rect mode")
    fun testPreloadScriptsHonorTextNodeRectOverride() {
        try {
            ScriptLoader.addInitParameter("TEXT_NODE_RECT", "range")
            val js = BrowserSettings(config).scriptLoader.getPreloadJs()

            assertTrue(js.contains("\"TEXT_NODE_RECT\":\"range\""),
                "addInitParameter should override the default before the loader is created")
        } finally {
            // The init parameters are process-wide: restore the default for other tests.
            ScriptLoader.addInitParameter("TEXT_NODE_RECT", "parent")
        }
    }
}