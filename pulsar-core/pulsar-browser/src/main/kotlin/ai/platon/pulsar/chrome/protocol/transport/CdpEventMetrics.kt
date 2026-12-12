package ai.platon.pulsar.chrome.protocol.transport

import java.util.concurrent.atomic.AtomicLong

/**
 * Process-wide observability for CDP events that could not be decoded.
 *
 * [ChromeDevToolsImpl.numDroppedEvents] counts the same losses, but in the transport's own
 * Codahale registry (`SharedMetricRegistries`), which the product's `/api/system/status` and
 * `/api/doctor/metrics` do not read — those surfaces read `MetricsSystem.reg`. This object is the
 * registry-independent source a product can expose (Browser4 publishes it as `droppedCdpEvents`).
 *
 * The counter is incremented for **every** drop, including the ones whose log report is
 * rate-limited, so the loss is never invisible.
 *
 * When `metrics.enabled` is true, `cdp.event.dropped.<event>` (`CdpMetrics`) breaks the same
 * loss down by event name; the sum of those meters mirrors this total.
 */
object CdpEventMetrics {
    private val dropped = AtomicLong()

    /** Total CDP events dropped since the process started. */
    val droppedEvents: Long get() = dropped.get()

    /** Record one event that failed to decode and was dropped. */
    internal fun recordDroppedEvent() {
        dropped.incrementAndGet()
    }
}
