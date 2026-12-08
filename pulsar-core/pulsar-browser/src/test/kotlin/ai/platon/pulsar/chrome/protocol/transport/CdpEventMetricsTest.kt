package ai.platon.pulsar.chrome.protocol.transport

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/**
 * The registry-independent counter a product can expose; every drop must be visible here even
 * when the log report is rate-limited.
 */
class CdpEventMetricsTest {

    @Test
    fun `every recorded drop increments the process-wide counter`() {
        val before = CdpEventMetrics.droppedEvents

        repeat(3) { CdpEventMetrics.recordDroppedEvent() }

        assertEquals(before + 3, CdpEventMetrics.droppedEvents)
    }
}
