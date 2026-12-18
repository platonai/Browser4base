package ai.platon.pulsar.chrome.protocol.transport

import ai.platon.cdt.kt.protocol.support.types.EventHandler
import ai.platon.cdt.kt.protocol.events.network.RequestWillBeSent
import ai.platon.pulsar.chrome.ChromeDevToolsService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * Regression tests for issue #23: multiple listeners must be able to subscribe to the same CDP
 * event. The dispatcher used to keep listeners in a sorted set comparing only the event key, so
 * every listener registered after the first one was silently dropped.
 */
class EventDispatcherMultiListenerTest {

    private val dispatcher = EventDispatcher()

    @AfterEach
    fun tearDown() {
        dispatcher.close()
    }

    @Test
    fun testBothListenersForSameEventAreInvoked() {
        val first = AtomicInteger()
        val second = AtomicInteger()
        registerRequestListener(first)
        registerRequestListener(second)

        dispatcher.accept(requestEvent())

        await { first.get() == 1 && second.get() == 1 }
        assertEquals(1, first.get())
        assertEquals(1, second.get())
    }

    @Test
    fun testUnregisteringOneListenerKeepsTheOther() {
        val first = AtomicInteger()
        val second = AtomicInteger()
        val firstListener = registerRequestListener(first)
        registerRequestListener(second)

        dispatcher.unregisterListener(firstListener.key, firstListener)
        dispatcher.accept(requestEvent())

        await { second.get() == 1 }
        Thread.sleep(100)
        assertEquals(0, first.get(), "the unregistered listener must not be invoked")
        assertEquals(1, second.get(), "the remaining listener must still receive events")
    }

    private fun registerRequestListener(counter: AtomicInteger): DevToolsEventListener {
        val listener = DevToolsEventListener(
            "Network.requestWillBeSent",
            EventHandler<Any> { counter.incrementAndGet() },
            RequestWillBeSent::class.java,
            mock<ChromeDevToolsService>()
        )
        dispatcher.registerListener(listener.key, listener)
        return listener
    }

    private fun requestEvent() =
        """{"method":"Network.requestWillBeSent","params":{"requestId":"R1","loaderId":"L1",""" +
            """"documentURL":"https://example.com/","request":{"url":"https://example.com/","method":"GET",""" +
            """"headers":{},"initialPriority":"High","referrerPolicy":"no-referrer"},""" +
            """"timestamp":1.0,"wallTime":1.0,"initiator":{"type":"other"},"type":"Document"}}"""

    private fun await(timeoutMillis: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        fail("condition not met within ${timeoutMillis}ms")
    }
}
