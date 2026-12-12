package ai.platon.pulsar.chrome.protocol.transport

import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.common.getLogger
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer

/**
 * One physical CDP WebSocket and its single inbound loop.
 *
 * [Transport] allows exactly one message handler, which the connection owns. Everything that
 * needs frames (the multiplexer, a control RPC) subscribes through [addListener] instead of
 * competing for the transport's handler slot.
 *
 * The connection does **not** own the transport: closing it only stops dispatching. Callers
 * that own the socket (a `ChromeService`) close the transport themselves.
 */
internal class CdpConnection(
    private val transport: Transport,
    private val name: String = "cdp",
) : AutoCloseable {

    private val logger = getLogger(this)
    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()
    private val started = AtomicBoolean()
    private val closed = AtomicBoolean()

    val isOpen: Boolean get() = !closed.get() && transport.isOpen

    fun addListener(listener: (String) -> Unit) {
        listeners.add(listener)
        start()
    }

    fun removeListener(listener: (String) -> Unit) {
        listeners.remove(listener)
    }

    suspend fun send(message: String) = transport.send(message)

    suspend fun reconnect(): Boolean = transport.reconnect()

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            listeners.clear()
        }
    }

    private fun start() {
        if (!started.compareAndSet(false, true)) {
            return
        }
        transport.addMessageHandler(Consumer { text -> dispatch(text) })
    }

    private fun dispatch(text: String) {
        if (closed.get()) {
            return
        }
        for (listener in listeners) {
            runCatching { listener(text) }
                .onFailure { logger.warn("Failed to dispatch a frame on {} | {}", name, it.message) }
        }
    }

    override fun toString(): String = "CdpConnection($name, open=$isOpen)"
}
