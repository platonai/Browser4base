package ai.platon.pulsar.chrome.protocol.transport

import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.util.ChromeIOException
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer

/**
 * A logical CDP session channel on top of one shared [CdpConnectionMux].
 *
 * A channel behaves like a [Transport] but only sees its own frames:
 *
 * - [send] delegates to the mux, which rewrites the request id into the connection's global
 *   id space and adds the channel's `sessionId` (page channels only);
 * - [addMessageHandler] consumers receive only responses addressed to this channel and events
 *   carrying this channel's `sessionId`;
 * - [close] detaches the channel from the mux without killing the shared connection, so one
 *   tab closing does not break its siblings.
 *
 * A channel with a `null` [sessionId] is a browser-level view: it may send `Target.*` commands
 * and receives browser events.
 */
internal class SessionChannel(
    private val mux: CdpConnectionMux,
    val sessionId: String?,
) : Transport {

    private val consumers = CopyOnWriteArrayList<Consumer<String>>()
    private val closed = AtomicBoolean(false)

    override val isOpen: Boolean get() = !closed.get() && mux.isOpen

    /** True once this channel was detached locally or by the browser. */
    val isClosed: Boolean get() = closed.get()

    override fun connect(uri: URI) {
        throw UnsupportedOperationException("A session channel reuses the connection of its mux")
    }

    override suspend fun send(message: String) {
        if (!isOpen) {
            throw ChromeIOException("The CDP session channel is closed | session=$sessionId")
        }
        mux.send(this, message)
    }

    override fun addMessageHandler(consumer: Consumer<String>) {
        consumers.addIfAbsent(consumer)
    }

    /**
     * Reconnect the shared connection.
     *
     * A page channel **cannot** survive it: a flattened session is bound to the socket that
     * created the target, and the browser drops every attached session when that socket
     * closes. Re-opening the socket therefore only makes sense on the browser channel; for a
     * page channel this returns `false` so the caller re-lists tabs and re-attaches instead of
     * sending commands into a dead session.
     */
    override suspend fun reconnect(): Boolean {
        if (sessionId != null) {
            return false
        }
        return mux.reconnect()
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            mux.detach(this)
        }
    }

    /**
     * Mark the channel closed without calling back into the mux (the mux uses this when it is
     * already detaching the channel, e.g. on `Target.detachedFromTarget`).
     */
    fun markDetached() {
        closed.set(true)
    }

    /** Deliver one frame to every consumer registered on this channel. */
    fun deliver(text: String) {
        if (closed.get()) {
            return
        }
        for (consumer in consumers) {
            runCatching { consumer.accept(text) }
        }
    }

    override fun toString(): String =
        "SessionChannel(session=${sessionId ?: "browser"}, open=$isOpen)"
}
