package ai.platon.pulsar.common.browser

import ai.platon.pulsar.common.AppPaths
import org.apache.commons.io.FileUtils
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.time.Duration
import kotlin.io.path.exists

/**
 * Issue #19: cleanup used to hardcode `PULSAR_CHROME`, so a non-Chromium user data dir was never
 * removed. It now matches every engine segment registered by an engine provider, while the
 * legacy Chromium names keep working without registration.
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("context cleanup removes every registered engine data dir")
class BrowserFilesCleanupTest {

    @Test
    @DisplayName("a registered engine dir and the legacy PULSAR_CHROME are both removed")
    fun cleanupRemovesEngineAndLegacyDirs() {
        BrowserFiles.registerEngineDirectoryNames(listOf(ENGINE_DIR_NAME))

        val group = "cleanup-test-${System.nanoTime()}"
        val contextDir = AppPaths.getTmpContextGroupDir(group).resolve("cx.cleanup")
        val engineDir = Files.createDirectories(contextDir.resolve(ENGINE_DIR_NAME))
        val legacyDir = Files.createDirectories(contextDir.resolve(BrowserType.PULSAR_CHROME.name))
        val untouchedDir = Files.createDirectories(contextDir.resolve("not-an-engine"))
        // Cleanup only touches a closed context: the launcher writes these siblings on shutdown.
        Files.createFile(contextDir.resolve("${BrowserFiles.PID_FILE_NAME}.bak"))

        try {
            BrowserFiles.cleanUpContextDir(contextDir, Duration.ZERO)

            assertFalse(engineDir.exists(), "the registered engine data dir must be removed")
            assertFalse(legacyDir.exists(), "the legacy Chromium data dir must still be removed")
            assertTrue(untouchedDir.exists(), "an unrelated directory must be left alone")
        } finally {
            runCatching { FileUtils.deleteQuietly(AppPaths.getTmpContextGroupDir(group).toFile()) }
        }
    }

    private companion object {
        /** A test-only engine segment, registered the same way a provider registers its names. */
        private const val ENGINE_DIR_NAME = "cleanup-engine-test"
    }
}
