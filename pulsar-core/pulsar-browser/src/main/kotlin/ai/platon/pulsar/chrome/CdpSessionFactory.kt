package ai.platon.pulsar.chrome

import ai.platon.pulsar.api.model.DevToolsConfig
import ai.platon.pulsar.chrome.protocol.transport.CdpChannelRpc
import ai.platon.pulsar.chrome.protocol.transport.CdpConnectionMux
import ai.platon.pulsar.chrome.protocol.transport.ChromeDevToolsImpl
import ai.platon.pulsar.chrome.util.ChromeIOException
import ai.platon.pulsar.common.getLogger
import com.fasterxml.jackson.databind.JsonNode
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The public way to drive **several tabs over one browser-level CDP socket** (issue #20).
 *
 * [createDevToolsService] with a single `targetSessionId` can only host one tab: the session id
 * is fixed when the client is built. An engine whose targets are connection-scoped (lightpanda
 * `serve`, Chrome's built-in remote debugging) instead needs one socket, one multiplexer and one
 * `Target.attachToTarget` per tab. This factory is that seam, implemented with public API only:
 *
 * ```kotlin
 * createCdpSessionFactory(createTransport(URI.create("ws://127.0.0.1:9222/devtools/browser/x")))
 *     .use { sessions ->
 *         val driver = sessions.attach(targetId)   // one ChromeDevToolsService per tab
 *     }
 * ```
 *
 * **Transport ownership.** A [Transport] has exactly one message-handler slot, and the factory's
 * multiplexer owns it for the whole lifetime of the factory. Do not add a message handler to
 * [transport] yourself, and do not build a second client over it: every frame would be consumed
 * twice. Build all clients for that socket through this factory. When the factory is created with
 * `ownsTransport = true` its [close] also closes the transport; otherwise the caller keeps
 * ownership and stays responsible for closing the socket.
 *
 * Sessions are not resurrected: after the socket is lost, [attach] has to be called again for
 * every target (a flattened session belongs to the socket that created it, see issue #20 §5).
 */
interface CdpSessionFactory : AutoCloseable {
    /** `true` while the shared socket is open and the factory was not closed. */
    val isOpen: Boolean

    /** The `sessionId` of every currently attached target. */
    val attachedSessionIds: Set<String>

    /**
     * Attach to [targetId] with `flatten = true` and return its devtools client.
     *
     * Repeated calls for the same target return the client created by the first call.
     *
     * @throws ChromeIOException when the factory is closed or the browser refuses the attach.
     */
    fun attach(targetId: String): ChromeDevToolsService

    /** Detach [targetId]'s session and close its devtools client. No-op for an unknown target. */
    fun detach(targetId: String)

    /** Close every session client and, when owned, the shared transport. */
    override fun close()
}

/**
 * Create a [CdpSessionFactory] over [transport].
 *
 * @param transport The browser-level CDP socket. Its message handler is taken over by the
 *   returned factory, see the interface documentation.
 * @param config The devtools read timeout and related settings, shared by every session.
 * @param ownsTransport When `true`, closing the factory also closes [transport].
 */
fun createCdpSessionFactory(
    transport: Transport,
    config: DevToolsConfig = DevToolsConfig(),
    ownsTransport: Boolean = false,
): CdpSessionFactory = MuxCdpSessionFactory(transport, config, ownsTransport)

private class MuxCdpSessionFactory(
    private val transport: Transport,
    private val config: DevToolsConfig,
    private val ownsTransport: Boolean,
) : CdpSessionFactory {

    private data class AttachedSession(val sessionId: String, val devTools: ChromeDevToolsService)

    private val logger = getLogger(this)
    private val closed = AtomicBoolean()
    private val mux = CdpConnectionMux(transport, ownsTransport, name = "cdp-session-factory")
    private val rpc = CdpChannelRpc(
        mux.browserChannel(receivesBrowserEvents = false),
        "cdp-session-factory",
    )
    private val sessions = ConcurrentHashMap<String, AttachedSession>()

    override val isOpen: Boolean get() = !closed.get() && mux.isOpen

    override val attachedSessionIds: Set<String>
        get() {
            val active = mutableSetOf<String>()
            val iterator = sessions.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.value.devTools.isOpen) {
                    active += entry.value.sessionId
                } else {
                    iterator.remove()
                }
            }
            return active
        }

    override fun attach(targetId: String): ChromeDevToolsService {
        require(targetId.isNotBlank()) { "The CDP target id must not be blank" }
        if (!isOpen) {
            throw ChromeIOException("The CDP session factory is closed | target=$targetId")
        }
        val session = sessions.compute(targetId) { _, existing ->
            if (existing != null && existing.devTools.isOpen) {
                existing
            } else {
                existing?.let { stale ->
                    runCatching {
                        rpc.command("Target.detachFromTarget", mapOf("sessionId" to stale.sessionId))
                    }
                    runCatching { stale.devTools.close() }
                }
                attach0(targetId)
            }
        } ?: throw ChromeIOException("Failed to attach the CDP target | $targetId")
        return session.devTools
    }

    override fun detach(targetId: String) {
        val session = sessions.remove(targetId) ?: return
        runCatching { rpc.command("Target.detachFromTarget", mapOf("sessionId" to session.sessionId)) }
            .onFailure {
                logger.debug("Failed to detach the CDP session | {} | {}", session.sessionId, it.message)
            }
        runCatching { session.devTools.close() }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        sessions.values.forEach { runCatching { it.devTools.close() } }
        sessions.clear()
        runCatching { rpc.close() }
        mux.close()
    }

    private fun attach0(targetId: String): AttachedSession {
        val result: JsonNode = rpc.command(
            "Target.attachToTarget",
            mapOf("targetId" to targetId, "flatten" to true),
        )
        val sessionId = result.get("sessionId")?.asText()?.takeIf { it.isNotBlank() }
            ?: throw ChromeIOException("Target.attachToTarget returned no sessionId | $targetId")

        val devTools = ChromeDevToolsImpl(
            mux.browserChannel(),
            mux.sessionChannel(sessionId),
            config,
        )
        logger.debug("Attached to target {} | session {}", targetId, sessionId)
        return AttachedSession(sessionId, devTools)
    }

    override fun toString(): String =
        "CdpSessionFactory(open=$isOpen, sessions=${sessions.size})"
}
