package ai.platon.pulsar.chrome.protocol.transport

import java.util.concurrent.ConcurrentHashMap

/**
 * Counts CDP events that could not be decoded and rate-limits how often they are reported.
 *
 * A CDP event whose payload lacks a schema-required field fails deserialization for the whole
 * event. That is **expected** protocol drift when the client drives more than Chrome: moli 1.1.28
 * omits `Network.Request.initialPriority`, and every occurrence used to log a full stack trace
 * (3282 in one crawl session), hiding the failures that actually mattered.
 *
 * The rule here is "lose the event, not the stream": the count is lossless, the report is not —
 * the first occurrence per key is log-worthy, then at most one per [warnIntervalMillis].
 *
 * Keys are `<event>:<missingField>` (or just the event name when the failure is not a missing
 * field), so one noisy field cannot silence the report for another.
 *
 * Every CDP connection has its own dispatcher, so the "when did we last warn" state is **shared
 * across dispatchers** by default: a two-context crawl used to print one line per connection for
 * the same key. The counters stay per dispatcher, so each connection still knows what it lost.
 *
 * @property warnIntervalMillis minimum spacing between two log-worthy reports for the same key
 * @property clock the clock, injectable so the rate limit is testable without sleeping
 * @property lastWarnAt the shared throttle state; pass a private map to isolate a test
 */
internal class EventDecodeFailureReporter(
    private val warnIntervalMillis: Long = DEFAULT_WARN_INTERVAL_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val lastWarnAt: ConcurrentHashMap<String, Long> = sharedLastWarnAt,
) {
    private val counts = ConcurrentHashMap<String, Long>()

    /** Total number of dropped events since the dispatcher was created. */
    val totalDropped: Long get() = counts.values.sum()

    /** Dropped-event counts by key, sorted for stable diagnostics. */
    fun snapshot(): Map<String, Long> = counts.toSortedMap()

    /** How many events were dropped under [key]. */
    fun count(key: String): Long = counts[key] ?: 0L

    /**
     * Record one dropped event.
     *
     * @return `true` when this occurrence should be logged (the first for [key], then at most
     * once per [warnIntervalMillis]); `false` when it is only counted.
     */
    fun record(key: String): Boolean {
        counts.merge(key, 1L, Long::plus)
        val now = clock()
        val previous = lastWarnAt.putIfAbsent(key, now)
        if (previous == null) {
            return true
        }
        if (now - previous < warnIntervalMillis) {
            return false
        }
        // A concurrent burst must log once, not once per thread.
        return lastWarnAt.replace(key, previous, now)
    }

    companion object {
        /** One report per key per minute: enough to notice, never enough to flood. */
        const val DEFAULT_WARN_INTERVAL_MILLIS = 60_000L

        /**
         * The throttle state shared by every dispatcher on the JVM.
         *
         * A dispatcher is created per CDP connection, so a per-instance window would still print
         * one line per tab/context for the same undecodable event. Sharing only the timestamps
         * keeps the per-connection counters intact.
         */
        internal val sharedLastWarnAt = ConcurrentHashMap<String, Long>()
    }
}
