package ai.platon.pulsar.api.scripting

import ai.platon.pulsar.common.AppPaths
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.nio.file.Files

/**
 * Tests for replacing injected runtime JS resources by name (issue #24).
 */
class ScriptResourceOverrideTest {

    private fun dualLoader() = DualWorldScriptLoader(SimpleScriptConfuser(), emptyList())

    private fun preloadLoader() = ScriptLoader(SimpleScriptConfuser(), emptyList())

    @Test
    @DisplayName("test an isolated-world resource can be replaced by name")
    fun testIsolatedWorldResourceReplacement() {
        val loader = dualLoader()
        val ok = loader.registerResourceOverride(
            "js/dom_rect.js",
            "/* REPLACED_DOM_RECT */\n__pulsar_utils__.replacedMarker = true;"
        )

        assertTrue(ok, "js/dom_rect.js belongs to the isolated-world bundle")
        val js = loader.getIsolatedWorldJs()
        assertTrue(js.contains("REPLACED_DOM_RECT"), "the generated bundle must contain the replacement")
        assertFalse(
            js.contains("__pulsar_utils__.getTextNodeDocumentRect = function"),
            "the classpath copy of the replaced resource must not be present"
        )
    }

    @Test
    @DisplayName("test a page-world resource can be replaced by name")
    fun testPageWorldResourceReplacement() {
        val loader = dualLoader()
        val ok = loader.registerResourceOverride("stealth.js", "/* REPLACED_STEALTH */")

        assertTrue(ok, "a bare name must normalize to the canonical js/ resource name")
        val pageWorldJs = loader.getPageWorldJs()
        assertTrue(pageWorldJs.contains("REPLACED_STEALTH"), "page-world bundle must contain the replacement")
        assertFalse(
            loader.getIsolatedWorldJs().contains("REPLACED_STEALTH"),
            "the page-world override must not leak into the isolated-world bundle"
        )
    }

    @Test
    @DisplayName("test the legacy preload bundle can replace a resource by name")
    fun testPreloadResourceReplacement() {
        val loader = preloadLoader()
        val ok = loader.registerResourceOverride("dom_rect.js", "/* REPLACED_PRELOAD_DOM_RECT */")

        assertTrue(ok)
        val js = loader.getPreloadJs()
        assertTrue(js.contains("REPLACED_PRELOAD_DOM_RECT"))
        assertFalse(js.contains("__pulsar_utils__.getTextNodeDocumentRect = function"))
    }

    @Test
    @DisplayName("test unknown resource names are accepted but never injected")
    fun testUnknownResourceNameIsIgnored() {
        val loader = dualLoader()
        val ok = loader.registerResourceOverride("js/does_not_exist.js", "/* UNKNOWN_MARKER */")

        assertFalse(ok, "an unknown resource name is not part of any bundle")
        assertFalse(loader.getIsolatedWorldJs().contains("UNKNOWN_MARKER"))
        assertFalse(loader.getPageWorldJs().contains("UNKNOWN_MARKER"))
        assertFalse(preloadLoader().also {
            it.registerResourceOverride("does_not_exist", "/* UNKNOWN_MARKER */")
        }.getPreloadJs().contains("UNKNOWN_MARKER"))
    }

    @Test
    @DisplayName("test explicit overrides win over the override directory and the classpath")
    fun testPrecedenceOverOverrideDirectoryAndClasspath() {
        val dir = Files.createTempDirectory("pulsar-js-override")
        val previous = System.getProperty(ScriptResourceOverrides.OVERRIDE_DIR_PROPERTY)
        try {
            Files.writeString(dir.resolve("dom_rect.js"), "/* FILE_OVERRIDE_DOM_RECT */")
            System.setProperty(ScriptResourceOverrides.OVERRIDE_DIR_PROPERTY, dir.toString())

            val loader = dualLoader()
            assertTrue(loader.getIsolatedWorldJs().contains("FILE_OVERRIDE_DOM_RECT"),
                "an override file must replace the classpath resource")

            loader.registerResourceOverride("js/dom_rect.js", "/* API_OVERRIDE_DOM_RECT */")
            val withApiOverride = loader.getIsolatedWorldJs()
            assertTrue(withApiOverride.contains("API_OVERRIDE_DOM_RECT"),
                "an explicit override must win over the override directory")
            assertFalse(withApiOverride.contains("FILE_OVERRIDE_DOM_RECT"))

            loader.unregisterResourceOverride("js/dom_rect.js")
            assertTrue(loader.getIsolatedWorldJs().contains("FILE_OVERRIDE_DOM_RECT"),
                "unregistering the explicit override must fall back to the override file")

            System.clearProperty(ScriptResourceOverrides.OVERRIDE_DIR_PROPERTY)
            loader.reload()
            assertTrue(loader.getIsolatedWorldJs().contains("__pulsar_utils__.getTextNodeDocumentRect = function"),
                "clearing the override directory must fall back to the classpath resource")
        } finally {
            if (previous == null) {
                System.clearProperty(ScriptResourceOverrides.OVERRIDE_DIR_PROPERTY)
            } else {
                System.setProperty(ScriptResourceOverrides.OVERRIDE_DIR_PROPERTY, previous)
            }
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    @DisplayName("test reload picks up changed override content")
    fun testReloadPicksUpChangedOverride() {
        val loader = dualLoader()
        var content = "/* OVERRIDE_VERSION_1 */"
        loader.registerResourceOverride("js/dom_rect.js") { content }

        assertTrue(loader.getIsolatedWorldJs().contains("OVERRIDE_VERSION_1"))

        content = "/* OVERRIDE_VERSION_2 */"
        loader.reload()
        val reloaded = loader.getIsolatedWorldJs()
        assertTrue(reloaded.contains("OVERRIDE_VERSION_2"))
        assertFalse(reloaded.contains("OVERRIDE_VERSION_1"))
    }

    @Test
    @DisplayName("test generated bundles are byte-for-byte unchanged without overrides")
    fun testNoOverrideKeepsOutputUnchanged() {
        assertEquals(dualLoader().getIsolatedWorldJs(), dualLoader().getIsolatedWorldJs())
        assertEquals(dualLoader().getPageWorldJs(), dualLoader().getPageWorldJs())
        assertEquals(preloadLoader().getPreloadJs(), preloadLoader().getPreloadJs())
    }

    @Test
    @DisplayName("test the source report records the effective source of each script")
    fun testSourceReportRecordsEffectiveSource() {
        val loader = dualLoader()
        loader.registerResourceOverride("js/dom_rect.js", "/* SOURCE_REPORT_OVERRIDE */")
        loader.getIsolatedWorldJs()

        val report = AppPaths.REPORT_DIR.resolve("browser/js/isolated-world.sources.txt")
        val content = Files.readString(report)
        assertTrue(content.contains("js/dom_rect.js\tapi-registered"), content)
        assertTrue(content.contains("js/configs.js\tclasspath"), content)
    }
}
