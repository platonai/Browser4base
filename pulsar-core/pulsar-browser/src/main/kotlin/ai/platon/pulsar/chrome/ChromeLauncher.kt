package ai.platon.pulsar.chrome

import ai.platon.pulsar.chrome.protocol.transport.ChromeImpl
import ai.platon.pulsar.chrome.util.ChromeLaunchException
import ai.platon.pulsar.api.ChromeDefaults
import ai.platon.pulsar.api.ChromeOptions
import ai.platon.pulsar.api.LauncherOptions
import ai.platon.pulsar.common.*
import ai.platon.pulsar.common.browser.BrowserFiles
import ai.platon.pulsar.common.browser.Browsers
import ai.platon.pulsar.common.concurrent.RuntimeShutdownHookRegistry
import ai.platon.pulsar.common.concurrent.ShutdownHookRegistry
import ai.platon.pulsar.common.serialize.json.prettyPulsarObjectMapper
import org.apache.commons.lang3.SystemUtils
import org.slf4j.LoggerFactory
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.channels.FileLockInterruptionException
import java.nio.channels.OverlappingFileLockException
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.regex.Pattern
import kotlin.io.path.notExists

/**
 * The chrome launcher
 * */
class ChromeLauncher @JvmOverloads constructor(
    val userDataDir: Path = AppPaths.CONTEXT_DEFAULT_DIR.resolve("chrome"),
    val options: LauncherOptions = LauncherOptions(),
    private val shutdownHookRegistry: ShutdownHookRegistry = RuntimeShutdownHookRegistry(),
    /**
     * Opens every CDP socket of the launched browser.
     *
     * The engine-aware seam passes a factory that applies that engine's CDP compatibility patch,
     * so a launched engine carries the same repairs as an attached one. The default opens plain
     * WebSockets, i.e. the historical behavior.
     */
    internal val transportFactory: TransportFactory = KtorTransportFactory,
) : AutoCloseable {

    companion object {
        private val logger = LoggerFactory.getLogger(ChromeLauncher::class.java)

        private val DEVTOOLS_LISTENING_LINE_PATTERN = Pattern.compile("^DevTools listening on (ws://.+:(\\d+)/.+)$")

        /**
         * When a delegated launch exits its spawned child, keep polling the profile's published
         * CDP endpoint for this long before declaring the attempt failed.
         */
        internal const val DELEGATED_ENDPOINT_GRACE_MILLIS = 5_000L

        internal fun normalizeCommandText(text: String): String {
            return text.trim().replace("\\", "/")
        }

        internal fun commandLineContainsUserDataDir(
            cmdLine: String,
            userDataDir: String,
            ignoreCase: Boolean = false
        ): Boolean {
            if (cmdLine.isBlank() || userDataDir.isBlank()) {
                return false
            }

            val normalizedCmd = normalizeCommandText(cmdLine)
            val normalizedPath = normalizeCommandText(userDataDir).trimEnd('/')
            if (normalizedPath.isBlank()) {
                return false
            }

            // Match on path boundaries: ".../cx.001" must not match ".../cx.0011", and
            // ".../PULSAR_CHROME" must not match ".../PULSAR_CHROME_OLD".
            var fromIndex = 0
            while (true) {
                val index = normalizedCmd.indexOf(normalizedPath, fromIndex, ignoreCase)
                if (index < 0) {
                    return false
                }
                val beforeOk = index == 0 || isPathBoundaryBefore(normalizedCmd[index - 1])
                val end = index + normalizedPath.length
                val afterOk = end == normalizedCmd.length || isPathBoundaryAfter(normalizedCmd[end])
                if (beforeOk && afterOk) {
                    return true
                }
                fromIndex = index + 1
            }
        }

        private fun isPathBoundaryBefore(c: Char): Boolean {
            return c.isWhitespace() || c == '"' || c == '\'' || c == '=' || c == '('
        }

        private fun isPathBoundaryAfter(c: Char): Boolean {
            return c.isWhitespace() || c == '"' || c == '\'' || c == '/' || c == ',' || c == ';'
        }

        internal fun parseProcessListingLine(line: String): Pair<Long, String>? {
            val trimmed = line.trim()
            if (trimmed.isBlank()) {
                return null
            }

            val match = Regex("^(\\d+)\\s+(.+)$").find(trimmed) ?: return null
            val pid = match.groupValues[1].toLongOrNull() ?: return null
            val commandLine = match.groupValues[2].trim()
            if (commandLine.isBlank()) {
                return null
            }

            return pid to commandLine
        }

        /**
         * Platform-specific Microsoft Edge binary paths, used as a fallback
         * when no Chrome/Chromium binary is found.
         */
        private val EDGE_BINARY_SEARCH_PATHS = listOf(
            // Windows
            "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe",
            "C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe",
            // macOS
            "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge",
            // Linux
            "/usr/bin/microsoft-edge",
            "/usr/bin/microsoft-edge-stable",
            "/opt/microsoft/msedge/msedge",
        )

        // ------------------------------------------------------------------
        // Playwright browser discovery
        // ------------------------------------------------------------------
        // Playwright installs browsers under a platform-specific cache
        // directory.  Each browser lives in a versioned subdirectory
        // (e.g. chromium-1114/chrome-win/chrome.exe).  The
        // PLAYWRIGHT_BROWSERS_PATH env var overrides the default root.

        /** Root directories where Playwright browsers may be installed. */
        private fun playwrightInstallRoots(): List<Path> {
            val envOverride = System.getenv("PLAYWRIGHT_BROWSERS_PATH")
            if (!envOverride.isNullOrBlank()) {
                return envOverride.split(java.io.File.pathSeparator)
                    .map(String::trim)
                    .filter(String::isNotEmpty)
                    .map { Path.of(it) }
            }

            val home = Path.of(System.getProperty("user.home"))
            return if (SystemUtils.IS_OS_WINDOWS) {
                listOf(home.resolve("AppData/Local/ms-playwright"))
            } else if (SystemUtils.IS_OS_MAC) {
                listOf(home.resolve("Library/Caches/ms-playwright"))
            } else {
                // Linux: XDG + legacy location
                listOf(
                    home.resolve(".cache/ms-playwright"),
                    home.resolve("ms-playwright"),
                )
            }
        }

        /** Platform-specific relative path to the Chromium / Chrome binary. */
        private fun playwrightChromiumRelativePaths(): List<String> {
            return if (SystemUtils.IS_OS_WINDOWS) {
                listOf(
                    "chrome-win64\\chrome.exe",
                    "chrome-win\\chrome.exe",
                    "chrome-headless-shell-win64\\chrome-headless-shell.exe",
                    "chrome-headless-shell-win\\chrome-headless-shell.exe",
                )
            } else if (SystemUtils.IS_OS_MAC) {
                listOf("chrome-mac/Chromium.app/Contents/MacOS/Chromium")
            } else {
                listOf(
                    "chrome-linux/chrome",
                    "chrome-headless-shell-linux/chrome-headless-shell",
                )
            }
        }

        /** Platform-specific relative path to the Microsoft Edge binary. */
        private fun playwrightEdgeRelativePaths(): List<String> {
            return if (SystemUtils.IS_OS_WINDOWS) {
                listOf("chrome-win64\\msedge.exe", "chrome-win\\msedge.exe")
            } else if (SystemUtils.IS_OS_MAC) {
                listOf("chrome-mac/Microsoft Edge.app/Contents/MacOS/Microsoft Edge")
            } else {
                listOf("chrome-linux/msedge")
            }
        }

        /**
         * Search Playwright install directories for a browser binary whose
         * version-directory name starts with one of [browserPrefixes].
         */
        private fun findBrowserInPlaywright(
            browserPrefixes: List<String>,
            relativeExePaths: List<String>,
        ): Path? {
            for (root in playwrightInstallRoots()) {
                if (!Files.isDirectory(root)) continue

                val versionDirs = Files.list(root).use { stream ->
                    stream
                        .filter { Files.isDirectory(it) }
                        .sorted { a, b -> // newest build number first
                            val an = a.fileName.toString()
                            val bn = b.fileName.toString()
                            bn.compareTo(an)
                        }
                        .toList()
                    // Errors (e.g. permission denied) are swallowed — try the
                    // next root.
                } ?: continue

                for (versionDir in versionDirs) {
                    val dirName = versionDir.fileName.toString()
                    val matches = browserPrefixes.any { prefix ->
                        dirName == prefix || dirName.startsWith("$prefix-")
                    }
                    if (!matches) continue

                    for (rel in relativeExePaths) {
                        val candidate = versionDir.resolve(rel)
                        if (Files.isExecutable(candidate)) {
                            return candidate.toAbsolutePath()
                        }
                    }
                }
            }
            return null
        }

        /** Try to locate a Chromium / Chrome binary installed by Playwright. */
        private fun findChromeInPlaywright(): Path? {
            return findBrowserInPlaywright(
                listOf("chromium", "chrome"),
                playwrightChromiumRelativePaths(),
            )
        }

        /** Try to locate a Microsoft Edge binary installed by Playwright. */
        private fun findEdgeInPlaywright(): Path? {
            return findBrowserInPlaywright(
                listOf("msedge", "edge"),
                playwrightEdgeRelativePaths(),
            )
        }

        /**
         * Searches for a browser binary, preferring Chrome/Chromium over Edge.
         *
         * Resolution order:
         * 1. System property `chrome.path` (explicit override)
         * 2. Built-in Chrome/Chromium paths
         * 3. Playwright-installed Chromium / Chrome
         * 4. Playwright-installed Microsoft Edge
         * 5. System-installed Microsoft Edge paths (fallback)
         *
         * @throws RuntimeException if no executable browser binary is found.
         */
        fun searchChromeBinary(): Path {
            // 1. Explicit system property override
            val chromePath = System.getProperty("chrome.path")
            if (chromePath != null) {
                val path = Path.of(chromePath)
                if (java.nio.file.Files.isExecutable(path)) {
                    return path.toAbsolutePath()
                }
                throw RuntimeException("Chrome binary not executable: $chromePath")
            }

            // 2. Built-in Chrome/Chromium paths (preferred)
            for (raw in Browsers.CHROME_BINARY_SEARCH_PATHS) {
                val path = Path.of(raw)
                if (java.nio.file.Files.isExecutable(path)) {
                    return path.toAbsolutePath()
                }
            }

            // 3. Playwright-installed Chromium / Chrome
            findChromeInPlaywright()?.let { return it }

            // 4. Playwright-installed Microsoft Edge
            findEdgeInPlaywright()?.let { return it }

            // 5. System-installed Microsoft Edge paths (fallback)
            for (raw in EDGE_BINARY_SEARCH_PATHS) {
                val path = Path.of(raw)
                if (java.nio.file.Files.isExecutable(path)) {
                    return path.toAbsolutePath()
                }
            }

            throw RuntimeException(
                "Could not find browser binary in search paths. " +
                    "Set the 'chrome.path' system property to the browser executable."
            )
        }

        init {
            // Populate additional browser search paths so Microsoft Edge and
            // Playwright paths are discoverable by Browsers.searchChromeBinary()
            // for non-ChromeLauncher callers.
            Browsers.ADDITIONAL_CHROME_BINARY_SEARCH_PATHS.addAll(EDGE_BINARY_SEARCH_PATHS)

            // Also add any currently-installed Playwright browser binaries to
            // the additional paths so they are discoverable by other callers.
            findChromeInPlaywright()?.let { path ->
                Browsers.ADDITIONAL_CHROME_BINARY_SEARCH_PATHS.add(path.toString())
            }
            findEdgeInPlaywright()?.let { path ->
                Browsers.ADDITIONAL_CHROME_BINARY_SEARCH_PATHS.add(path.toString())
            }
        }
    }

    private val closed = AtomicBoolean()
    private val temporaryUddExpiry = ChromeDefaults.TEMPORARY_UDD_EXPIRY // BrowserFiles.TEMPORARY_UDD_EXPIRY

    // The number of recent temporary user data directories to keep, the browser has to be closed
    private val recentNToKeep = ChromeDefaults.RECENT_TEMP_UDD_TO_KEEP
    private val browserFileSystem = BrowserFileSystem(userDataDir)
    private val chromeDestroyer = ChromeDestroyer(userDataDir)
    private var process: Process? = null

    @Volatile
    private var lastChromeProcessOutput: String = ""
    private val shutdownHookRegistered = AtomicBoolean(false)

    private val isActive get() = AppContext.isActive && !Thread.currentThread().isInterrupted
    private val shutdownHookThread = Thread { this.close() }

    /**
     * Launches a Chrome process using the specified Chrome binary and options.
     *
     * This function prepares the user data directory and then launches the Chrome process with the given binary path and options.
     * If the preparation of the user data directory fails, a warning is logged but the process continues.
     * The function returns a [RemoteChrome] instance that represents the launched Chrome process.
     *
     * @param chromeBinaryPath The path to the Chrome binary executable.
     * @param options The Chrome options to be used when launching the Chrome process.
     * @return A [RemoteChrome] instance representing the launched Chrome process.
     * @throws ChromeLaunchException If an error occurs during the Chrome process launch.
     */
    @Throws(ChromeLaunchException::class)
    @Synchronized
    fun launch(
        chromeBinaryPath: Path,
        options: ChromeOptions
    ): RemoteChrome {
        return browserFileSystem.withUserDataDirLock {
            // A launcher may be closed and then launched again; the close guard is one-shot.
            closed.set(false)

            // Apply the extra Chrome arguments configured in the config file
            // (e.g. browser.launch.chrome.args in application.properties), so they
            // take effect for every launch path, including direct ChromeLauncher usage.
            applyConfiguredArguments(options)

            // Reuse a healthy browser already serving this profile before any zombie cleanup:
            // a live browser that published a responsive CDP endpoint is never a zombie.
            val existingPort = checkExistingChromeProcess()
            if (existingPort > 0) {
                logger.info("Reusing existing Chrome process on port: {} for userDataDir: {}", existingPort, userDataDir)
                return@withUserDataDirLock chromeService(existingPort)
            }

            // Destroy zombie Chrome processes associated with the user data directory if any
            if (chromeDestroyer.isZombie()) {
                chromeDestroyer.destroyForcibly()
            }

            // Attempt to prepare the user data directory
            prepareUserDataDir()

            // Launch the Chrome process with the specified binary path, user data directory, and options.
            val startTime = System.currentTimeMillis()
            var port = 0
            var lastException: Exception? = null

            // Retry if the profile is locked, it happens when the previous process is exiting
            for (i in 1..ChromeDefaults.LAUNCH_RETRY_COUNT) {
                try {
                    port = launchChromeProcess(chromeBinaryPath, userDataDir, options)
                    break
                } catch (e: ChromeLaunchException) {
                    lastException = e
                    if (!isActive) {
                        throw e
                    }
                    // A delegated launch may have handed startup to a browser that is already
                    // answering CDP on the profile endpoint: adopt it instead of killing it.
                    val adopted = findHealthyPublishedEndpoint()
                    if (adopted != null) {
                        logger.info(
                            "Adopting CDP endpoint published on port {} after failed launch attempt for {}",
                            adopted.port, userDataDir
                        )
                        port = adoptExistingEndpoint(adopted)
                        lastException = null
                        break
                    }
                    // If the profile is locked, wait for the previous process to exit
                    if (i < ChromeDefaults.LAUNCH_RETRY_COUNT) {
                        // Never kill a browser that answers CDP on this profile's endpoint, and
                        // never kill a delegated launch whose child exited cleanly to hand off
                        // startup to a browser that may still be coming up.
                        if (!e.delegatedStart) {
                            chromeDestroyer.killProcess(skipHealthyEndpoint = true)
                        }

                        try {
                            Thread.sleep(ChromeDefaults.LAUNCH_RETRY_INTERVAL_MS)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            throw e
                        }
                    }
                }
            }

            if (port == 0) {
                logChromeFailedToStart()
                throw lastException
                    ?: ChromeLaunchException("Failed to launch chrome with unknown port")
            }

            val launchDuration = System.currentTimeMillis() - startTime

            // Generate launch report
            generateLaunchReport(chromeBinaryPath, options, port, launchDuration)

            // Return a new instance of ChromeImpl initialized with port
            chromeService(port)
        }
    }

    /**
     * The CDP service for a launched (or reused) browser on [port].
     *
     * This is the single point a launched browser's service is built, so the engine's transport
     * factory — and therefore its CDP compatibility patch — reaches the launch path exactly like
     * it reaches the attach paths.
     */
    internal fun chromeService(port: Int): RemoteChrome =
        ChromeImpl(port = port, transportFactory = transportFactory)

    /**
     * Apply the extra Chrome command-line arguments configured in the config file
     * (e.g. `browser.launch.chrome.args` in application.properties) to the given options.
     *
     * The configured arguments are appended to the Chrome command line exactly as written,
     * so they take effect for every launch path. Programmatic settings always take
     * precedence over the configured arguments (see ChromeOptions.toList()).
     * */
    internal fun applyConfiguredArguments(chromeOptions: ChromeOptions) {
        val args = this.options.settings.chromeArguments
        if (args.isNotEmpty()) {
            logger.debug("Applying Chrome arguments from config file: {}", args.joinToString(" "))
        }
        chromeOptions.addArguments(args)
    }

    /**
     * Launch chrome
     * */
    @Throws(ChromeLaunchException::class)
    @Synchronized
    fun launch(options: ChromeOptions) = launch(Companion.searchChromeBinary(), options)

    /**
     * Launch chrome
     * */
    @Throws(ChromeLaunchException::class)
    @Synchronized
    fun launch(headless: Boolean) =
        launch(
            Companion.searchChromeBinary(), ChromeOptions()
                .also { it.headless = headless })

    /**
     * Launch chrome
     * */
    @Throws(ChromeLaunchException::class)
    @Synchronized
    fun launch() = launch(true)

    /**
     * Destroy the chrome process forcibly.
     * */
    @Synchronized
    fun destroyForcibly() {
        chromeDestroyer.destroyForcibly(process?.pid())
    }

    /**
     * Stop the chrome process but keep the launcher active.
     * */
    @Synchronized
    fun stop() {
        val p = process
        this.process = null
        if (p == null) {
            // This launcher reused/attached to an existing browser: it does not own that
            // browser's process markers or temporary context directories.
            unregisterShutdownHookIfRegistered()
            return
        }
        if (!p.isAlive && findHealthyPublishedEndpoint() != null) {
            // A delegated browser is still serving this profile even though the spawned child
            // already exited: do not wipe the live browser's markers/context.
            unregisterShutdownHookIfRegistered()
            return
        }
        try {
            if (p.isAlive) {
                chromeDestroyer.destroyGracefully(p, shutdownWaitTime = ChromeDefaults.GRACEFUL_DESTROY_WAIT_TIME)
                if (p.isAlive) {
                    chromeDestroyer.destroyForcibly(p.pid())
                }
            }
        } catch (t: Throwable) {
            warnForClose(this, t)
        } finally {
            unregisterShutdownHookIfRegistered()
            chromeDestroyer.clearProcessMarkers()
        }

        cleanUpContextFiles()
    }

    /**
     * Close the chrome process.
     * The method throws nothing by design.
     * */
    override fun close() {
        if (closed.compareAndSet(false, true)) {
            unregisterShutdownHookIfRegistered()
            stop()
        }
    }

    private fun registerShutdownHookIfNeeded() {
        if (shutdownHookRegistered.compareAndSet(false, true)) {
            shutdownHookRegistry.register(shutdownHookThread)
        }
    }

    private fun unregisterShutdownHookIfRegistered() {
        if (shutdownHookRegistered.compareAndSet(true, false)) {
            shutdownHookRegistry.remove(shutdownHookThread)
        }
    }

    /**
     * Returns an exit value. This is just proxy to [Process.exitValue].
     *
     * @return Exit value of the process if exited.
     * @throws [IllegalThreadStateException] if the subprocess has not yet terminated. [     ] If the process hasn't even started.
     */
    fun exitValue(): Int {
        checkNotNull(process) { "Chrome process has not been started" }
        return process!!.exitValue()
    }

    /**
     * Tests whether the subprocess is alive. This is just proxy to [Process.isAlive].
     *
     * @return True if the subprocess has not yet terminated.
     * @throws IllegalThreadStateException if the subprocess has not yet terminated.
     */
    @get:Synchronized
    val isAlive: Boolean get() = process?.isAlive == true

    /**
     * Launches a chrome process given a chrome binary and its arguments.
     *
     * Launching chrome processes is CPU consuming, so we do this in a synchronized manner
     *
     * @param chromeBinary Chrome binary path.
     * @param userDataDir Chrome user data dir.
     * @param chromeOptions Chrome arguments.
     * @return Port on which devtools is listening.
     * @throws ChromeLaunchException If an error occurs during chrome process start.
     */
    @Throws(ChromeLaunchException::class)
    @Synchronized
    private fun launchChromeProcess(chromeBinary: Path, userDataDir: Path, chromeOptions: ChromeOptions): Int {
        if (!isActive) {
            throw ChromeLaunchException(
                "Chrome launch aborted: launcher context is inactive or thread interrupted | $userDataDir"
            )
        }

        check(process == null) { "Chrome process has already been started" }
        check(!isAlive) { "Chrome process has already been started" }

        var supervisorProcess = options.supervisorProcess
        if (supervisorProcess != null && Runtimes.locateBinary(supervisorProcess).isEmpty()) {
            logger.warn("Supervisor program {} can not be located", options.supervisorProcess)
            supervisorProcess = null
        }

        if (Runtimes.hasOnlyHeadlessBrowser()) {
            logger.info("The current environment has no GUI support, force to headless mode")
            chromeOptions.headless = true
        }

        val executable = supervisorProcess ?: "$chromeBinary"
        var arguments = if (supervisorProcess == null) chromeOptions.toList() else {
            options.supervisorProcessArgs + arrayOf("$chromeBinary") + chromeOptions.toList()
        }.toMutableList()

        if (userDataDir.startsWith(AppPaths.SYSTEM_DEFAULT_BROWSER_DATA_DIR_PLACEHOLDER)) {
            // Open the default browser just like a real user daily do,
            // open a blank page not to choose the profile
            arguments = ChromeDefaults.SYSTEM_DEFAULT_BROWSER_ARGS.toMutableList()
        } else {
            arguments.add("--user-data-dir=$userDataDir")
        }

        return try {
            // Clean up any existing invalid port files before creating new ones
            cleanupInvalidPortFile()

            // --- Write launch arguments to file ---
            val argFile = writeLaunchArgumentsToFile(executable, arguments)

            // Create port file with "0" to indicate process is starting
            browserFileSystem.writeStartingPort()

            registerShutdownHookIfNeeded()
            process = ProcessLauncher.launch(executable, arguments)

            val p = process
            if (p == null) {
                logger.warn(
                    "Failed to launch Chrome process, process is null | arguments are written: {}",
                    argFile?.toUri()
                )
                throw ChromeLaunchException("Failed to launch Chrome process | $executable")
            }

            // Write PID file to indicate the process is alive
            browserFileSystem.writePid(p.pid())

            val port = waitForDevToolsServer(p)

            // write port to indicate the process can be connected
            browserFileSystem.writePort(port)

            port
        } catch (e: ChromeLaunchException) {
            abortLaunchAttempt()
            throw e
        } catch (e: IllegalStateException) {
            abortLaunchAttempt()
            throw ChromeLaunchException("IllegalStateException while trying to launch chrome", e)
        } catch (e: IOException) {
            abortLaunchAttempt()
            throw ChromeLaunchException("IOException while trying to start chrome", e)
        } catch (e: Exception) {
            abortLaunchAttempt()
            throw e
        }
    }

    /**
     * Abort a single launch attempt.
     *
     * Only the process handle spawned by this attempt is destroyed. Process markers and temporary
     * context directories are preserved: a delegated browser — or another session's browser — may
     * still own this profile.
     */
    private fun abortLaunchAttempt() {
        val p = process
        process = null
        try {
            if (p != null && p.isAlive) {
                runCatching { p.inputStream.close() }
                p.destroyForcibly()
            }
        } catch (t: Throwable) {
            warnForClose(this, t)
        } finally {
            unregisterShutdownHookIfRegistered()
        }
    }

    /**
     * Checks if there's an existing healthy CDP endpoint for this profile.
     *
     * The reuse gate keys on "endpoint reachable and answering CDP" — either the endpoint
     * published in `<userDataDir>/DevToolsActivePort` or the recorded port file — not on the
     * recorded PID being alive, which is dead for a delegated launch.
     *
     * @return The port number if a healthy existing browser is found, 0 otherwise.
     */
    @Synchronized
    internal fun checkExistingChromeProcess(): Int {
        return try {
            val endpoint = findHealthyPublishedEndpoint()
            if (endpoint != null) {
                logger.info("Found valid existing Chrome process on port: {}", endpoint.port)
                val cdpUrl = endpoint.browserWebSocketUrl ?: readCdpUrl()
                if (cdpUrl != null) {
                    logger.info("Reusing existing Chrome process, CDP URL: {}", cdpUrl)
                } else {
                    logger.info("Reusing existing Chrome process, CDP URL file not found (port: {})", endpoint.port)
                }
                return adoptExistingEndpoint(endpoint)
            }

            val hasPortFile = browserFileSystem.readPort() != null
            val hasActivePortFile = Files.exists(
                userDataDir.resolve(CdpEndpointProbe.DEVTOOLS_ACTIVE_PORT_FILE_NAME)
            )
            if (hasPortFile || hasActivePortFile) {
                logger.warn("Found process markers for {} but no healthy CDP endpoint is answering, cleaning up invalid state", userDataDir)
                cleanupInvalidPortFile()
            }
            0
        } catch (e: Exception) {
            logger.warn("Failed to read existing port file: {}, cleaning up", e.message)
            runCatching { cleanupInvalidPortFile() }
            0
        }
    }

    /**
     * Discover a healthy CDP endpoint published for this profile, without touching markers.
     */
    internal fun findHealthyPublishedEndpoint(): CdpEndpointProbe.PublishedEndpoint? {
        return CdpEndpointProbe.findHealthyEndpoint(userDataDir, browserFileSystem.portPath)
    }

    private fun adoptExistingEndpoint(endpoint: CdpEndpointProbe.PublishedEndpoint): Int {
        endpoint.browserWebSocketUrl?.let { browserFileSystem.writeCdpUrl(it) }
        browserFileSystem.writePort(endpoint.port)
        return endpoint.port
    }

    /**
     * Reads the CDP WebSocket URL from the CDP URL file.
     *
     * @return The CDP URL if the file exists and is readable, null otherwise.
     */
    private fun readCdpUrl(): String? {
        return browserFileSystem.readCdpUrl()
    }

    /**
     * Checks if the given port is in use by attempting to connect to it.
     *
     * @param port The port number to check.
     * @return True if the port is in use, false otherwise.
     */
    fun isPortInUse(port: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 500)
                true // Successfully connected, port is in use
            }
        } catch (_: Exception) {
            false // Failed to connect, port is not in use
        }
    }

    /**
     * Checks if the Chrome process recorded in the PID file is still alive.
     *
     * @return True if the process is alive, false otherwise.
     */
    fun isProcessAlive(): Boolean {
        return try {
            val pid = browserFileSystem.readPid() ?: return false

            // Check if process with this PID is still running
            Runtimes.isProcessAlive(pid)
        } catch (e: Exception) {
            logger.debug("Failed to check process alive status: {}", e.message)
            false
        }
    }

    /**
     * Cleans up invalid port, PID, and CDP URL files when the associated process is no longer alive.
     *
     * @return Always returns 0 to indicate no valid port was found.
     */
    private fun cleanupInvalidPortFile(): Int {
        val result = browserFileSystem.cleanupInvalidProcessFiles()
        logger.debug("Cleaned up invalid port, PID, and CDP URL files for userDataDir: {}", userDataDir)
        return result
    }

    /**
     * Waits for DevTools server is upon chrome process.
     * Captures the full CDP WebSocket URL and saves it to file.
     *
     * @param process Chrome process.
     * @return DevTools listening port.
     * @throws ChromeLaunchException If timeout expired while waiting for a chrome process.
     */
    @Throws(ChromeLaunchException::class)
    private fun waitForDevToolsServer(process: Process): Int {
        val foundPort = AtomicInteger(0)
        val foundCdpUrl = AtomicReference<String?>(null)
        val processOutput = StringBuilder()
        val outputLock = Any()
        val readerStopped = AtomicBoolean(false)
        val charset = Charsets.UTF_8
        val readLineThread = Thread {
            try {
                BufferedReader(InputStreamReader(process.inputStream, charset)).use { reader ->
                    // Read until EOF, not just while the child process is alive: a buffered
                    // "DevTools listening on ..." line may arrive after the child exits.
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (readerStopped.get()) {
                            break
                        }
                        if (line.isBlank()) {
                            continue
                        }
                        // If chrome launched successfully, the output is like the following:
                        // 2025-09-16 23:16:03.247  INFO [Thread-2] a.p.p.b.d.c.ChromeLauncher - [output] - DevTools listening on ws://127.0.0.1:50658/devtools/browser/ab3ec7cd-f800-4cc7-9ea1-7d3563e30d7c
                        logger.info("[output] - $line")
                        val matcher = DEVTOOLS_LISTENING_LINE_PATTERN.matcher(line)
                        if (matcher.find() && matcher.groupCount() >= 2) {
                            val url = matcher.group(1) // Full WebSocket URL
                            val port = matcher.group(2).toInt() // Port number
                            foundCdpUrl.set(url)
                            foundPort.compareAndSet(0, port)

                            // Save CDP URL to file
                            try {
                                browserFileSystem.writeCdpUrl(url)
                                logger.info("CDP WebSocket URL saved: {}", url)
                            } catch (e: Exception) {
                                logger.warn("Failed to write CDP URL to file: {}", e.message)
                            }

                            break
                        }
                        synchronized(outputLock) {
                            processOutput.appendLine(line)
                        }
                    }
                }
            } catch (_: IOException) {
                // Stream closed while failing or stopping this attempt.
            }
        }
        readLineThread.isDaemon = true
        readLineThread.start()

        val deadlineNanos = System.nanoTime() + options.startupWaitTime.toNanos()
        var postExitDeadlineNanos = 0L
        try {
            while (System.nanoTime() < deadlineNanos) {
                if (foundPort.get() > 0) {
                    break
                }

                // Readiness must not depend solely on the child's stdout: a delegated Chromium
                // publishes DevToolsActivePort and keeps running after the spawned child exits.
                val endpoint = findHealthyPublishedEndpoint()
                if (endpoint != null) {
                    foundPort.compareAndSet(0, endpoint.port)
                    endpoint.browserWebSocketUrl?.let {
                        foundCdpUrl.set(it)
                        runCatching { browserFileSystem.writeCdpUrl(it) }
                    }
                    break
                }

                if (!process.isAlive) {
                    val exitCode = runCatching { process.exitValue() }.getOrNull()
                    if (exitCode != null && exitCode != 0) {
                        // A genuine launch failure: fail fast instead of waiting for a delegated handoff.
                        break
                    }
                    val now = System.nanoTime()
                    if (postExitDeadlineNanos == 0L) {
                        postExitDeadlineNanos = minOf(
                            deadlineNanos,
                            now + DELEGATED_ENDPOINT_GRACE_MILLIS * 1_000_000L
                        )
                    }
                    if (now >= postExitDeadlineNanos) {
                        break
                    }
                }

                try {
                    Thread.sleep(100)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    logger.error("Interrupted while waiting for devtools server, close it")
                    break
                }
            }
        } finally {
            val outputSnapshot = synchronized(outputLock) { processOutput.toString() }
            persistLastProcessOutput(outputSnapshot)
        }

        var port = foundPort.get()
        if (port == 0) {
            // Last chance: the endpoint may have been published just before/at the deadline.
            val endpoint = findHealthyPublishedEndpoint()
            if (endpoint != null) {
                endpoint.browserWebSocketUrl?.let { foundCdpUrl.set(it) }
                port = endpoint.port
            }
        }

        if (port == 0) {
            readerStopped.set(true)
            closeReadThread(process, readLineThread)
            val output = synchronized(outputLock) { processOutput.toString() }
            val isAlive = process.isAlive
            val exitValue = if (!isAlive) runCatching { process.exitValue() }.getOrNull() else null
            val delegatedStart = !isAlive && exitValue == 0
            val message = buildLaunchFailureMessage(isAlive, exitValue, output)
            logger.warn(message)
            throw ChromeLaunchException("$message | $userDataDir", delegatedStart = delegatedStart)
        }

        // Stop the reader from growing processOutput / logging once the endpoint is known.
        readerStopped.set(true)
        if (!process.isAlive) {
            closeReadThread(process, readLineThread)
        }

        val cdpUrl = foundCdpUrl.get()
        if (!cdpUrl.isNullOrBlank()) {
            runCatching { browserFileSystem.writeCdpUrl(cdpUrl) }
        }

        return port
    }

    private fun buildLaunchFailureMessage(isAlive: Boolean, exitValue: Int?, output: String): String {
        val exitText = exitValue?.toString() ?: "N/A"
        val profileLocked = output.contains("Opening in existing browser session") ||
            output.contains("正在现有的浏览器会话中打开")
        val reason = when {
            profileLocked -> "Chrome profile is locked by another process (existing browser session)"
            !isAlive && exitValue == 0 ->
                "Chrome process exited with code 0 but did not publish a reachable CDP endpoint"
            else -> "Failed to start chrome process. alive: $isAlive, exit code: $exitText"
        }
        return "$reason\nProcess output:>>>\n$output\n<<<"
    }

    private fun closeReadThread(process: Process, thread: Thread) {
        // Unblock a reader that may still be parked in readLine() and release the stream.
        runCatching { process.inputStream.close() }
        if (!thread.isAlive) {
            return
        }
        try {
            thread.join(options.threadWaitTime.toMillis())
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun logChromeFailedToStart() {
        val chromeCount = Runtimes.countSystemProcess("chrome")
        val edgeCount = Runtimes.countSystemProcess("msedge")
        val totalCount = chromeCount + edgeCount
        if (totalCount == 0) {
            logger.error("Failed to start browser, no browser process running in the system")
            logLastLaunchDetails()
            return
        }

        // val isSystemDefaultBrowser = userDataDir == AppPaths.SYSTEM_DEFAULT_BROWSER_DATA_DIR_PLACEHOLDER

        val scriptFileName = if (SystemUtils.IS_OS_WINDOWS) "kill-browsers.ps1" else "kill-browsers.sh"
        val scriptPath = AppPaths.SCRIPT_DIR.resolve(scriptFileName)
        if (scriptPath.notExists()) {
            val content = ResourceLoader.readString(scriptFileName)
            Files.write(scriptPath, content.toByteArray())
        }

        if (!SystemUtils.IS_OS_WINDOWS) {
            runCatching {
                val view = Files.getFileAttributeView(scriptPath, PosixFileAttributeView::class.java)
                if (view != null) {
                    val perms = view.readAttributes().permissions().toMutableSet()
                    perms.addAll(setOf(PosixFilePermission.OWNER_EXECUTE, PosixFilePermission.GROUP_EXECUTE))
                    view.setPermissions(perms)
                }
            }.onFailure { logger.warn("Failed to set execute permission for {} | {}", scriptPath.toUri(), it.message) }
        }

        val message = """

===============================================================================
!!!   FAILED TO START BROWSER   !!!
      Chrome processes: $chromeCount  |  Edge processes: $edgeCount

Run the script to kill browser processes and run the program again:

${scriptPath.toUri()}

===============================================================================

                    """.trimIndent()

        logger.warn(message)
        return
    }

    private fun logLastLaunchDetails() {
        try {
            val reportPath = browserFileSystem.launchReportPath
            val reportContent = browserFileSystem.readLaunchReport()
            if (!reportContent.isNullOrBlank()) {
                logger.warn("Last chrome launch report ({}):\n{}", reportPath, reportContent)
            } else {
                logger.warn("Last chrome launch report not found at {}", reportPath)
            }
        } catch (e: Exception) {
            logger.warn("Failed to read chrome launch report: {}", e.message)
        }

        val output = readLastProcessOutput().orEmpty()
        if (output.isNotBlank()) {
            logger.warn("Last chrome process output:\n{}", output)
        } else {
            logger.warn("Last chrome process output is empty")
        }
    }

    /**
     * Prepare user data dir.
     *
     * @throws IOException If failed to create user data dir.
     * */
    @Throws(IOException::class)
    private fun prepareUserDataDir() {
        try {
            browserFileSystem.prepareUserDataDir()
        } catch (e: OverlappingFileLockException) {
            logger.warn("OverlappingFileLockException, rethrow | {} | \n{}", userDataDir, e.brief())
            throw ChromeLaunchException("Failed to prepare user data dir", e)
        } catch (e: FileLockInterruptionException) {
            logger.warn("FileLockInterruptionException, rethrow | {} | \n{}", userDataDir, e.brief())
            Thread.currentThread().interrupt()
            throw ChromeLaunchException("Failed to prepare user data dir", e)
        }
    }

    private fun cleanUpContextFiles() {
        try {
            runCatching {
                chromeDestroyer.clearProcessMarkers()
                BrowserFiles.cleanUpContextTmpDir(temporaryUddExpiry)
                BrowserFiles.cleanOldestContextTmpDirs(ChromeDefaults.TEMP_UDD_KEEP_MIN_AGE, recentNToKeep)
            }.onFailure { warnForClose(this, it) }
        } catch (_: Throwable) {
            // ignored
        }
    }

    /**
     * Generates a comprehensive launch report after Chrome launch.
     *
     * @param chromeBinaryPath The path to the Chrome binary executable.
     * @param options The Chrome options used when launching the Chrome process.
     * @param port The port on which the DevTools is listening.
     * @param launchDuration The duration of the Chrome launch in milliseconds.
     */
    private fun generateLaunchReport(chromeBinaryPath: Path, options: ChromeOptions, port: Int, launchDuration: Long) {
        try {
            val reportData = buildLaunchReportData(chromeBinaryPath, options, port, launchDuration)

            // Write to both console and file
            val textReport = formatTextReport(reportData)
            logger.debug("Chrome Launch Report:\n{}", textReport)

            // Write JSON report to file
            val jsonReport = formatJsonReport(reportData)
            val reportPaths = browserFileSystem.writeLaunchReport(jsonReport)
            if (reportPaths != null) {
                logger.debug("Chrome launch report saved to: {}", reportPaths.first)
                logger.debug("Chrome launch history saved to: {}", reportPaths.second)
            }
        } catch (e: Exception) {
            logger.warn("Failed to generate launch report: {}", e.message)
        }
    }

    /**
     * Builds comprehensive launch report data.
     */
    private fun buildLaunchReportData(
        chromeBinaryPath: Path,
        options: ChromeOptions,
        port: Int,
        launchDuration: Long
    ): Map<String, Any> {
        val currentProcess = process
        val reportData = mutableMapOf<String, Any>()

        // Launch information
        val launchInfo = mutableMapOf<String, Any>()
        launchInfo["timestamp"] = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
        launchInfo["launchDuration"] = "${launchDuration}ms"
        launchInfo["devToolsPort"] = port
        launchInfo["userDataDirectory"] = userDataDir.toString()
        launchInfo["chromeBinary"] = chromeBinaryPath.toString()
        reportData["launchInfo"] = launchInfo

        // Process information
        val processInfo = mutableMapOf<String, Any>()
        processInfo["pid"] = currentProcess?.pid() ?: 0
        processInfo["isAlive"] = currentProcess?.isAlive() ?: false
        processInfo["supervisorProcess"] = this.options.supervisorProcess ?: "none"
        reportData["processInfo"] = processInfo

        // Chrome options
        val chromeOptionsInfo = mutableMapOf<String, Any>()
        chromeOptionsInfo["headless"] = options.headless
        chromeOptionsInfo["arguments"] = options.toList()
        chromeOptionsInfo["isSystemDefaultBrowser"] =
            userDataDir.startsWith(AppPaths.SYSTEM_DEFAULT_BROWSER_DATA_DIR_PLACEHOLDER)
        reportData["chromeOptions"] = chromeOptionsInfo

        // System information
        val systemInfo = mutableMapOf<String, Any>()

        // Operating system info
        val osInfo = mutableMapOf<String, Any>()
        osInfo["name"] = System.getProperty("os.name")
        osInfo["version"] = System.getProperty("os.version")
        osInfo["arch"] = System.getProperty("os.arch")
        osInfo["isWindows"] = SystemUtils.IS_OS_WINDOWS
        osInfo["hasGuiSupport"] = !Runtimes.hasOnlyHeadlessBrowser()
        systemInfo["os"] = osInfo

        // JVM information
        val jvmInfo = mutableMapOf<String, Any>()
        jvmInfo["version"] = System.getProperty("java.version")
        jvmInfo["vendor"] = System.getProperty("java.vendor")
        jvmInfo["home"] = System.getProperty("java.home")
        jvmInfo["maxMemory"] = "${Runtime.getRuntime().maxMemory() / 1024 / 1024}MB"
        jvmInfo["totalMemory"] = "${Runtime.getRuntime().totalMemory() / 1024 / 1024}MB"
        jvmInfo["freeMemory"] = "${Runtime.getRuntime().freeMemory() / 1024 / 1024}MB"
        systemInfo["jvm"] = jvmInfo

        // Encoding information
        val encodingInfo = mutableMapOf<String, Any>()
        encodingInfo["fileEncoding"] = Charset.defaultCharset().displayName()
        encodingInfo["charset"] = if (SystemUtils.IS_OS_WINDOWS) "GBK" else "UTF-8"
        systemInfo["encoding"] = encodingInfo

        reportData["systemInfo"] = systemInfo

        // File system information
        val fileSystemInfo = mutableMapOf<String, Any>()
        fileSystemInfo["portFilePath"] = browserFileSystem.portPath.toString()
        fileSystemInfo["pidFilePath"] = browserFileSystem.pidPath.toString()
        fileSystemInfo["userDataDirExists"] = Files.exists(userDataDir)
        fileSystemInfo["userDataDirSize"] = browserFileSystem.getUserDataDirSize()
        reportData["fileSystem"] = fileSystemInfo

        // Performance information
        val performanceInfo = mutableMapOf<String, Any>()
        performanceInfo["startupWaitTime"] = this.options.startupWaitTime.toString()
        performanceInfo["shutdownWaitTime"] = this.options.shutdownWaitTime.toString()
        performanceInfo["threadWaitTime"] = this.options.threadWaitTime.toString()
        val chromeCount = Runtimes.countSystemProcess("chrome")
        val edgeCount = Runtimes.countSystemProcess("msedge")
        performanceInfo["systemChromeProcessCount"] = chromeCount
        performanceInfo["systemEdgeProcessCount"] = edgeCount
        performanceInfo["systemBrowserProcessCount"] = chromeCount + edgeCount
        reportData["performance"] = performanceInfo

        return reportData
    }

    /**
     * Formats the report data as human-readable text.
     */
    private fun formatTextReport(data: Map<String, Any>): String {
        val report = StringBuilder()
        report.appendLine("Chrome Launch Report")
        report.appendLine("=".repeat(50))

        @Suppress("UNCHECKED_CAST")
        val launchInfo = data["launchInfo"] as Map<String, Any>
        report.appendLine("Launch Time: ${launchInfo["timestamp"]}")
        report.appendLine("Duration: ${launchInfo["launchDuration"]}")
        report.appendLine("DevTools Port: ${launchInfo["devToolsPort"]}")
        report.appendLine("Chrome Binary: ${launchInfo["chromeBinary"]}")
        report.appendLine("User Data Dir: ${launchInfo["userDataDirectory"]}")

        @Suppress("UNCHECKED_CAST")
        val processInfo = data["processInfo"] as Map<String, Any>
        report.appendLine("Process ID: ${processInfo["pid"]}")
        report.appendLine("Process Alive: ${processInfo["isAlive"]}")

        @Suppress("UNCHECKED_CAST")
        val chromeOptions = data["chromeOptions"] as Map<String, Any>
        report.appendLine("Headless Mode: ${chromeOptions["headless"]}")
        @Suppress("UNCHECKED_CAST")
        val args = chromeOptions["arguments"] as List<String>
        report.appendLine("Arguments: ${args.joinToString(" ")}")

        report.appendLine("=".repeat(50))
        return report.toString()
    }

    /**
     * Formats the report data as JSON.
     */
    private fun formatJsonReport(data: Map<String, Any>): String {
        return prettyPulsarObjectMapper().writeValueAsString(data)
    }


    /**
     * Writes the launch arguments to a separate file, with each argument on its own line.
     *
     * @param executable The chrome executable path.
     * @param arguments The list of arguments used to launch chrome.
     */
    private fun writeLaunchArgumentsToFile(executable: String, arguments: List<String>): Path? {
        return browserFileSystem.writeLaunchArguments(executable, arguments)?.also {
            logger.debug("Chrome launch arguments saved to: {}", it)
        }
    }

    private fun persistLastProcessOutput(output: String) {
        lastChromeProcessOutput = output
        browserFileSystem.writeLastProcessOutput(output)
    }

    private fun readLastProcessOutput(): String? {
        return try {
            browserFileSystem.readLastProcessOutput() ?: lastChromeProcessOutput
        } catch (e: Exception) {
            logger.warn("Failed to read chrome process output file: {}", e.message)
            lastChromeProcessOutput
        }
    }
}
