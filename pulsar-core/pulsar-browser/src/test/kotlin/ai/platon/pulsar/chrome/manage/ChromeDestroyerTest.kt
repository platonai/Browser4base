package ai.platon.pulsar.chrome.manage

import ai.platon.pulsar.chrome.ChromeDestroyer
import ai.platon.pulsar.chrome.CdpEndpointProbe
import ai.platon.pulsar.common.browser.BrowserFiles.CDP_URL_FILE_NAME
import ai.platon.pulsar.common.browser.BrowserFiles.PID_FILE_NAME
import ai.platon.pulsar.common.browser.BrowserFiles.PORT_FILE_NAME
import org.apache.commons.lang3.SystemUtils
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChromeDestroyerTest {
    @Test
    fun testIsZombieDetectsMatchingProcessWhenBackupMarkerExists() {
        val tempDir = Files.createTempDirectory("chrome-destroyer-test-")
        val userDataDir = tempDir.resolve("profile")
        val destroyer = ChromeDestroyer(userDataDir)
        val process = startZombieCandidateProcess(tempDir, userDataDir)

        try {
            Files.writeString(
                userDataDir.resolveSibling("$PID_FILE_NAME.bak"),
                process.pid().toString(),
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING
            )

            assertTrue(destroyer.isZombie())
        } finally {
            destroyForciblyProcessIfAlive(process)
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun testIsZombieRequiresBackupMarker() {
        val tempDir = Files.createTempDirectory("chrome-destroyer-test-")
        val userDataDir = tempDir.resolve("profile")
        val destroyer = ChromeDestroyer(userDataDir)
        val process = startZombieCandidateProcess(tempDir, userDataDir)

        try {
            Files.writeString(
                userDataDir.resolveSibling(PID_FILE_NAME),
                process.pid().toString(),
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING
            )
            Files.writeString(
                userDataDir.resolveSibling(PORT_FILE_NAME),
                "9222",
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING
            )
            Files.writeString(
                userDataDir.resolveSibling(CDP_URL_FILE_NAME),
                "ws://127.0.0.1:9222/devtools/browser/test",
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING
            )

            assertFalse(destroyer.isZombie())
        } finally {
            destroyForciblyProcessIfAlive(process)
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun testDestroyForciblyUsesBackupPidMarkerWhenPrimaryPidIsUnavailable() {
        val tempDir = Files.createTempDirectory("chrome-destroyer-test-")
        val userDataDir = tempDir.resolve("profile")
        val destroyer = ChromeDestroyer(userDataDir)
        val process = startZombieCandidateProcess(tempDir, userDataDir)

        try {
            Files.writeString(
                userDataDir.resolveSibling("$PID_FILE_NAME.bak"),
                process.pid().toString(),
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING
            )

            destroyer.destroyForcibly()

            assertTrue(process.waitFor(15, TimeUnit.SECONDS))
        } finally {
            destroyForciblyProcessIfAlive(process)
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun testKillProcessSkipsExitedCandidatePid() {
        val tempDir = Files.createTempDirectory("chrome-destroyer-test-")
        val userDataDir = tempDir.resolve("profile")
        val destroyer = ChromeDestroyer(userDataDir)
        val process = startZombieCandidateProcess(tempDir, userDataDir)

        try {
            val pid = process.pid()
            destroyForciblyProcessIfAlive(process)

            assertFalse(process.isAlive, "helper zombie process should be terminated before invoking killProcess")
            assertEquals(0, destroyer.killProcess(listOf(pid)))
        } finally {
            destroyForciblyProcessIfAlive(process)
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun testKillProcessByPidSkipsExitedPid() {
        val tempDir = Files.createTempDirectory("chrome-destroyer-test-")
        val userDataDir = tempDir.resolve("profile")
        val destroyer = ChromeDestroyer(userDataDir)
        val process = startZombieCandidateProcess(tempDir, userDataDir)

        try {
            val pid = process.pid()
            destroyForciblyProcessIfAlive(process)

            assertFalse(process.isAlive, "helper zombie process should be terminated before invoking killProcessByPid")

            val method = ChromeDestroyer::class.java.getDeclaredMethod("killProcessByPid", Long::class.javaPrimitiveType, String::class.java)
            method.isAccessible = true

            val killed = method.invoke(destroyer, pid, "test") as Boolean
            assertFalse(killed)
        } finally {
            destroyForciblyProcessIfAlive(process)
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun testWindowsProcessListingMatchesNormalizedUserDataDir() {
        if (!SystemUtils.IS_OS_WINDOWS) {
            return
        }
        val tempDir = Files.createTempDirectory("chrome-destroyer-listing-test-")
        val userDataDir = tempDir.resolve("profile")
        val cmd = Path.of(System.getenv("WINDIR") ?: "C:\\Windows", "System32", "cmd.exe").toString()
        val commandLine = "ping -n 15 127.0.0.1 >nul & rem ${userDataDir.toAbsolutePath()}"
        val process = ProcessBuilder(cmd, "/c", commandLine).redirectErrorStream(true).start()
        try {
            Thread.sleep(250)
            assertTrue(process.isAlive, "helper process should stay alive during the test")
            val destroyer = ChromeDestroyer(userDataDir)
            val lines = destroyer.runWindowsProcessListingCommand()
            assertTrue(
                lines.any { it.contains(process.pid().toString()) },
                "PowerShell listing should match backslash user-data-dir path; got: $lines"
            )
        } finally {
            destroyForciblyProcessIfAlive(process)
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun testIsZombieReturnsFalseWhenHealthyCdpEndpointPublished() {
        val tempDir = Files.createTempDirectory("chrome-destroyer-healthy-test-")
        val userDataDir = tempDir.resolve("profile")
        Files.createDirectories(userDataDir)
        val (port, server) = startFakeCdpServer()
        try {
            Files.writeString(
                userDataDir.resolve(CdpEndpointProbe.DEVTOOLS_ACTIVE_PORT_FILE_NAME),
                "$port\n/devtools/browser/test-browser\n"
            )
            Files.writeString(
                userDataDir.resolveSibling("$PID_FILE_NAME.bak"),
                "999999",
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING
            )

            val destroyer = ChromeDestroyer(userDataDir)
            assertFalse(destroyer.isZombie(), "healthy CDP endpoint must not be treated as a zombie")
        } finally {
            runCatching { server.close() }
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun testKillProcessSkipsHealthyCdpEndpointWhenRequested() {
        val tempDir = Files.createTempDirectory("chrome-destroyer-skip-test-")
        val userDataDir = tempDir.resolve("profile")
        Files.createDirectories(userDataDir)
        val (port, server) = startFakeCdpServer()
        val process = startZombieCandidateProcess(tempDir, userDataDir)
        try {
            Files.writeString(
                userDataDir.resolve(CdpEndpointProbe.DEVTOOLS_ACTIVE_PORT_FILE_NAME),
                "$port\n/devtools/browser/test-browser\n"
            )
            val destroyer = ChromeDestroyer(userDataDir)
            assertEquals(0, destroyer.killProcess(skipHealthyEndpoint = true))
            assertTrue(process.isAlive, "a browser with a healthy CDP endpoint must not be killed")
        } finally {
            destroyForciblyProcessIfAlive(process)
            runCatching { server.close() }
            tempDir.toFile().deleteRecursively()
        }
    }

    private fun startFakeCdpServer(): Pair<Int, ServerSocket> {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        thread(isDaemon = true, name = "fake-cdp-server") {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    socket.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val body = """{"Browser":"Chrome/159.0","webSocketDebuggerUrl":"ws://127.0.0.1:$port/devtools/browser/test-browser"}"""
                        val response = "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/json\r\n" +
                            "Content-Length: ${body.length}\r\n" +
                            "Connection: close\r\n\r\n$body"
                        s.getOutputStream().write(response.toByteArray(Charsets.UTF_8))
                        s.getOutputStream().flush()
                    }
                }
            } catch (_: Exception) {
                // server closed
            }
        }
        return port to server
    }

    private fun startZombieCandidateProcess(tempDir: Path, userDataDir: Path): Process {
        val command = if (SystemUtils.IS_OS_WINDOWS) {
            val script = tempDir.resolve("chrome-zombie-target.ps1")
            val chromeExecutable = tempDir.resolve("chrome.exe")
            val powershellExecutable = Path.of(
                System.getenv("WINDIR") ?: "C:\\Windows",
                "System32",
                "WindowsPowerShell",
                "v1.0",
                "powershell.exe"
            )
            Files.writeString(
                script,
                "param([string]\$Marker, [string]\$UserDataDir)\nwhile (\$true) { Start-Sleep -Seconds 1 }\n",
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING
            )
            Files.copy(powershellExecutable, chromeExecutable, StandardCopyOption.REPLACE_EXISTING)

            listOf(
                chromeExecutable.toString(),
                "-NoProfile",
                "-File",
                script.toString(),
                "-Marker",
                "chrome",
                "-UserDataDir",
                userDataDir.toAbsolutePath().toString()
            )
        } else {
            val script = tempDir.resolve("chrome-zombie-target.sh")
            Files.writeString(
                script,
                """
                #!/usr/bin/env bash
                while true; do
                    sleep 1
                done
                """.trimIndent(),
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING
            )

            listOf(
                "bash",
                script.toString(),
                "chrome",
                userDataDir.toAbsolutePath().toString()
            )
        }

        val process = ProcessBuilder(command)
            .redirectErrorStream(true)
            .start()

        Thread.sleep(250)
        assertTrue(process.isAlive, "helper zombie process should stay alive during the test")
        return process
    }

    private fun destroyForciblyProcessIfAlive(process: Process) {
        if (process.isAlive) {
            process.destroyForcibly()
            process.waitFor(10, TimeUnit.SECONDS)
        }
    }
}

