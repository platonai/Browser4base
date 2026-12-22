package ai.platon.pulsar.chrome.manage

import ai.platon.pulsar.api.ChromeOptions
import ai.platon.pulsar.api.LauncherOptions
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.chrome.ChromeLauncher
import ai.platon.pulsar.chrome.CdpEndpointProbe
import ai.platon.pulsar.common.browser.BrowserFiles.PID_FILE_NAME
import ai.platon.pulsar.common.browser.BrowserFiles.PORT_FILE_NAME
import ai.platon.pulsar.common.config.CapabilityTypes
import ai.platon.pulsar.common.config.MutableConfig
import org.apache.commons.lang3.SystemUtils
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.*

class ChromeLauncherTest {
    @Test
    fun testCommandLineContainsUserDataDirNormalizesWindowsSeparators() {
        val cmdLine = "\"C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe\" --user-data-dir=C:\\Users\\tester\\AppData\\Local\\Browser4\\profile"
        val userDataDir = "C:/Users/tester/AppData/Local/Browser4/profile"

        assertTrue(ChromeLauncher.commandLineContainsUserDataDir(cmdLine, userDataDir, ignoreCase = true))
    }

    @Test
    fun testCommandLineContainsUserDataDirRejectsBlankValues() {
        assertFalse(ChromeLauncher.commandLineContainsUserDataDir("", "/tmp/profile"))
        assertFalse(ChromeLauncher.commandLineContainsUserDataDir("chrome --user-data-dir=/tmp/profile", ""))
    }

    @Test
    fun testParseProcessListingLine() {
        val parsed = ChromeLauncher.parseProcessListingLine("  12345   /usr/bin/google-chrome --user-data-dir=/tmp/profile  ")

        assertNotNull(parsed)
        assertEquals(12345L, parsed.first)
        assertEquals("/usr/bin/google-chrome --user-data-dir=/tmp/profile", parsed.second)
    }

    @Test
    fun testParseProcessListingLineRejectsInvalidLines() {
        assertNull(ChromeLauncher.parseProcessListingLine(""))
        assertNull(ChromeLauncher.parseProcessListingLine("CommandLine ProcessId"))
        assertNull(ChromeLauncher.parseProcessListingLine("chrome.exe --user-data-dir=C:/tmp/profile"))
    }

    @Test
    fun testCommandLineContainsUserDataDirMatchesOnPathBoundaries() {
        val cmdLine = "chrome.exe --user-data-dir=C:/Users/tester/profile/cx.001"
        assertTrue(ChromeLauncher.commandLineContainsUserDataDir(cmdLine, "C:/Users/tester/profile/cx.001", true))
        assertTrue(ChromeLauncher.commandLineContainsUserDataDir("$cmdLine --no-sandbox", "C:/Users/tester/profile/cx.001", true))
        // Prefix path must not match a longer sibling name
        assertFalse(ChromeLauncher.commandLineContainsUserDataDir(
            "chrome.exe --user-data-dir=C:/Users/tester/profile/cx.0011",
            "C:/Users/tester/profile/cx.001",
            true
        ))
        assertFalse(ChromeLauncher.commandLineContainsUserDataDir(
            "chrome.exe --user-data-dir=C:/Users/tester/PULSAR_CHROME_OLD",
            "C:/Users/tester/PULSAR_CHROME",
            true
        ))
    }

    @Test
    fun testReadDevToolsActivePortParsesPortAndBrowserPath() {
        val tempDir = Files.createTempDirectory("cdp-probe-test-")
        try {
            Files.writeString(
                tempDir.resolve(CdpEndpointProbe.DEVTOOLS_ACTIVE_PORT_FILE_NAME),
                "50658\n/devtools/browser/ab3ec7cd-f800-4cc7-9ea1-7d3563e30d7c\n"
            )
            val endpoint = CdpEndpointProbe.readDevToolsActivePort(tempDir)
            assertNotNull(endpoint)
            assertEquals(50658, endpoint.port)
            assertEquals("/devtools/browser/ab3ec7cd-f800-4cc7-9ea1-7d3563e30d7c", endpoint.browserWsPath)
            assertEquals(
                "ws://127.0.0.1:50658/devtools/browser/ab3ec7cd-f800-4cc7-9ea1-7d3563e30d7c",
                endpoint.browserWebSocketUrl
            )
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun testProbeRejectsStaleBrowserWsPathOnReusedPort() {
        val (port, server) = startFakeCdpServer()
        try {
            assertTrue(CdpEndpointProbe.probe(port, "/devtools/browser/test-browser"))
            assertFalse(CdpEndpointProbe.probe(port, "/devtools/browser/stale-uuid"))
        } finally {
            runCatching { server.close() }
        }
    }

    @Test
    fun testCheckExistingChromeProcessReusesHealthyEndpointWithoutLivePid() {
        val tempDir = Files.createTempDirectory("chrome-launcher-reuse-test-")
        val userDataDir = tempDir.resolve("profile")
        Files.createDirectories(userDataDir)
        val (port, server) = startFakeCdpServer()
        try {
            Files.writeString(
                userDataDir.resolve(CdpEndpointProbe.DEVTOOLS_ACTIVE_PORT_FILE_NAME),
                "$port\n/devtools/browser/test-browser\n"
            )

            val launcher = ChromeLauncher(userDataDir)

            assertNotNull(launcher.findHealthyPublishedEndpoint())
            assertEquals(port, launcher.checkExistingChromeProcess())
            assertEquals(
                port.toString(),
                Files.readString(userDataDir.resolveSibling(PORT_FILE_NAME)).trim()
            )
        } finally {
            runCatching { server.close() }
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun testCheckExistingChromeProcessCleansStaleMarkersWithoutEndpoint() {
        val tempDir = Files.createTempDirectory("chrome-launcher-stale-test-")
        val userDataDir = tempDir.resolve("profile")
        Files.createDirectories(userDataDir)
        val busyPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        try {
            val portFile = userDataDir.resolveSibling(PORT_FILE_NAME)
            Files.writeString(portFile, busyPort.toString())

            val launcher = ChromeLauncher(userDataDir)
            assertEquals(0, launcher.checkExistingChromeProcess())
            assertFalse(Files.exists(portFile), "stale port marker should have been cleaned up")
        } finally {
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

    @Test
    fun testDestroyForciblyKillsRecordedProcessPid() {
        val tempDir = Files.createTempDirectory("chrome-launcher-test-")
        val userDataDir = tempDir.resolve("profile")
        val launcher = ChromeLauncher(userDataDir)
        val process = startLockingProcess(tempDir, userDataDir)

        try {
            Files.writeString(
                userDataDir.resolveSibling(PID_FILE_NAME),
                process.pid().toString(),
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING
            )

            launcher.destroyForcibly()

            assertTrue(
                process.waitFor(15, TimeUnit.SECONDS),
                "destroyForcibly should kill the recorded process pid through the stronger cleanup path"
            )
        } finally {
            destroyProcessIfAlive(process)
            tempDir.toFile().deleteRecursively()
        }
    }

    private fun startLockingProcess(tempDir: Path, userDataDir: Path): Process {
        val command = if (SystemUtils.IS_OS_WINDOWS) {
            val script = tempDir.resolve("chrome-lock-target.ps1")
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
            val script = tempDir.resolve("chrome-lock-target.sh")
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
        assertTrue(process.isAlive, "helper locking process should stay alive during the test")
        return process
    }

    private fun destroyProcessIfAlive(process: Process) {
        if (process.isAlive) {
            process.destroyForcibly()
            process.waitFor(10, TimeUnit.SECONDS)
        }
    }

    @Test
    fun testApplyConfiguredArgumentsAddsArgsFromConfigFile() {
        val conf = MutableConfig()
        conf[CapabilityTypes.BROWSER_LAUNCH_CHROME_ARGS] =
            "--disable-features=Translate --proxy-server=\"http=foopy:80;ftp=foopy2\""
        val launcher = ChromeLauncher(
            userDataDir = Files.createTempDirectory("chrome-launcher-test-").resolve("profile"),
            options = LauncherOptions(BrowserSettings(conf))
        )

        val chromeOptions = ChromeOptions()
        launcher.applyConfiguredArguments(chromeOptions)

        val args = chromeOptions.toList()
        assertTrue(args.contains("--disable-features=Translate"))
        assertTrue(args.contains("--proxy-server=http=foopy:80;ftp=foopy2"))
    }

    @Test
    fun testApplyConfiguredArgumentsAddsNothingWhenNotConfigured() {
        val launcher = ChromeLauncher(
            userDataDir = Files.createTempDirectory("chrome-launcher-test-").resolve("profile"),
            options = LauncherOptions(BrowserSettings(MutableConfig()))
        )

        val chromeOptions = ChromeOptions().apply { noSandbox = true }
        launcher.applyConfiguredArguments(chromeOptions)

        assertTrue(chromeOptions.rawArguments.isEmpty())
        assertTrue(chromeOptions.toList().contains("--no-sandbox"))
        assertTrue(chromeOptions.toList().none { it.startsWith("--disable-features=Translate") })
    }

    @Test
    fun testConfiguredIgnoreCertificateErrorsArgumentIsHonoured() {
        // The program no longer effectively sets --ignore-certificate-errors, so a raw
        // configured argument takes effect. See issue #14.
        val conf = MutableConfig()
        conf[CapabilityTypes.BROWSER_LAUNCH_CHROME_ARGS] = "--ignore-certificate-errors"
        val launcher = ChromeLauncher(
            userDataDir = Files.createTempDirectory("chrome-launcher-test-").resolve("profile"),
            options = LauncherOptions(BrowserSettings(conf))
        )

        val chromeOptions = ChromeOptions()
        launcher.applyConfiguredArguments(chromeOptions)

        assertTrue(chromeOptions.toList().contains("--ignore-certificate-errors"))
        assertTrue(ChromeOptions().toList().none { it == "--ignore-certificate-errors" })
    }
}

