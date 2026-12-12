package ai.platon.pulsar.skeleton.common.metrics

import ai.platon.pulsar.chrome.metrics.CdpMetrics
import ai.platon.pulsar.common.config.CapabilityTypes
import ai.platon.pulsar.common.config.MutableConfig
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * Issue #16: the production activation path. `MetricsSystem` must install the call metrics into
 * the registry its Slf4j reporter reads, and release them on close.
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("MetricsSystem installs the CDP call metrics into the reported registry")
class CdpMetricsBridgeTest {

    @Test
    @DisplayName("start installs into defaultMetricRegistry and close uninstalls")
    fun metricsSystemInstallsAndUninstallsCdpMetrics() {
        CdpMetrics.uninstall()
        val conf = MutableConfig().apply {
            set(CapabilityTypes.METRICS_ENABLED, "true")
            // Keep the optional Graphite reporter off the network in a unit test.
            set("graphite.server", "127.0.0.1")
            set("graphite.server.port", "1")
        }
        val metrics = MetricsSystem(conf)
        try {
            metrics.start()
            assertTrue(CdpMetrics.isEnabled)

            runBlocking { CdpMetrics.measure("Page.navigate") { } }

            val registry = MetricsSystem.defaultMetricRegistry
            assertTrue(registry.timers.containsKey("cdp.call.duration.Page.navigate"))
            assertTrue(registry.meters.containsKey("cdp.call.total.Page.navigate"))
            assertNotNull(registry.gauges["cdp.inflight"])
            // The Slf4j reporter filters the shadow symbol out; these names are not shadowed. Scope the
            // check to this feature: other components legitimately register shadowed metrics in
            // the same static registry.
            assertTrue(registry.names.filter { it.startsWith("cdp.") }.none {
                it.contains(MetricsSystem.SHADOW_METRIC_SYMBOL)
            })
        } finally {
            metrics.close()
        }

        assertFalse(CdpMetrics.isEnabled)
    }
}
