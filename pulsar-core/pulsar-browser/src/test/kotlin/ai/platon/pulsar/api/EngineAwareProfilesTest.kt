package ai.platon.pulsar.api

import ai.platon.pulsar.api.engine.ChromiumEngineProvider
import ai.platon.pulsar.api.model.ProfilePaths
import ai.platon.pulsar.common.AppPaths
import ai.platon.pulsar.common.browser.BrowserType
import ai.platon.pulsar.common.browser.EnginePaths
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * Issue #19: profile identity must be driven by the path shape and an explicit
 * [ProfileKind], so an engine-named default profile is permanent exactly like the
 * Chromium one.
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("engine-aware context roots keep profile identity")
class EngineAwareProfilesTest {

    private val moli = EnginePaths("moli", "moli", "moli")
    private val chromium = EnginePaths.chromium()

    @Test
    @DisplayName("Chromium keeps the historical browser and context paths")
    fun chromiumKeepsTheHistoricalPaths() {
        assertEquals(ProfilePaths.DEFAULT_CONTEXT_DIR, ProfilePaths.defaultContextDir(chromium))
        assertEquals(ProfilePaths.PROTOTYPE_CONTEXT_DIR, ProfilePaths.prototypeContextDir(chromium))
        assertEquals(
            AppPaths.CONTEXT_GROUP_BASE_DIR.resolve("default").resolve("PULSAR_CHROME"),
            AppPaths.contextBaseDir("default", chromium),
        )
        assertEquals("chrome", chromium.profileDirName)
        assertEquals(BrowserType.PULSAR_CHROME.name, chromium.sequentialDirName)
    }

    @Test
    @DisplayName("a non-Chromium engine gets engine-named default and prototype roots")
    fun aNonChromiumEngineGetsEngineNamedRoots() {
        assertEquals(AppPaths.BROWSER_DATA_DIR.resolve("moli").resolve("default"), ProfilePaths.defaultContextDir(moli))
        assertEquals(AppPaths.BROWSER_DATA_DIR.resolve("moli").resolve("prototype"), ProfilePaths.prototypeContextDir(moli))
        assertEquals(
            AppPaths.CONTEXT_GROUP_BASE_DIR.resolve("default").resolve("moli"),
            AppPaths.contextBaseDir("default", moli),
        )
    }

    @Test
    @DisplayName("an engine-named default profile is permanent")
    fun anEngineNamedDefaultProfileIsPermanent() {
        val id = ProfileId(ProfilePaths.defaultContextDir(moli), BrowserType.PULSAR_CHROME, moli.engineId)

        assertEquals(ProfileKind.DEFAULT, id.kind)
        assertTrue(id.isDefault)
        assertTrue(id.isPermanent)
        assertFalse(id.isTemporary)
        assertFalse(id.isExternal)
        assertEquals("default", id.display)
    }

    @Test
    @DisplayName("kind inference covers every documented path shape")
    fun kindInferenceCoversEveryShape() {
        val groupDir = AppPaths.CONTEXT_GROUP_BASE_DIR.resolve("g").resolve("moli").resolve("cx.001")
        val tmpDir = AppPaths.CONTEXT_TMP_DIR.resolve("groups").resolve("rand").resolve("cx.001")
        val externalDir = ProfilePaths.externalContextDir(moli, "session-1")

        assertEquals(ProfileKind.DEFAULT, ProfileKind.infer(ProfilePaths.defaultContextDir(chromium)))
        assertEquals(ProfileKind.PROTOTYPE, ProfileKind.infer(ProfilePaths.prototypeContextDir(moli)))
        assertEquals(ProfileKind.SEQUENTIAL, ProfileKind.infer(groupDir))
        assertEquals(ProfileKind.TEMPORARY, ProfileKind.infer(tmpDir))
        assertEquals(ProfileKind.EXTERNAL, ProfileKind.infer(externalDir))
        assertEquals(ProfileKind.SYSTEM_DEFAULT, ProfileKind.infer(AppPaths.SYSTEM_DEFAULT_BROWSER_CONTEXT_DIR_PLACEHOLDER))
        assertEquals(ProfileKind.CUSTOM, ProfileKind.infer(AppPaths.BROWSER_DATA_DIR.resolve("custom").resolve("mine")))
    }

    @Test
    @DisplayName("engine metadata does not change profile equality")
    fun engineMetadataDoesNotChangeProfileEquality() {
        val dir = ProfilePaths.defaultContextDir(moli)
        val chromiumId = ProfileId(dir, BrowserType.PULSAR_CHROME, ChromiumEngineProvider.ENGINE_ID)
        val moliId = ProfileId(dir, BrowserType.PULSAR_CHROME, moli.engineId)

        assertEquals(chromiumId, moliId)
        assertEquals(chromiumId.hashCode(), moliId.hashCode())
        assertEquals(0, chromiumId.compareTo(moliId))
    }

    @Test
    @DisplayName("engine ids reject dot path segments")
    fun engineIdsRejectDotSegments() {
        assertThrows(IllegalArgumentException::class.java) { EnginePaths.normalizeEngineId(".") }
        assertThrows(IllegalArgumentException::class.java) { EnginePaths.normalizeEngineId("..") }
        assertThrows(IllegalArgumentException::class.java) { EnginePaths.ofEngineId("..") }
        assertThrows(IllegalArgumentException::class.java) { ProfilePaths.defaultContextDir("..") }
    }

    @Test
    @DisplayName("a moli external attachment keeps the external prefix and gets an engine parent")
    fun externalAttachmentKeepsTheExternalIdentity() {
        val dir = ProfilePaths.externalContextDir(moli, "session-1")

        assertEquals("cx.ext.session-1", dir.fileName.toString())
        assertTrue(dir.startsWith(ProfilePaths.EXTERNAL_CONTEXT_DIR))
        assertEquals(ProfileKind.EXTERNAL, ProfileId(dir, BrowserType.PULSAR_CHROME).kind)
        // The flat legacy layout still resolves to the same virtual name.
        assertEquals("cx.ext.session-1", ProfilePaths.externalContextDir(null, "session-1").fileName.toString())
    }
}
