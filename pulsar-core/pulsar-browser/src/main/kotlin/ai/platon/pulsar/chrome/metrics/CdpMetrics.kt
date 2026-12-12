package ai.platon.pulsar.chrome.metrics

import ai.platon.pulsar.chrome.util.CDPReturnError
import ai.platon.pulsar.chrome.util.ChromeDriverException
import ai.platon.pulsar.chrome.util.ChromeRPCException
import ai.platon.pulsar.common.getLogger
import com.codahale.metrics.Gauge
import com.codahale.metrics.Meter
import com.codahale.metrics.MetricRegistry
import com.codahale.metrics.Timer
import kotlinx.coroutines.TimeoutCancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

/**
 * Call-level observability for CDP, process wide.
 *
 * Codahale has no tag support, so the dimensions are flattened into the metric name:
 *
 * | Metric | Type | Dimension |
 * |---|---|---|
 * | `cdp.call.duration.<method>` | Timer | `method` |
 * | `cdp.call.total.<method>` | Meter | `method` |
 * | `cdp.call.errors.<method>.<code>` | Meter | `method`, `code` |
 * | `cdp.call.retries.<method>` | Meter | `method` |
 * | `cdp.inflight` | Gauge | — |
 * | `cdp.event.dropped.<event>` | Meter | `event` |
 *
 * All names are `shared=true`: the counters are process wide, not per session, so concurrent
 * sessions pollute one another and the consumer must take differences between two samples.
 *
 * Instrumentation is opt-in. Until [install] is called every hook is a no-op and the inlined
 * [measure] body calls the block directly — no extra object allocation and no extra suspension
 * point. `MetricsSystem` installs it only when `metrics.enabled` is true, into the same
 * `defaultMetricRegistry` the Slf4j reporter reads.
 */
object CdpMetrics {

    private const val INFLIGHT_NAME = "cdp.inflight"

    /** A CDP method or event name: `Domain.name`; anything else is folded into `other`. */
    private val CDP_NAME = Regex("^[A-Za-z][A-Za-z0-9]*\\.[A-Za-z][A-Za-z0-9]*$")

    private val inflightCounter = AtomicInteger()

    @Volatile
    private var recorder: Recorder? = null

    /** The registry the active recorder writes to. */
    private var installedRegistry: MetricRegistry? = null

    /** How many callers installed the active recorder, so one owner cannot disable the others. */
    private var installCount = 0

    /** True while a registry is installed, i.e. while the hooks do any work. */
    val isEnabled: Boolean get() = recorder != null

    /** Number of CDP calls currently in flight. */
    val inflight: Int get() = inflightCounter.get()

    /**
     * Starts recording into [registry]. Reference counted: every [install] must be balanced by an
     * [uninstall] of the same registry, so one owner closing does not disable another. Installing
     * a different registry while one is active is ignored (the first registry wins).
     */
    @Synchronized
    fun install(registry: MetricRegistry) {
        val active = installedRegistry
        if (active != null) {
            if (active === registry) {
                installCount++
            }
            return
        }
        registry.gauge(INFLIGHT_NAME) { Gauge { inflightCounter.get() } }
        recorder = Recorder(registry, inflightCounter)
        installedRegistry = registry
        installCount = 1
    }

    /** Releases one [install] of [registry]; recording stops when the last owner releases it. */
    @Synchronized
    fun uninstall(registry: MetricRegistry) {
        if (installedRegistry !== registry) {
            return
        }
        if (installCount > 1) {
            installCount--
            return
        }
        forceUninstall()
    }

    /** Stops recording immediately, regardless of the reference count (tests, shutdown). */
    @Synchronized
    fun uninstall() {
        forceUninstall()
    }

    private fun forceUninstall() {
        recorder = null
        installedRegistry = null
        installCount = 0
    }

    @PublishedApi
    internal val recorderOrNull: Recorder? get() = recorder

    /**
     * Records one suspend CDP call.
     *
     * When enabled: inflight is incremented before the call and decremented in `finally`;
     * `cdp.call.duration` and `cdp.call.total` are updated exactly once (failures and
     * cancellation included); a non-cancellation throwable also marks
     * `cdp.call.errors.<method>.<code>` and tags the exception with
     * [ChromeDriverException.cdpMethod] so the retrying layer can attribute the retry.
     * The throwable is rethrown unchanged.
     */
    inline suspend fun <T> measure(method: String, block: suspend () -> T): T {
        val r = recorderOrNull ?: return block()
        r.onStart()
        val startedAt = System.nanoTime()
        try {
            return block()
        } catch (e: Throwable) {
            r.onFailure(method, e)
            throw e
        } finally {
            r.onComplete(method, startedAt)
        }
    }

    /**
     * Records one synchronous CDP call, e.g. `addEventListener`. It is a local registration, not
     * a wire round trip, so it is metered under `cdp.event.subscribe.*` and not under
     * `cdp.call.*`; this keeps `cdp.call.total.*` usable as a round-trip count.
     */
    inline fun <T> measureEventListener(method: String, block: () -> T): T {
        val r = recorderOrNull ?: return block()
        val startedAt = System.nanoTime()
        try {
            return block()
        } catch (e: Throwable) {
            r.onSubscriptionFailure(method, e)
            throw e
        } finally {
            r.onSubscriptionComplete(method, startedAt)
        }
    }

    /** Marks one retry of [method]; a null method (a non-CDP failure) is ignored. */
    fun recordRetry(method: String?) {
        recorder?.recordRetry(method)
    }

    /** Marks one event dropped because it could not be decoded. */
    fun recordDroppedEvent(event: String) {
        recorder?.recordDroppedEvent(event)
    }

    /** Folds a name that is not `Domain.name` into a single bucket. */
    @PublishedApi
    internal fun dimension(value: String): String = if (CDP_NAME.matches(value)) value else "other"
}

/**
 * The installed recording state. Kept separate from [CdpMetrics] so [CdpMetrics.measure] can be
 * an inline function with a single volatile read on the disabled path.
 */
@PublishedApi
internal class Recorder(
    private val registry: MetricRegistry,
    private val inflightCounter: AtomicInteger,
) {
    private val logger = getLogger(this)
    private val reportedFailure = AtomicBoolean()

    private val calls = MetricGroup("cdp.call")
    private val subscriptions = MetricGroup("cdp.event.subscribe")
    private val retries = ConcurrentHashMap<String, Meter>()
    private val droppedEvents = ConcurrentHashMap<String, Meter>()

    fun onStart() {
        inflightCounter.incrementAndGet()
    }

    fun onFailure(method: String, e: Throwable) {
        if (isFailure(e)) {
            stampMethod(method, e)
            calls.onFailure(method, e)
        }
    }

    fun onComplete(method: String, startedAt: Long) {
        // Decrement first: a registry failure below must not leak the in-flight counter.
        inflightCounter.decrementAndGet()
        calls.onComplete(method, System.nanoTime() - startedAt)
    }

    fun onSubscriptionFailure(method: String, e: Throwable) {
        if (isFailure(e)) {
            stampMethod(method, e)
            subscriptions.onFailure(method, e)
        }
    }

    fun onSubscriptionComplete(method: String, startedAt: Long) {
        subscriptions.onComplete(method, System.nanoTime() - startedAt)
    }

    fun recordRetry(method: String?) {
        if (method == null) {
            return
        }
        val name = CdpMetrics.dimension(method)
        recordQuietly {
            retries.computeIfAbsent(name) { registry.meter("cdp.call.retries.$it") }.mark()
        }
    }

    fun recordDroppedEvent(event: String) {
        val name = CdpMetrics.dimension(event)
        recordQuietly {
            droppedEvents.computeIfAbsent(name) { registry.meter("cdp.event.dropped.$it") }.mark()
        }
    }

    /**
     * A non-timeout cancellation is not a failure; a timeout is, because it tells the operator
     * something broke.
     */
    private fun isFailure(e: Throwable): Boolean =
        e is TimeoutCancellationException || e !is CancellationException

    private fun stampMethod(method: String, e: Throwable) {
        if (e is ChromeDriverException && e.cdpMethod == null) {
            e.cdpMethod = method
        }
    }

    /** Metrics must never disturb the observed call; report the first failure once. */
    private inline fun recordQuietly(block: () -> Unit) {
        runCatching(block).onFailure {
            if (reportedFailure.compareAndSet(false, true)) {
                logger.warn("Failed to record CDP metrics, further failures stay silent | {}", it.message)
            }
        }
    }

    /** One metric family: `duration` + `total` + `errors` for a name dimension. */
    private inner class MetricGroup(
        private val prefix: String,
    ) {
        private val timers = ConcurrentHashMap<String, Timer>()
        private val totals = ConcurrentHashMap<String, Meter>()
        private val errors = ConcurrentHashMap<String, Meter>()

        fun onFailure(method: String, e: Throwable) {
            val code = if (e is TimeoutCancellationException) "timeout" else codeOf(e)
            val key = "${CdpMetrics.dimension(method)}.$code"
            recordQuietly {
                errors.computeIfAbsent(key) { registry.meter("$prefix.errors.$it") }.mark()
            }
        }

        fun onComplete(method: String, elapsedNanos: Long) {
            val name = CdpMetrics.dimension(method)
            // Separate guards: a timer failure must not cost the paired total.
            recordQuietly {
                timers.computeIfAbsent(name) { registry.timer("$prefix.duration.$it") }
                    .update(elapsedNanos, TimeUnit.NANOSECONDS)
            }
            recordQuietly {
                totals.computeIfAbsent(name) { registry.meter("$prefix.total.$it") }.mark()
            }
        }

        /** The CDP error code when the protocol supplied one, otherwise the failure type. */
        private fun codeOf(e: Throwable): String = when (e) {
            is CDPReturnError -> e.errorCode.toString()
            // -1 is the "no code" default, i.e. a transport/IO failure: name the type instead.
            is ChromeRPCException -> if (e.code >= 0) e.code.toString() else e.javaClass.simpleName
            else -> e.javaClass.simpleName
        }
    }
}
