package ai.platon.pulsar.chrome

import ai.platon.cdt.kt.protocol.support.types.EventHandler
import ai.platon.pulsar.chrome.util.ChromeIOException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * Issue #20: the public multi-session seam. One browser-level socket hosts several tabs; an
 * attach must carry the returned session id, a detach must end it, and ownership of the socket
 * must be explicit.
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("the public single-socket session factory")
class CdpSessionFactoryTest {

    private val mapper = ObjectMapper()

    @Test
    @DisplayName("attach carries the session id on page commands and detach ends the session")
    fun attachRoutesPageCommandsAndDetachEndsTheSession(): Unit = runBlocking {
        val transport = ScriptedTransport()
        val factory = createCdpSessionFactory(transport)
        try {
            val devTools = factory.attach(TARGET_ID)

            devTools.invoke("Page.enable", null, JsonNode::class)

            val attach = transport.frames("Target.attachToTarget").single()
            assertEquals(TARGET_ID, attach["params"]["targetId"].asText())
            assertTrue(attach["params"]["flatten"].asBoolean())
            assertEquals(SESSION_ID, transport.frames("Page.enable").single()["sessionId"].asText())
            assertEquals(setOf(SESSION_ID), factory.attachedSessionIds)

            factory.detach(TARGET_ID)

            val detach = transport.frames("Target.detachFromTarget").single()
            assertEquals(SESSION_ID, detach["params"]["sessionId"].asText())
            assertTrue(factory.attachedSessionIds.isEmpty(), "a detached target must not stay attached")
            assertFalse(devTools.isOpen)
            assertThrows<ChromeIOException> {
                runBlocking { devTools.invoke("Page.enable", null, JsonNode::class) }
            }
        } finally {
            factory.close()
        }
    }

    @Test
    @DisplayName("attaching the same target twice reuses the client and sends one attach")
    fun repeatedAttachReusesTheClient() {
        val transport = ScriptedTransport()
        val factory = createCdpSessionFactory(transport)
        try {
            val first = factory.attach(TARGET_ID)
            val second = factory.attach(TARGET_ID)

            assertSame(first, second)
            assertEquals(1, transport.frames("Target.attachToTarget").size)
            assertEquals(setOf(SESSION_ID), factory.attachedSessionIds)
        } finally {
            factory.close()
        }
    }

    @Test
    @DisplayName("browser-level events reach the attached devtools client")
    fun browserEventsReachAttachedClient() {
        val transport = ScriptedTransport()
        val factory = createCdpSessionFactory(transport)
        try {
            val devTools = factory.attach(TARGET_ID)
            val latch = CountDownLatch(1)
            devTools.addEventListener(
                "Target",
                "targetCreated",
                EventHandler { latch.countDown() },
                Any::class.java,
            )

            transport.pushServerFrame("""{"method":"Target.targetCreated","params":{"targetInfo":{"targetId":"T2"}}}""")

            assertTrue(latch.await(5, TimeUnit.SECONDS), "the attached client must receive browser-level events")
        } finally {
            factory.close()
        }
    }

    @Test
    @DisplayName("a browser-side detach makes the factory replace the stale client")
    fun externalDetachReplacesStaleClient() {
        val transport = ScriptedTransport()
        val factory = createCdpSessionFactory(transport)
        try {
            val first = factory.attach(TARGET_ID)
            transport.pushServerFrame("""{"method":"Target.detachedFromTarget","params":{"sessionId":"$SESSION_ID"}}""")

            assertFalse(first.isOpen, "the detached devtools client must report itself closed")
            assertTrue(factory.attachedSessionIds.isEmpty(), "a detached session must not stay in the factory")

            val second = factory.attach(TARGET_ID)

            assertNotSame(first, second, "a stale client must not be returned again")
            assertEquals(2, transport.frames("Target.attachToTarget").size)
            assertEquals(setOf(SESSION_ID), factory.attachedSessionIds)
        } finally {
            factory.close()
        }
    }

    @Test
    @DisplayName("closing the factory only closes the socket it owns")
    fun closeRespectsTransportOwnership() {
        val borrowed = ScriptedTransport()
        createCdpSessionFactory(borrowed, ownsTransport = false).close()
        assertTrue(borrowed.isOpen, "a borrowed transport belongs to the caller")

        val owned = ScriptedTransport()
        createCdpSessionFactory(owned, ownsTransport = true).close()
        assertFalse(owned.isOpen, "an owned transport must be closed with the factory")
    }

    @Test
    @DisplayName("concurrent attaches to one target create exactly one session")
    fun concurrentAttachesCreateOneSession() {
        val transport = ScriptedTransport()
        val factory = createCdpSessionFactory(transport)
        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        try {
            val futures = (1..threads).map {
                pool.submit<ChromeDevToolsService> {
                    start.await()
                    factory.attach(TARGET_ID)
                }
            }
            start.countDown()
            val clients = futures.map { it.get(10, TimeUnit.SECONDS) }

            assertEquals(1, clients.toSet().size, "every caller must get the same client")
            assertEquals(1, transport.frames("Target.attachToTarget").size)
            assertEquals(setOf(SESSION_ID), factory.attachedSessionIds)
            assertTrue(factory.isOpen)
        } finally {
            pool.shutdownNow()
            factory.close()
        }
    }

    /**
     * A browser socket that answers every request, i.e. a deterministic stand-in for the
     * server side of `Target.attachToTarget`.
     */
    private class ScriptedTransport : Transport {
        private val consumers = CopyOnWriteArrayList<Consumer<String>>()
        private val sentFrames = CopyOnWriteArrayList<String>()
        private val mapper = ObjectMapper()

        @Volatile
        private var open = true

        override val isOpen: Boolean get() = open

        override fun connect(uri: URI) {
            open = true
        }

        override suspend fun send(message: String) {
            sentFrames += message
            val node = mapper.readTree(message)
            val id = node["id"]?.asLong() ?: return
            val result = mapper.createObjectNode()
            if (node["method"]?.asText() == "Target.attachToTarget") {
                result.put("sessionId", "S-T1")
            }
            val response = mapper.createObjectNode()
            response.put("id", id)
            response.set<JsonNode>("result", result)
            pushServerFrame(response.toString())
        }

        override fun addMessageHandler(consumer: Consumer<String>) {
            consumers += consumer
        }

        override fun close() {
            open = false
        }

        fun frames(method: String): List<JsonNode> =
            sentFrames.map { mapper.readTree(it) }.filter { it["method"]?.asText() == method }

        fun pushServerFrame(text: String) {
            consumers.forEach { it.accept(text) }
        }
    }

    private companion object {
        private const val TARGET_ID = "T1"
        private const val SESSION_ID = "S-T1"
    }
}
