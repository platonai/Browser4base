package ai.platon.pulsar.common.config

import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Created by Vincent on 17-1-14.
 */
class ConfigTest {

    @Test
    fun testFallback() {
        val mutableConfig = MutableConfig()
        val n1 = "n1"
        val v1 = "a,b,c,d"
        mutableConfig[n1] = v1
        val conf = VolatileConfig(mutableConfig)
        assertEquals(v1, conf[n1])
        // logPrintln(StringUtils.join(conf.getStrings(n1), ", "))
        assertEquals(4, conf.getStrings(n1).size)
    }

    @Test
    fun testDuration() {
        val conf = MutableConfig()
        // ISO-8601 format
        conf["d1"] = "p3d"
        conf["d2"] = "pt2h"
        conf["d3"] = "pt3m"
        conf["d4"] = "-pt3s"
        assertEquals("PT72H", conf.getDuration("d1", Duration.ZERO).toString())
        assertEquals("PT2H", conf.getDuration("d2", Duration.ZERO).toString())
        assertEquals("PT3M", conf.getDuration("d3", Duration.ZERO).toString())
        assertEquals("PT-3S", conf.getDuration("d4", Duration.ZERO).toString())

        // Hadoop format
        conf["hd1"] = "1d"
        conf["hd2"] = "3m"
        conf["hd3"] = "5s"
        assertEquals("PT24H", conf.getDuration("hd1", Duration.ZERO).toString())
        assertEquals("PT3M", conf.getDuration("hd2", Duration.ZERO).toString())
        assertEquals("PT5S", conf.getDuration("hd3", Duration.ZERO).toString())
    }

    @Test
    fun testCollection() {
        val conf = MutableConfig()
        conf["test.collection"] = "a\nb,\nc,\nd"
        assertEquals(3, conf.getTrimmedStringCollection("test.collection").size.toLong())
//        conf.getTrimmedStringCollection("test.collection").stream().map { l: String -> l + " -> " + l.length }
//            .forEach { x: String? -> logPrintln(x) }
        conf["test.collection"] = "a,\nb,\nc,\nd"
        assertEquals(4, conf.getTrimmedStringCollection("test.collection").size.toLong())
    }

    @Test
    fun testStrings() {
        val conf = MutableConfig()
        val n1 = "n1"
        val v1 = "a,b,c,d"
        conf[n1] = v1
        assertEquals(v1, conf[n1])
        assertEquals(4, conf.getStrings(n1).size)
    }

    @Test
    fun testStrings2() {
        val conf = VolatileConfig()
        val n1 = "n1"
        val v1 = "a,b,c,d"
        conf[n1] = v1
        assertEquals(v1, conf[n1])
        assertEquals(4, conf.getStrings(n1).size)
    }

    @Test
    fun testUnsetMasksFallbackValue() {
        val key = "browser.launch.supervisor.process"
        val server = MutableConfig().apply { this[key] = "/usr/bin/xvfb-run" }
        val session = VolatileConfig(server)

        assertEquals("/usr/bin/xvfb-run", session[key])

        session.unset(key)

        assertNull(session[key])
        assertEquals("fallback", session.get(key, "fallback"))
        // The server config itself is not modified.
        assertEquals("/usr/bin/xvfb-run", server[key])
    }

    @Test
    fun testUnsetMasksSystemProperty() {
        val key = "browser.test.masked.system.property"
        val previous = System.getProperty(key)
        System.setProperty(key, "global")
        try {
            val session = VolatileConfig(MutableConfig())
            session[key] = "session"
            session.unset(key)

            assertNull(session[key])
        } finally {
            restoreSystemProperty(key, previous)
        }
    }

    @Test
    fun testSetAfterUnsetReplacesTheTombstone() {
        val key = "browser.test.revealed"
        val server = MutableConfig().apply { this[key] = "fallback" }
        val session = VolatileConfig(server)

        session.unset(key)
        assertNull(session[key])

        session[key] = "override"
        assertEquals("override", session[key])
    }

    @Test
    fun testExpiredVolatileValueFallsBackInsteadOfMasking() {
        val key = "browser.test.expiring"
        val server = MutableConfig().apply { this[key] = "fallback" }
        val session = object : VolatileConfig(server) {
            var expired = false
            override fun isExpired(key: String): Boolean = expired
        }

        session[key] = "session"
        assertEquals("session", session[key])

        session.expired = true
        assertEquals("fallback", session[key])
    }

    @Test
    fun testGetVolatileReadsOnlyTheLocalLayer() {
        val key = "browser.test.layer.aware"
        val previous = System.getProperty(key)
        System.setProperty(key, "global")
        try {
            val server = MutableConfig().apply { this[key] = "server" }
            val session = VolatileConfig(server)

            // A normal read is shadowed by the global system property, while the layer-aware
            // read still sees that this session has no own value.
            assertEquals("global", session[key])
            assertNull(session.getVolatile(key))
            assertNull(session.getVolatile("browser.test.absent"))

            session[key] = "session"
            assertEquals("session", session.getVolatile(key))
            assertEquals("session", session[key])
        } finally {
            restoreSystemProperty(key, previous)
        }
    }

    private fun restoreSystemProperty(key: String, previous: String?) {
        if (previous == null) {
            System.clearProperty(key)
        } else {
            System.setProperty(key, previous)
        }
    }
}
