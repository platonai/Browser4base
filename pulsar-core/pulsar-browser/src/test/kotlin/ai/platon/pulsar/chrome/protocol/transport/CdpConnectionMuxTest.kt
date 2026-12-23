package ai.platon.pulsar.chrome.protocol.transport

import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.util.ChromeIOException
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

/**
 * Issue #20: several flattened CDP sessions share one browser-level socket. Requests must not
 * collide, events must not cross tabs, and a detached target must fail fast.
 */
@Tag("Unit")
@Tag("Fast")
@DisplayName("the single-socket mux isolates flattened sessions")
class CdpConnectionMuxTest {

    private val mapper = ObjectMapper()

    @Test
    @DisplayName("Target commands stay on the browser channel and page commands carry a session id")
    fun targetCommandsStayOnTheBrowserChannel() = runBlocking {
        val transport = FakeTransport()
        val mux = CdpConnectionMux(transport)
        val browser = mux.browserChannel()
        val page = mux.sessionChannel("S1")

        browser.send("""{"id":1,"method":"Target.getTargets","params":{}}""")
        page.send("""{"id":2,"method":"Page.enable","params":{}}""")

        val sent = transport.sent.map { mapper.readTree(it) }
        assertEquals(2, sent.size)
        assertEquals("Target.getTargets", sent[0]["method"].asText())
        assertTrue(sent[0]["sessionId"] == null, "a Target command must not be scoped to a page session")
        assertEquals("Page.enable", sent[1]["method"].asText())
        assertEquals("S1", sent[1]["sessionId"].asText())
    }

    @Test
    @DisplayName("two sessions using the same request id get their own responses")
    fun twoSessionsWithTheSameRequestIdDoNotCrossTalk() = runBlocking {
        val transport = FakeTransport()
        val mux = CdpConnectionMux(transport)
        val first = mux.sessionChannel("S1")
        val second = mux.sessionChannel("S2")
        val firstFrames = mutableListOf<String>()
        val secondFrames = mutableListOf<String>()
        first.addMessageHandler(Consumer { firstFrames += it })
        second.addMessageHandler(Consumer { secondFrames += it })

        first.send("""{"id":1,"method":"Page.navigate","params":{"url":"a"}}""")
        second.send("""{"id":1,"method":"Page.navigate","params":{"url":"b"}}""")

        val sent = transport.sent.map { mapper.readTree(it) }
        assertEquals(2, sent.size)
        assertNotEquals(sent[0]["id"].asLong(), sent[1]["id"].asLong(), "global ids must be unique")
        assertTrue(sent.all { it["sessionId"] != null }, "a page channel must inject sessionId")

        // Answer in reverse order: routing must follow the global id, not arrival order.
        transport.push("""{"id":${sent[1]["id"]},"result":{"frameId":"B"}}""")
        transport.push("""{"id":${sent[0]["id"]},"result":{"frameId":"A"}}""")

        assertEquals(1, firstFrames.size)
        assertEquals(1, secondFrames.size)
        assertEquals(1, mapper.readTree(firstFrames[0])["id"].asLong(), "the original id is restored")
        assertEquals("A", mapper.readTree(firstFrames[0])["result"]["frameId"].asText())
        assertEquals("B", mapper.readTree(secondFrames[0])["result"]["frameId"].asText())
    }

    @Test
    @DisplayName("a session event reaches only its own session")
    fun aSessionEventReachesOnlyItsSession() {
        val transport = FakeTransport()
        val mux = CdpConnectionMux(transport)
        val firstFrames = mutableListOf<String>()
        val secondFrames = mutableListOf<String>()
        mux.sessionChannel("S1").addMessageHandler(Consumer { firstFrames += it })
        mux.sessionChannel("S2").addMessageHandler(Consumer { secondFrames += it })

        transport.push("""{"sessionId":"S1","method":"Page.frameNavigated","params":{}}""")

        assertEquals(1, firstFrames.size)
        assertTrue(secondFrames.isEmpty())
        assertEquals(0, mux.droppedFrameCount)
    }

    @Test
    @DisplayName("a browser event is delivered once and an unknown session event is dropped")
    fun browserEventsAreDeliveredOnce() {
        val transport = FakeTransport()
        val mux = CdpConnectionMux(transport)
        val browserFrames = mutableListOf<String>()
        val otherBrowserFrames = mutableListOf<String>()
        mux.browserChannel().addMessageHandler(Consumer { browserFrames += it })
        mux.browserChannel().addMessageHandler(Consumer { otherBrowserFrames += it })

        transport.push("""{"method":"Target.targetCreated","params":{"targetInfo":{"targetId":"T1"}}}""")
        transport.push("""{"sessionId":"unknown","method":"Page.loadEventFired","params":{}}""")

        assertEquals(1, browserFrames.size)
        assertTrue(otherBrowserFrames.isEmpty(), "browser events must not be broadcast to every tab")
        assertEquals(1, mux.droppedFrameCount)
    }

    @Test
    @DisplayName("a control-only browser channel does not steal browser events from a consumer")
    fun controlBrowserChannelDoesNotTakePrimary() {
        val transport = FakeTransport()
        val mux = CdpConnectionMux(transport)
        val controlFrames = mutableListOf<String>()
        val clientFrames = mutableListOf<String>()
        mux.browserChannel(receivesBrowserEvents = false).addMessageHandler(Consumer { controlFrames += it })
        mux.browserChannel().addMessageHandler(Consumer { clientFrames += it })

        transport.push("""{"method":"Target.targetCreated","params":{"targetInfo":{"targetId":"T1"}}}""")

        assertEquals(1, clientFrames.size, "the event-receiving channel must get browser events")
        assertTrue(controlFrames.isEmpty(), "a control-only channel must not receive browser events")
        assertEquals(0, mux.droppedFrameCount)
    }

    @Test
    @DisplayName("concurrent browser channel creation elects a single event receiver")
    fun concurrentBrowserChannelsElectOnePrimary() {
        val transport = FakeTransport()
        val mux = CdpConnectionMux(transport)
        val threads = 8
        val pool = java.util.concurrent.Executors.newFixedThreadPool(threads)
        val start = java.util.concurrent.CountDownLatch(1)
        try {
            val futures = (1..threads).map {
                pool.submit<SessionChannel> {
                    start.await()
                    mux.browserChannel()
                }
            }
            start.countDown()
            val channels = futures.map { it.get(10, java.util.concurrent.TimeUnit.SECONDS) }
            val received = channels.map { mutableListOf<String>() }
            channels.forEachIndexed { index, channel ->
                channel.addMessageHandler(Consumer { received[index] += it })
            }

            transport.push("""{"method":"Target.targetCreated","params":{"targetInfo":{"targetId":"T1"}}}""")

            assertEquals(1, received.count { it.isNotEmpty() }, "exactly one channel must receive a browser event")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    @DisplayName("Target.detachedFromTarget fails the session's pending requests immediately")
    fun aDetachedTargetFailsPendingRequests() {
        runBlocking {
            val transport = FakeTransport()
            val mux = CdpConnectionMux(transport)
            val frames = mutableListOf<String>()
            val session = mux.sessionChannel("S1")
            session.addMessageHandler(Consumer { frames += it })

            session.send("""{"id":7,"method":"Page.captureScreenshot","params":{}}""")
            assertTrue(frames.isEmpty())

            transport.push("""{"method":"Target.detachedFromTarget","params":{"sessionId":"S1"}}""")

            assertEquals(1, frames.size, "the pending request must be failed, not left for the read timeout")
            val failure = mapper.readTree(frames[0])
            assertEquals(7, failure["id"].asLong())
            assertTrue(failure["error"]["message"].asText().isNotBlank())
            assertFalse(session.isOpen, "the detached session must report itself closed")
            assertThrows<ChromeIOException> {
                session.send("""{"id":8,"method":"Page.enable"}""")
            }
        }
    }

    @Test
    @DisplayName("reconnecting the socket fails pending requests and drops the old page sessions")
    fun reconnectingDropsTheOldSessions() = runBlocking {
        val transport = FakeTransport()
        val mux = CdpConnectionMux(transport)
        val frames = mutableListOf<String>()
        val session = mux.sessionChannel("S1")
        session.addMessageHandler(Consumer { frames += it })

        session.send("""{"id":5,"method":"Page.enable","params":{}}""")
        // The socket dies, then the upper layer reconnects it.
        transport.close()
        assertTrue(mux.reconnect())

        assertEquals(1, frames.size, "the pending request must be failed, not left for the read timeout")
        val failure = mapper.readTree(frames[0])
        assertEquals(5, failure["id"].asLong())
        assertEquals(CdpConnectionMux.SESSION_LOST_ERROR_CODE, failure["error"]["code"].asInt())
        assertTrue(mux.attachedSessionIds.isEmpty(), "a reconnect drops every session of the old socket")
        assertFalse(session.isOpen, "a page session must not survive a reconnect")
        assertFalse(session.reconnect(), "a page session cannot be reconnected, the caller must re-attach")
        assertTrue(mux.browserChannel().reconnect(), "the browser channel owns the reconnect")
    }

    @Test
    @DisplayName("a failed reconnect still fails pending requests and leaves the mux unusable")
    fun aFailedReconnectStillCleansUp() = runBlocking {
        val transport = FakeTransport()
        val mux = CdpConnectionMux(transport)
        val frames = mutableListOf<String>()
        val session = mux.sessionChannel("S1")
        session.addMessageHandler(Consumer { frames += it })

        session.send("""{"id":11,"method":"Runtime.evaluate","params":{}}""")
        transport.close()
        transport.reconnectSucceeds = false

        assertFalse(mux.reconnect())

        assertEquals(1, frames.size, "the pending request must fail even when the reconnect fails")
        val failure = mapper.readTree(frames[0])
        assertEquals(11, failure["id"].asLong())
        assertEquals(CdpConnectionMux.SESSION_LOST_ERROR_CODE, failure["error"]["code"].asInt())
        assertTrue(mux.attachedSessionIds.isEmpty())
        assertFalse(session.isOpen)
        assertFalse(mux.isOpen, "a mux whose socket stayed dead must report itself closed")
    }

    @Test
    @DisplayName("closing the mux fails pending requests and closes the owned transport")
    fun closingTheMuxFailsPendingRequests() = runBlocking {
        val transport = FakeTransport()
        val mux = CdpConnectionMux(transport, ownsTransport = true)
        val frames = mutableListOf<String>()
        val session = mux.sessionChannel("S1")
        session.addMessageHandler(Consumer { frames += it })

        session.send("""{"id":3,"method":"Runtime.evaluate","params":{}}""")
        mux.close()

        assertEquals(1, frames.size)
        assertFalse(transport.isOpen)
        assertFalse(mux.isOpen)
    }

    /**
     * A transport that records outbound frames and lets the test push inbound frames, i.e. a
     * deterministic stand-in for the browser socket.
     */
    private class FakeTransport : Transport {
        private val consumers = CopyOnWriteArrayList<Consumer<String>>()
        val sent = CopyOnWriteArrayList<String>()

        /** Lets a test keep the socket dead, i.e. exercise the failed-reconnect path. */
        @Volatile
        var reconnectSucceeds = true

        @Volatile
        private var open = true

        override val isOpen: Boolean get() = open

        override fun connect(uri: URI) {
            open = true
        }

        override suspend fun send(message: String) {
            sent += message
        }

        override fun addMessageHandler(consumer: Consumer<String>) {
            consumers += consumer
        }

        override fun close() {
            open = false
        }

        override suspend fun reconnect(): Boolean {
            open = reconnectSucceeds
            return reconnectSucceeds
        }

        fun push(text: String) {
            consumers.forEach { it.accept(text) }
        }
    }
}
