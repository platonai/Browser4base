package ai.platon.pulsar.chrome.protocol.transport

import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.common.getLogger
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Multiplexes several logical CDP sessions over one browser-level WebSocket (issue #20).
 *
 * A flattened CDP session (`Target.attachToTarget` with `flatten = true`) is bound to the
 * connection that created the target, so every tab of an engine like lightpanda must share the
 * **same** socket. Each tab still has its own `ChromeDevToolsImpl` and its own request id space;
 * this class makes that safe:
 *
 * ```text
 * transport (one socket)
 *    └── CdpConnection (one inbound loop)
 *          └── CdpConnectionMux
 *                ├── id: global request id → (session channel, original id)
 *                ├── sessionId → SessionChannel
 *                └── browser channel (no sessionId)
 * ```
 *
 * Routing rules:
 * - a frame with `id` is a response, routed to the channel that owns the global id;
 * - a frame with `method` and a `sessionId` is a session event, routed to that session only;
 * - a frame with `method` and no `sessionId` is a browser event, delivered to the primary
 *   browser channel only (never broadcast to every tab);
 * - `Target.detachedFromTarget` closes the named session and fails its pending requests
 *   immediately instead of letting them hit the 30 s read timeout.
 *
 * @param transport The physical browser-level socket.
 * @param ownsTransport When `true`, [close] also closes [transport]. A `ChromeService` that
 * only borrows a caller-supplied transport leaves it open.
 */
internal class CdpConnectionMux(
    private val transport: Transport,
    private val ownsTransport: Boolean = false,
    name: String = "cdp-mux",
) : AutoCloseable {

    private data class PendingRequest(val channel: SessionChannel, val originalId: Long)

    private val logger = getLogger(this)
    private val mapper = ObjectMapper()
    private val connection = CdpConnection(transport, name)
    private val ids = AtomicLong()
    private val pending = ConcurrentHashMap<Long, PendingRequest>()
    private val sessions = ConcurrentHashMap<String, SessionChannel>()
    private val browserChannels = CopyOnWriteArrayList<SessionChannel>()
    private val browserEventChannels = CopyOnWriteArrayList<SessionChannel>()
    private val browserChannelLock = Any()
    private val closed = AtomicBoolean()

    @Volatile
    private var primaryBrowserChannel: SessionChannel? = null

    /**
     * Frames that could not be routed: an unknown response id, an unknown session id.
     * Bounded only by traffic; exposed for diagnostics and tests.
     */
    private val droppedFrames = AtomicLong()

    init {
        connection.addListener { text -> onFrame(text) }
    }

    val isOpen: Boolean get() = !closed.get() && connection.isOpen

    /** Number of frames dropped because their target channel was unknown. */
    val droppedFrameCount: Long get() = droppedFrames.get()

    /** Sessions currently attached through this mux. */
    val attachedSessionIds: Set<String> get() = sessions.keys.toSet()

    /**
     * Create a browser-level view of the connection.
     *
     * Several `ChromeDevToolsImpl` instances may hold a view; only the primary view receives
     * browser events, so `Target.targetCreated` is not duplicated per tab. Any view can still
     * send `Target.*` commands.
     *
     * Control-only channels (such as the internal RPC used to attach targets) pass
     * [receivesBrowserEvents] = `false`: they can still send commands, but they never compete
     * for the primary event-delivery slot, so a consumer channel created later still receives
     * browser events.
     */
    fun browserChannel(receivesBrowserEvents: Boolean = true): SessionChannel {
        val channel = SessionChannel(this, null)
        synchronized(browserChannelLock) {
            browserChannels.add(channel)
            if (receivesBrowserEvents) {
                browserEventChannels.add(channel)
                if (primaryBrowserChannel == null || primaryBrowserChannel?.isOpen != true) {
                    primaryBrowserChannel = channel
                }
            }
        }
        return channel
    }

    /** The session channel for [sessionId], creating it on first use. */
    fun sessionChannel(sessionId: String): SessionChannel =
        sessions.computeIfAbsent(sessionId) { SessionChannel(this, sessionId) }

    /** Remove [channel] from the mux without touching the shared connection. */
    fun detach(channel: SessionChannel) {
        if (channel.sessionId != null) {
            sessions.remove(channel.sessionId, channel)
        } else {
            synchronized(browserChannelLock) {
                browserChannels.remove(channel)
                browserEventChannels.remove(channel)
                if (primaryBrowserChannel === channel) {
                    primaryBrowserChannel = browserEventChannels.firstOrNull { it.isOpen }
                }
            }
        }
    }

    /**
     * Send [message] on behalf of [channel].
     *
     * The request id is rewritten into the connection's global id space and recorded against
     * the channel; a page channel additionally carries its `sessionId`.
     */
    suspend fun send(channel: SessionChannel, message: String) {
        val node = runCatching { mapper.readTree(message) }.getOrNull()
        if (node !is ObjectNode) {
            // Not a JSON object: nothing to rewrite, forward as-is.
            connection.send(message)
            return
        }

        val originalId = node.get(EventDispatcher.ID_PROPERTY)?.takeIf { it.isNumber }?.asLong()
        if (originalId == null) {
            channel.sessionId?.let { node.put(SESSION_ID_PROPERTY, it) }
            connection.send(node.toString())
            return
        }

        val globalId = ids.incrementAndGet()
        pending[globalId] = PendingRequest(channel, originalId)
        node.put(EventDispatcher.ID_PROPERTY, globalId)
        channel.sessionId?.let { node.put(SESSION_ID_PROPERTY, it) }

        try {
            connection.send(node.toString())
        } catch (e: Throwable) {
            pending.remove(globalId)
            throw e
        }
    }

    /**
     * Re-open the shared socket after it was lost.
     *
     * A reconnect is a **new** connection from the browser's point of view: every attached
     * flattened session belonged to the old one and is gone. So as soon as the old socket is
     * dead — *before* the reconnect is attempted — pending requests are failed with
     * [SESSION_LOST_ERROR_CODE] and every session channel is detached. Doing it on both
     * outcomes is the point: a failed reconnect used to leave the callers waiting for the 30 s
     * read timeout even though the socket was already gone.
     *
     * Closing semantics when the reconnect fails: this mux stays **permanently unusable** —
     * [isOpen] is `false` and every channel throws on `send`. The caller must build a new mux
     * (or a new browser service) and re-list / re-attach instead of retrying commands here.
     *
     * @return `true` when the socket is open again, `false` when it stays dead.
     */
    suspend fun reconnect(): Boolean {
        if (closed.get()) {
            return false
        }
        if (connection.isOpen) {
            // Nothing was lost, so nothing has to be given up.
            return true
        }

        val dropped = sessions.size
        failAllPending("The CDP connection was lost; the previous sessions are gone")
        detachAllSessions()
        logger.info("The CDP connection was lost, {} session(s) dropped", dropped)

        val reconnected = connection.reconnect()
        if (reconnected) {
            logger.info("The CDP connection was reconnected | {}", this)
        } else {
            logger.warn(
                "The CDP connection could not be reopened, this mux is unusable now and must be rebuilt | {}",
                this,
            )
        }
        return reconnected
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }

        failAllPending("The CDP connection is closed")
        detachAllSessions()
        synchronized(browserChannelLock) {
            browserChannels.forEach { it.markDetached() }
            browserChannels.clear()
            browserEventChannels.clear()
            primaryBrowserChannel = null
        }

        connection.close()
        if (ownsTransport) {
            runCatching { transport.close() }
                .onFailure { logger.debug("Failed to close the CDP transport | {}", it.message) }
        }
    }

    override fun toString(): String =
        "CdpConnectionMux(open=$isOpen, sessions=${sessions.size}, pending=${pending.size})"

    private fun onFrame(text: String) {
        if (closed.get()) {
            return
        }
        val node = runCatching { mapper.readTree(text) }.getOrNull() ?: return
        val method = node.get(EventDispatcher.METHOD_PROPERTY)
        if (method != null && method.isTextual) {
            onEvent(method.asText(), node)
            return
        }

        val idNode = node.get(EventDispatcher.ID_PROPERTY)
        if (idNode != null && idNode.isNumber) {
            onResponse(idNode.asLong(), node)
            return
        }

        // Neither a response nor an event: nothing can route it.
        droppedFrames.incrementAndGet()
        logger.debug("Dropped an unroutable CDP frame | {}", text.take(200))
    }

    private fun onResponse(globalId: Long, node: JsonNode) {
        val request = pending.remove(globalId)
        if (request == null) {
            droppedFrames.incrementAndGet()
            logger.debug("Dropped a response with an unknown id #{}", globalId)
            return
        }

        val rewritten = (node as? ObjectNode)?.deepCopy() ?: return
        rewritten.put(EventDispatcher.ID_PROPERTY, request.originalId)
        request.channel.deliver(rewritten.toString())
    }

    private fun onEvent(method: String, node: JsonNode) {
        val sessionId = node.get(SESSION_ID_PROPERTY)?.takeIf { it.isTextual }?.asText()

        if (method == DETACHED_FROM_TARGET) {
            val detached = node.get(EventDispatcher.PARAMS_PROPERTY)
                ?.get(SESSION_ID_PROPERTY)?.takeIf { it.isTextual }?.asText()
                ?: sessionId
            if (detached != null) {
                failSession(detached, "The target was detached from the browser")
            }
        }

        if (sessionId != null) {
            val channel = sessions[sessionId]
            if (channel == null) {
                droppedFrames.incrementAndGet()
                logger.debug("Dropped an event for an unknown session | {} | {}", method, sessionId)
                return
            }
            channel.deliver(node.toString())
            return
        }

        // A browser-level event is delivered exactly once: to the primary event-receiving view.
        val target = synchronized(browserChannelLock) {
            val current = primaryBrowserChannel?.takeIf { it.isOpen }
                ?: browserEventChannels.firstOrNull { it.isOpen }
            if (current != null && current !== primaryBrowserChannel) {
                primaryBrowserChannel = current
            }
            current
        }
        if (target == null) {
            droppedFrames.incrementAndGet()
            logger.debug("Dropped a browser event without a browser channel | {}", method)
            return
        }
        target.deliver(node.toString())
    }

    /**
     * Close [sessionId] and fail every request still waiting on it, so callers see a clear
     * "session lost" error immediately rather than a read timeout 30 s later.
     */
    private fun failSession(sessionId: String, reason: String) {
        val channel = sessions.remove(sessionId) ?: return
        failPendingOf(channel, reason)
        channel.markDetached()
    }

    private fun failAllPending(reason: String) {
        val channels = pending.values.map { it.channel }.toSet()
        channels.forEach { failPendingOf(it, reason) }
        pending.clear()
    }

    /**
     * Forget every session channel: a session belongs to one socket, so nothing survives a
     * close or a reconnect of the shared connection.
     */
    private fun detachAllSessions() {
        sessions.values.forEach { it.markDetached() }
        sessions.clear()
    }

    private fun failPendingOf(channel: SessionChannel, reason: String) {
        val owned = pending.entries.filter { it.value.channel === channel }
        for ((globalId, request) in owned) {
            if (!pending.remove(globalId, request)) {
                continue
            }
            val error = mapper.createObjectNode()
            error.put(EventDispatcher.ID_PROPERTY, request.originalId)
            val body = error.putObject(EventDispatcher.ERROR_PROPERTY)
            body.put("code", SESSION_LOST_ERROR_CODE)
            body.put("message", reason)
            channel.deliver(error.toString())
        }
    }

    companion object {
        const val SESSION_ID_PROPERTY = "sessionId"
        const val DETACHED_FROM_TARGET = "Target.detachedFromTarget"

        /** The CDP "server error" code; callers treat it as a failed invocation. */
        const val SESSION_LOST_ERROR_CODE = -32000
    }
}
