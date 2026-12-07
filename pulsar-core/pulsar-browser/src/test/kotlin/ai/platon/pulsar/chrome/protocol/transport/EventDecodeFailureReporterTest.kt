package ai.platon.pulsar.chrome.protocol.transport

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The reporter is what turns "one dropped event per missing field" into "one log line per
 * minute" — the counts stay lossless, the reports do not. A CDP client that drives more than
 * Chrome needs that: moli omits `Network.Request.initialPriority` on every request, and a stack
 * trace per occurrence buried the failures that actually mattered.
 */
class EventDecodeFailureReporterTest {

    @Test
    fun `the first drop of a key is reportable and the rest inside the window are not`() {
        var now = 0L
        val reporter = EventDecodeFailureReporter(warnIntervalMillis = 60_000, clock = { now })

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
        val reporter = EventDecodeFailureReporter(warnIntervalMillis = 60_000, clock = { now })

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
        val reporter = EventDecodeFailureReporter(warnIntervalMillis = 60_000, clock = { now })

        val reportable = (1..1_000).count { reporter.record("event:field") }

        assertEquals(1, reportable)
        assertEquals(1_000, reporter.totalDropped)
        assertEquals(1_000, reporter.count("event:field"))
    }
}
