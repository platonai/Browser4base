package ai.platon.pulsar.common.browser

import org.apache.commons.io.FileUtils
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.nio.file.Files

/**
 * A user data dir can be arbitrarily shallow (e.g. a temporary profile directly under the system
 * temp dir). Deriving the context lock file from it must never place the lock in the filesystem
 * root, which is not writable on Linux CI and used to make every marker cleanup fail silently.
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("context lock file stays inside the context tree")
class BrowserFilesContextLockTest {

    @Test
    @DisplayName("a shallow user data dir does not derive a lock file in the filesystem root")
    fun lockFileDoesNotEscapeToTheFilesystemRoot() {
        val tempDir = Files.createTempDirectory("browser-context-lock-test-")
        val userDataDir = Files.createDirectories(tempDir.resolve("profile"))

        try {
            val lockFile = BrowserFiles.getContextGroupLockFileFromUserDataDir(userDataDir)

            assertNotEquals(lockFile.root, lockFile.parent, "the lock file must not live in the filesystem root")
            assertTrue(Files.isDirectory(lockFile.parent), "the lock file's parent directory must exist")
        } finally {
            FileUtils.deleteQuietly(tempDir.toFile())
        }
    }
}
