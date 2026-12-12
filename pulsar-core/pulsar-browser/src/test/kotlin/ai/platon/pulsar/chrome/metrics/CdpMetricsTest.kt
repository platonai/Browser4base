package ai.platon.pulsar.chrome.metrics

import ai.platon.pulsar.chrome.util.CDPReturnError
import ai.platon.pulsar.chrome.util.ChromeRPCException
import com.codahale.metrics.MetricRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.CompletableFuture

/**
 * Issue #16: call-level metrics must be opt-in, paired, and leak-free on every exit path.
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("CDP call metrics record calls, errors, cancellation and retries")
class CdpMetricsTest {

    private val registry = MetricRegistry()

    @BeforeEach
    fun setUp() {
        CdpMetrics.uninstall()
    }

    @AfterEach
    fun tearDown() {
        CdpMetrics.uninstall()
    }

    @Test
    @DisplayName("a normal call pairs duration and total and returns inflight to zero")
    fun normalCallPairsDurationAndTotal() = runBlocking {
        CdpMetrics.install(registry)

        val result = CdpMetrics.measure("Page.navigate") { "ok" }

        assertEquals("ok", result)
        assertEquals(1, registry.timer("cdp.call.duration.Page.navigate").count)
        assertEquals(1, registry.meter("cdp.call.total.Page.navigate").count)
        assertEquals(0, CdpMetrics.inflight)
        assertTrue(registry.meters.keys.none { it.startsWith("cdp.call.errors") })
    }

    @Test
    @DisplayName("inflight reflects a suspended call and returns to zero after it completes")
    fun inflightReflectsSuspendedCall() = runBlocking {
        CdpMetrics.install(registry)
        val gate = CompletableFuture<Unit>()

        val job = launch(Dispatchers.Default) {
            CdpMetrics.measure("Page.navigate") { gate.get() }
        }
        try {
            awaitInflight(1)
            assertEquals(1, (registry.gauges["cdp.inflight"]?.value as Number).toInt())

            gate.complete(Unit)
            job.join()

            assertEquals(0, CdpMetrics.inflight)
            assertEquals(1, registry.meter("cdp.call.total.Page.navigate").count)
        } finally {
            CdpMetrics.uninstall()
        }
    }

    @Test
    @DisplayName("a throwing call records its code and still returns inflight to zero")
    fun throwingCallRecordsError() {
        CdpMetrics.install(registry)
        val failure = CDPReturnError(-32000, null, "Could not find node", "Could not find node")

        val thrown = assertThrows<CDPReturnError> {
            runBlocking {
                CdpMetrics.measure("DOM.querySelector") { throw failure }
            }
        }

        assertSame(failure, thrown)
        assertEquals("DOM.querySelector", failure.cdpMethod)
        assertEquals(1, registry.timer("cdp.call.duration.DOM.querySelector").count)
        assertEquals(1, registry.meter("cdp.call.total.DOM.querySelector").count)
        assertEquals(1, registry.meter("cdp.call.errors.DOM.querySelector.-32000").count)
        assertEquals(0, CdpMetrics.inflight)
    }

    @Test
    @DisplayName("a cancelled call counts as a call, not as an error, and leaves inflight at zero")
    fun cancelledCallIsNotAnError() = runBlocking {
        CdpMetrics.install(registry)

        val job = launch(Dispatchers.Default) {
            CdpMetrics.measure("Page.navigate") { awaitCancellation() }
        }
        awaitInflight(1)
        job.cancelAndJoin()

        assertEquals(0, CdpMetrics.inflight)
        assertEquals(1, registry.timer("cdp.call.duration.Page.navigate").count)
        assertEquals(1, registry.meter("cdp.call.total.Page.navigate").count)
        assertTrue(registry.meters.keys.none { it.startsWith("cdp.call.errors") })
    }

    @Test
    @DisplayName("retries and dropped events are metered, a null retry method is ignored")
    fun retriesAndDroppedEventsAreMetered() {
        CdpMetrics.install(registry)

        CdpMetrics.recordRetry("Page.navigate")
        CdpMetrics.recordRetry(null)
        CdpMetrics.recordDroppedEvent("Network.responseReceived")

        assertEquals(1, registry.meter("cdp.call.retries.Page.navigate").count)
        assertEquals(1, registry.meter("cdp.event.dropped.Network.responseReceived").count)
    }

    @Test
    @DisplayName("the addEventListener variant is metered under its own family")
    fun eventListenerVariantIsMetered() {
        CdpMetrics.install(registry)

        val listener = CdpMetrics.measureEventListener("Page.loadEventFired") { "listener" }

        assertEquals("listener", listener)
        assertEquals(1, registry.timer("cdp.event.subscribe.duration.Page.loadEventFired").count)
        assertEquals(1, registry.meter("cdp.event.subscribe.total.Page.loadEventFired").count)
        // A subscription is not a wire round trip, so it stays out of the call family.
        assertTrue(registry.meters.keys.none { it.startsWith("cdp.call.total") })
        assertEquals(0, CdpMetrics.inflight)
    }

    @Test
    @DisplayName("without an installed registry nothing is recorded")
    fun disabledPathRecordsNothing() {
        val result = runBlocking { CdpMetrics.measure("Page.navigate") { "ok" } }

        assertEquals("ok", result)
        assertTrue(registry.metrics.isEmpty())
        assertEquals(0, CdpMetrics.inflight)
    }

    @Test
    @DisplayName("uninstall stops recording without disturbing the previous counts")
    fun uninstallStopsRecording() = runBlocking {
        CdpMetrics.install(registry)
        CdpMetrics.measure("Page.navigate") { "ok" }
        CdpMetrics.uninstall()

        CdpMetrics.measure("Page.navigate") { "ok" }
        CdpMetrics.recordRetry("Page.navigate")

        assertEquals(1, registry.meter("cdp.call.total.Page.navigate").count)
        assertTrue(registry.meters.keys.none { it.startsWith("cdp.call.retries") })
    }

    @Test
    @DisplayName("a timeout is an error, not a silent cancellation")
    fun timeoutIsAnError() {
        CdpMetrics.install(registry)

        assertThrows<TimeoutCancellationException> {
            runBlocking {
                withTimeout(50) {
                    CdpMetrics.measure("Page.navigate") { delay(2_000) }
                }
            }
        }

        assertEquals(1, registry.meter("cdp.call.errors.Page.navigate.timeout").count)
        assertEquals(1, registry.meter("cdp.call.total.Page.navigate").count)
        assertEquals(0, CdpMetrics.inflight)
    }

    @Test
    @DisplayName("a driver exception without a protocol code is named after its type")
    fun driverExceptionWithoutCodeIsNamedByType() {
        CdpMetrics.install(registry)
        val failure = ChromeRPCException("no code")

        val thrown = assertThrows<ChromeRPCException> {
            runBlocking {
                CdpMetrics.measure("Page.navigate") { throw failure }
            }
        }

        assertSame(failure, thrown)
        assertEquals(1, registry.meter("cdp.call.errors.Page.navigate.ChromeRPCException").count)
        assertEquals("Page.navigate", failure.cdpMethod)
    }

    @Test
    @DisplayName("names that are not CDP methods are folded into a single bucket")
    fun externalNamesAreFoldedIntoOther() = runBlocking {
        CdpMetrics.install(registry)

        CdpMetrics.measure("../../etc/passwd") { "ok" }
        CdpMetrics.recordDroppedEvent("not a cdp name")

        assertEquals(1, registry.meter("cdp.call.total.other").count)
        assertEquals(1, registry.meter("cdp.event.dropped.other").count)
    }

    @Test
    @DisplayName("install is reference counted so one owner cannot disable another")
    fun installIsReferenceCounted() {
        CdpMetrics.install(registry)
        CdpMetrics.install(registry)
        CdpMetrics.uninstall(registry)

        assertTrue(CdpMetrics.isEnabled)

        CdpMetrics.uninstall(registry)

        assertFalse(CdpMetrics.isEnabled)
    }

    private suspend fun awaitInflight(expected: Int) {
        withTimeout(2_000) {
            while (CdpMetrics.inflight != expected) {
                delay(10)
            }
        }
    }
}
