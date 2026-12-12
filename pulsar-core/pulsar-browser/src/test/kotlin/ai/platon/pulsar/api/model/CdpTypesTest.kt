package ai.platon.pulsar.api.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * Issue #20: the CDP transport mode is parsed leniently and the endpoint defaults are stable,
 * so capabilities (not engine names) drive transport selection.
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("CDP transport modes and endpoints are parsed leniently")
class CdpTypesTest {

    @Test
    @DisplayName("transport mode names are case- and separator-insensitive")
    fun transportModeNamesAreLenient() {
        assertEquals(CdpTransportMode.HTTP, CdpTransportMode.fromStringOrNull("http"))
        assertEquals(CdpTransportMode.BROWSER_WS, CdpTransportMode.fromStringOrNull(" Browser-WS "))
        assertEquals(CdpTransportMode.BROWSER_WS_FLATTEN, CdpTransportMode.fromStringOrNull("browser-ws-flatten"))
        assertEquals(CdpTransportMode.BROWSER_WS_FLATTEN, CdpTransportMode.fromStringOrNull("BROWSER_WS_FLATTEN"))
    }

    @Test
    @DisplayName("an unknown or blank mode is not a silent fallback")
    fun unknownModesReturnNull() {
        assertNull(CdpTransportMode.fromStringOrNull(null))
        assertNull(CdpTransportMode.fromStringOrNull(""))
        assertNull(CdpTransportMode.fromStringOrNull("   "))
        assertNull(CdpTransportMode.fromStringOrNull("chrome"))
    }

    @Test
    @DisplayName("an endpoint derives host and port from a browser web socket URL")
    fun anEndpointDerivesHostAndPort() {
        val endpoint = CdpEndpoint.of("ws://127.0.0.1:9222/devtools/browser/abc")

        assertEquals("127.0.0.1", endpoint.host)
        assertEquals(9222, endpoint.port)
        assertEquals(CdpTransportMode.BROWSER_WS, endpoint.transportMode)
    }

    @Test
    @DisplayName("a host/port endpoint keeps the HTTP transport by default")
    fun aHostPortEndpointDefaultsToHttp() {
        val endpoint = CdpEndpoint.of("localhost", 9333)

        assertEquals("localhost", endpoint.host)
        assertEquals(9333, endpoint.port)
        assertEquals(CdpTransportMode.HTTP, endpoint.transportMode)
        assertNull(endpoint.browserWebSocketUrl)
    }
}
