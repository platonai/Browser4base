package ai.platon.pulsar.chrome.protocol.transport

import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The reporter is what turns "one dropped event per missing field" into "one log line per
 * minute" — the counts stay lossless, the reports do not. A CDP client that drives more than
 * Chrome needs that: moli omits `Network.request.initialPriority` on every request, and a stack
 * trace per occurrence buried the failures that actually mattered.
 */
class EventDecodeFailureReporterTest {

    @Test
    fun `the first drop of a key is reportable and the rest inside the window are not`() {
        var now = 0L
        val reporter = reporter({ now })

        assertTrue(reporter.record("Network.requestWillBeSent:initialPriority"))
        assertEquals(1, reporter.count("Network.requestWillBeSent:initialPriority"))

        now = 1_000
        assertFalse(reporter.record("Network.requestWillBeSent:initialPriority"))
        assertEquals(2, reporter.count("Network.requestWillBeSent:initialPriority"))
        assertFalse(reporter.record("Network.requestWillBeSent:initialPriority"))
        assertEquals(3, reporter.count("Network.requestWillBeSent:initialPriority"))

        now = 59_999
        assertFalse(reporter.record("Network.requestWillBeSent:initialPriority"))

        now = 60_000
        assertTrue(reporter.record("Network.requestWillBeSent:initialPriority"), "a new window may report")

        assertEquals(5, reporter.totalDropped)
    }

    @Test
    fun `keys are independent so one noisy field cannot silence another`() {
        var now = 0L
        val reporter = reporter({ now })

        assertTrue(reporter.record("Network.requestWillBeSent:initialPriority"))
        assertTrue(reporter.record("Network.requestWillBeSent:referrerPolicy"))
        assertTrue(reporter.record("Page.loadEventFired"))

        val stats = reporter.snapshot()
        assertEquals(1, stats["Network.requestWillBeSent:initialPriority"])
        assertEquals(1, stats["Network.requestWillBeSent:referrerPolicy"])
        assertEquals(1, stats["Page.loadEventFired"])
        assertEquals(3, reporter.totalDropped)
    }

    @Test
    fun `the counter is lossless even when every report is suppressed`() {
        var now = 0L
        val reporter = reporter({ now })

        val reportable = (1..1_000).count { reporter.record("event:field") }

        assertEquals(1, reportable)
        assertEquals(1_000, reporter.totalDropped)
        assertEquals(1_000, reporter.count("event:field"))
    }

    @Test
    fun `the throttle is shared across dispatchers so a new connection does not re-report the same key`() {
        var now = 0L
        val shared = ConcurrentHashMap<String, Long>()
        val first = EventDecodeFailureReporter(60_000, { now }, shared)
        val second = EventDecodeFailureReporter(60_000, { now }, shared)

        assertTrue(first.record("Network.requestWillBeSent:initialPriority"))

        now = 1_000
        assertFalse(
            second.record("Network.requestWillBeSent:initialPriority"),
            "another CDP connection must not repeat the report inside the same window"
        )
        assertEquals(
            1, second.count("Network.requestWillBeSent:initialPriority"),
            "the second dispatcher still counts what it lost"
        )

        now = 60_000
        assertTrue(
            second.record("Network.requestWillBeSent:initialPriority"),
            "the shared window has expired, so a later connection may report again"
        )
    }

    @Test
    fun `reporters created with the default constructor share the process-wide window`() {
        var now = 0L
        EventDecodeFailureReporter.sharedLastWarnAt.clear()
        try {
            val first = EventDecodeFailureReporter(60_000, { now })
            val second = EventDecodeFailureReporter(60_000, { now })

            assertTrue(first.record("Page.javascriptDialogOpening:type"))
            assertFalse(second.record("Page.javascriptDialogOpening:type"))
        } finally {
            EventDecodeFailureReporter.sharedLastWarnAt.clear()
        }
    }

    private fun reporter(clock: () -> Long) =
        EventDecodeFailureReporter(60_000, clock, ConcurrentHashMap())
}
