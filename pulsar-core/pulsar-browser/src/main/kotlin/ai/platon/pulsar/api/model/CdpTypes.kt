package ai.platon.pulsar.api.model

import java.net.URI

/**
 * The CDP transport mode of a browser engine (issue #20).
 *
 * Selection is capability-based — a caller configures `browser.cdp.transport` or the engine
 * provider declares a default — never an engine-name check.
 */
enum class CdpTransportMode {
    /** Chromium today: HTTP discovery endpoints plus one WebSocket per page. */
    HTTP,

    /** Browser-level WebSocket discovery plus one WebSocket per page. */
    BROWSER_WS,

    /**
     * One browser-level WebSocket for everything: discovery, `Target.attachToTarget(flatten)`
     * and page commands carrying the returned `sessionId`. Required by engines whose targets
     * are connection-scoped and which serve no per-page socket (lightpanda `serve`).
     */
    BROWSER_WS_FLATTEN;

    companion object {
        /**
         * Parse a transport mode case-insensitively.
         *
         * Accepts the historical hyphenated spelling as well (`browser-ws-flatten`), because
         * configuration files are hand-written.
         *
         * @return the mode, or `null` when [name] is blank/unknown.
         */
        @JvmStatic
        fun fromStringOrNull(name: String?): CdpTransportMode? {
            val normalized = name?.trim()?.replace('-', '_')?.uppercase() ?: return null
            if (normalized.isEmpty()) {
                return null
            }
            return entries.firstOrNull { it.name == normalized }
        }
    }
}

/**
 * A minimal description of a CDP endpoint, independent of how it was discovered.
 *
 * @property host The endpoint host.
 * @property port The endpoint port.
 * @property browserWebSocketUrl The browser-level WebSocket URL, when known.
 * @property externalKey A stable, caller-chosen key for an attached browser.
 * @property transportMode The requested [CdpTransportMode].
 */
data class CdpEndpoint(
    val host: String,
    val port: Int,
    val browserWebSocketUrl: String? = null,
    val externalKey: String? = null,
    val transportMode: CdpTransportMode = CdpTransportMode.HTTP,
) {
    companion object {
        private const val DEFAULT_HOST = "127.0.0.1"
        private const val DEFAULT_PORT = 9222

        /** Build an endpoint from a browser-level WebSocket URL. */
        @JvmStatic
        fun of(browserWebSocketUrl: String, transportMode: CdpTransportMode = CdpTransportMode.BROWSER_WS): CdpEndpoint {
            val uri = runCatching { URI.create(browserWebSocketUrl.trim()) }.getOrNull()
            val host = uri?.host?.takeIf { it.isNotBlank() } ?: DEFAULT_HOST
            val port = uri?.port?.takeIf { it > 0 } ?: DEFAULT_PORT
            return CdpEndpoint(host, port, browserWebSocketUrl.trim(), null, transportMode)
        }

        /** Build an endpoint from a host and port (HTTP discovery). */
        @JvmStatic
        fun of(host: String, port: Int, transportMode: CdpTransportMode = CdpTransportMode.HTTP): CdpEndpoint =
            CdpEndpoint(host, port, null, null, transportMode)
    }
}
