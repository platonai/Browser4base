package ai.platon.pulsar.chrome

import org.slf4j.LoggerFactory
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64

/**
 * Discovers and probes the CDP endpoint a browser publishes for a user data directory.
 *
 * Chromium (including delegated / relayed starts) writes `<userDataDir>/DevToolsActivePort`
 * whose first line is the DevTools port and whose second line is the browser-level WebSocket
 * path (`/devtools/browser/<uuid>`). A healthy browser answers `/json/version`, or — for
 * WebSocket-only remote debugging — accepts a WebSocket upgrade on that path.
 */
internal object CdpEndpointProbe {
    private val logger = LoggerFactory.getLogger(CdpEndpointProbe::class.java)

    const val DEVTOOLS_ACTIVE_PORT_FILE_NAME = "DevToolsActivePort"
    const val DEFAULT_PROBE_TIMEOUT_MS = 800

    private const val LOOPBACK_HOST = "127.0.0.1"

    data class PublishedEndpoint(
        val port: Int,
        val browserWsPath: String? = null
    ) {
        val browserWebSocketUrl: String?
            get() = browserWsPath?.takeIf { it.startsWith("/") }?.let { "ws://$LOOPBACK_HOST:$port$it" }
    }

    /**
     * Read the published endpoint from `<userDataDir>/DevToolsActivePort`.
     */
    fun readDevToolsActivePort(userDataDir: Path): PublishedEndpoint? {
        return readDevToolsActivePortFile(userDataDir.resolve(DEVTOOLS_ACTIVE_PORT_FILE_NAME))
    }

    fun readDevToolsActivePortFile(file: Path): PublishedEndpoint? {
        return try {
            if (!Files.isRegularFile(file)) {
                return null
            }
            val lines = Files.readAllLines(file)
            val port = lines.getOrNull(0)?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val wsPath = lines.getOrNull(1)?.trim()?.takeIf { it.startsWith("/") }
            PublishedEndpoint(port, wsPath)
        } catch (e: Exception) {
            logger.debug("Failed to read DevToolsActivePort file {} | {}", file, e.message)
            null
        }
    }

    fun readPortFile(portFile: Path): PublishedEndpoint? {
        return try {
            if (!Files.isRegularFile(portFile)) {
                return null
            }
            val port = Files.readString(portFile).trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            PublishedEndpoint(port)
        } catch (e: Exception) {
            logger.debug("Failed to read port file {} | {}", portFile, e.message)
            null
        }
    }

    /**
     * Find a healthy published endpoint for the profile.
     *
     * `<userDataDir>/DevToolsActivePort` is authoritative; the launcher-owned port file is used
     * as a fallback. A port only counts as healthy when it actually answers CDP.
     */
    fun findHealthyEndpoint(
        userDataDir: Path,
        portFile: Path? = null,
        timeoutMs: Int = DEFAULT_PROBE_TIMEOUT_MS
    ): PublishedEndpoint? {
        val active = readDevToolsActivePort(userDataDir)
        if (active != null && probe(active.port, active.browserWsPath, timeoutMs)) {
            return active
        }

        if (portFile != null) {
            val recorded = readPortFile(portFile)
            if (recorded != null && probe(recorded.port, null, timeoutMs)) {
                val wsPath = active?.takeIf { it.port == recorded.port }?.browserWsPath
                return PublishedEndpoint(recorded.port, wsPath)
            }
        }

        return null
    }

    /**
     * Verify that [port] answers CDP. Tries `/json/version` first, then a WebSocket upgrade
     * handshake on [browserWsPath] when the HTTP discovery endpoint is unavailable.
     *
     * When [browserWsPath] is provided, the browser WebSocket path reported by `/json/version`
     * must match it, otherwise a stale `DevToolsActivePort` whose port was later reused by a
     * different browser instance is rejected.
     */
    fun probe(port: Int, browserWsPath: String? = null, timeoutMs: Int = DEFAULT_PROBE_TIMEOUT_MS): Boolean {
        if (port <= 0 || port > 65535) {
            return false
        }
        val versionBody = fetchVersionBody(port, timeoutMs)
        if (versionBody != null) {
            val hasCdp = versionBody.contains("webSocketDebuggerUrl") || versionBody.contains("\"Browser\"")
            if (!hasCdp) {
                return false
            }
            if (browserWsPath != null) {
                val reportedUrl = WEB_SOCKET_DEBUGGER_URL_PATTERN.find(versionBody)?.groupValues?.getOrNull(1)
                if (reportedUrl != null && !reportedUrl.endsWith(browserWsPath)) {
                    logger.debug(
                        "CDP endpoint on port {} reports {}, which does not match published path {}",
                        port, reportedUrl, browserWsPath
                    )
                    return false
                }
            }
            return true
        }
        if (browserWsPath != null && browserWsPath.startsWith("/")) {
            return webSocketHandshakeProbe(port, browserWsPath, timeoutMs)
        }
        return false
    }

    private val WEB_SOCKET_DEBUGGER_URL_PATTERN = Regex("\"webSocketDebuggerUrl\"\\s*:\\s*\"([^\"]+)\"")

    private fun fetchVersionBody(port: Int, timeoutMs: Int): String? {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(LOOPBACK_HOST, port), timeoutMs)
                socket.soTimeout = timeoutMs
                val request = "GET /json/version HTTP/1.1\r\n" +
                    "Host: $LOOPBACK_HOST:$port\r\n" +
                    "Connection: close\r\n\r\n"
                socket.getOutputStream().apply {
                    write(request.toByteArray(Charsets.US_ASCII))
                    flush()
                }

                val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                val statusLine = reader.readLine() ?: return null
                if (!statusLine.contains(" 200 ")) {
                    return null
                }

                var line: String? = reader.readLine()
                while (!line.isNullOrEmpty()) {
                    line = reader.readLine()
                }

                val body = StringBuilder()
                while (body.length < 64 * 1024) {
                    val bodyLine = reader.readLine() ?: break
                    body.append(bodyLine)
                }
                body.toString()
            }
        } catch (e: Exception) {
            logger.trace("HTTP CDP probe failed on port {} | {}", port, e.message)
            null
        }
    }

    private fun webSocketHandshakeProbe(port: Int, path: String, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(LOOPBACK_HOST, port), timeoutMs)
                socket.soTimeout = timeoutMs
                val key = Base64.getEncoder().encodeToString("pulsar-cdp-probe".toByteArray(Charsets.US_ASCII))
                val request = "GET $path HTTP/1.1\r\n" +
                    "Host: $LOOPBACK_HOST:$port\r\n" +
                    "Upgrade: websocket\r\n" +
                    "Connection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: $key\r\n" +
                    "Sec-WebSocket-Version: 13\r\n\r\n"
                socket.getOutputStream().apply {
                    write(request.toByteArray(Charsets.US_ASCII))
                    flush()
                }

                val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val statusLine = reader.readLine() ?: return false
                statusLine.contains(" 101 ")
            }
        } catch (e: Exception) {
            logger.trace("WebSocket CDP probe failed on port {} path {} | {}", port, path, e.message)
            false
        }
    }
}
