package ai.platon.pulsar.chrome.protocol.transport

import ai.platon.cdt.kt.protocol.support.types.EventHandler
import ai.platon.cdt.kt.protocol.types.network.Request
import ai.platon.pulsar.chrome.ChromeDevToolsService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A payload that does not match the client's protocol types must cost exactly one event.
 *
 * moli 1.1.28 omits `Network.Request.initialPriority` (schema-required, so the generated DTO
 * declares it non-null), which used to throw out of the deserializer into the dispatcher's
 * generic `catch (Throwable)` — one full stack trace per event, with the event dropped for every
 * listener. These tests pin the new contract: drop the event, keep the stream, count it.
 */
class EventDispatcherDecodeToleranceTest {

    private val dispatcher = EventDispatcher()

    @AfterEach
    fun tearDown() {
        dispatcher.close()
    }

    @Test
    fun `an event missing a required field is dropped, counted and named`() {
        val received = AtomicInteger()
        registerRequestListener(received)

        dispatcher.accept(missingInitialPriorityEvent())

        await { dispatcher.droppedEventCount == 1L }
        assertEquals(0, received.get(), "the listener must not receive a half-decoded event")
        val key = dispatcher.droppedEventStats().keys.single()
        assertTrue(key.startsWith("Network.requestWillBeSent"), key)
        assertTrue(key.endsWith("initialPriority"), "the dropped key must name the missing field: $key")
    }

    @Test
    fun `a well-formed event after a dropped one still reaches its listener`() {
        val received = AtomicInteger()
        registerRequestListener(received)

        dispatcher.accept(missingInitialPriorityEvent())
        await { dispatcher.droppedEventCount == 1L }

        dispatcher.accept(completeRequestEvent())

        await { received.get() == 1 }
        assertEquals(1L, dispatcher.droppedEventCount)
    }

    @Test
    fun `each missing field is counted under its own key`() {
        registerRequestListener(AtomicInteger())

        dispatcher.accept(missingInitialPriorityEvent())
        dispatcher.accept(missingReferrerPolicyEvent())

        await { dispatcher.droppedEventCount == 2L }
        val stats = dispatcher.droppedEventStats()
        assertEquals(
            setOf(
                "Network.requestWillBeSent:initialPriority",
                "Network.requestWillBeSent:referrerPolicy"
            ),
            stats.keys
        )
        assertTrue(stats.values.all { it == 1L }, stats.toString())
    }

    // ---- helpers ------------------------------------------------------------------------

    private fun registerRequestListener(received: AtomicInteger) {
        dispatcher.registerListener(
            "Network.requestWillBeSent",
            DevToolsEventListener(
                "request",
                EventHandler<Any> { received.incrementAndGet() },
                Request::class.java,
                mock<ChromeDevToolsService>()
            )
        )
    }

    /** The shape moli 1.1.28 sends: no `initialPriority`. */
    private fun missingInitialPriorityEvent() =
        """{"method":"Network.requestWillBeSent","params":{"url":"https://example.com/","method":"GET","headers":{}}}"""

    /** `initialPriority` present, `referrerPolicy` absent — a different missing required field. */
    private fun missingReferrerPolicyEvent() =
        """{"method":"Network.requestWillBeSent","params":{"url":"https://example.com/","method":"GET",""" +
            """"headers":{},"initialPriority":"High"}}"""

    /** Every required field present: this one must be delivered. */
    private fun completeRequestEvent() =
        """{"method":"Network.requestWillBeSent","params":{"url":"https://example.com/","method":"GET",""" +
            """"headers":{},"initialPriority":"High","referrerPolicy":"no-referrer"}}"""

    private fun await(timeoutMillis: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        fail("condition not met within ${timeoutMillis}ms (dropped=${dispatcher.droppedEventCount})")
    }
}
