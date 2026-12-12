package ai.platon.pulsar.chrome.compat.patch

import ai.platon.pulsar.chrome.Transport
import ai.platon.pulsar.chrome.TransportFactory
import ai.platon.pulsar.common.getLogger
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer

/**
 * The one place an engine's [CdpPatch] is applied to the wire.
 *
 * The DevTools client registers its dispatcher directly on the transport it was given, so the
 * transport boundary is the only point where an engine's payloads can be repaired without
 * touching the shared decoder. Wrapping the socket — instead of the client — also covers every
 * CDP path above it with no extra hooks: plain browser/page sockets, the single-socket
 * multiplexer and its session channels all send and receive through a [Transport].
 *
 * The connection lifecycle ([connect], [reconnect], [close], [isOpen]) is always delegated
 * unchanged; only frames are rewritten, and only into frames that keep their routing fields (see
 * [CdpFrameContract]). A patch that throws, returns an empty or invalid frame, or changes `id` /
 * `method` / `sessionId` must never take the session down: the offending result is dropped, the
 * raw frame is forwarded, and the first violation is logged with its cause (later ones go to
 * debug).
 *
 * @param delegate the real transport.
 * @param patch the engine's repair; see [CdpPatch].
 */
class CdpPatchTransport(
    private val delegate: Transport,
    private val patch: CdpPatch,
) : Transport {

    private val logger = getLogger(this)
    private val violationReported = AtomicBoolean()

    override val isOpen: Boolean get() = delegate.isOpen

    override fun connect(uri: URI) = delegate.connect(uri)

    override suspend fun send(message: String) {
        delegate.send(adapt(message, outbound = true))
    }

    override fun addMessageHandler(consumer: Consumer<String>) {
        delegate.addMessageHandler(Consumer { message -> consumer.accept(adapt(message, outbound = false)) })
    }

    override suspend fun reconnect(): Boolean = delegate.reconnect()

    override fun close() = delegate.close()

    override fun toString(): String = "CdpPatchTransport($delegate)"

    private fun adapt(frame: String, outbound: Boolean): String {
        val patched = try {
            if (outbound) patch.patchCommand(frame) else patch.patchEvent(frame)
        } catch (e: Throwable) {
            report(frame, outbound, "the patch threw: ${e.message}", e)
            return frame
        }

        // The overwhelming majority of frames are untouched; only a rewritten frame needs the
        // contract check, so the routing fields are parsed at most once per repair.
        if (patched == frame) {
            return frame
        }
        val violation = CdpFrameContract.violation(frame, patched, outbound)
        if (violation != null) {
            report(frame, outbound, violation, null)
            return frame
        }
        return patched
    }

    private fun report(frame: String, outbound: Boolean, reason: String, error: Throwable?) {
        val direction = if (outbound) "command" else "event"
        val method = CdpFrameContract.methodOf(frame)
        if (!violationReported.compareAndSet(false, true)) {
            logger.debug("Dropped a CDP patch result on {} ({}) | {}", direction, method, reason)
            return
        }
        if (error != null) {
            logger.warn(
                "Dropped a CDP patch result on {} ({}); the raw frame is forwarded | {} | {}",
                direction, method, delegate, reason, error
            )
        } else {
            logger.warn(
                "Dropped a CDP patch result on {} ({}); the raw frame is forwarded | {} | {}",
                direction, method, delegate, reason
            )
        }
    }
}

/**
 * A [TransportFactory] that paints [patch] onto every transport it creates.
 *
 * This is what the engine-aware seams ([CdpPatchRegistry.transportFactoryFor],
 * `createTransport(uri, engineId, factory)`) hand out, so the classes that open sockets stay
 * unaware of engines: they just call the factory they were given. A transport that already
 * carries a patch is passed through, so a patch is never applied twice.
 */
internal class CdpPatchTransportFactory(
    private val delegate: TransportFactory,
    private val patch: CdpPatch,
) : TransportFactory {
    override fun create(uri: URI): Transport {
        val transport = delegate.create(uri)
        return if (transport is CdpPatchTransport) transport else CdpPatchTransport(transport, patch)
    }

    override fun toString(): String = "CdpPatchTransportFactory($delegate)"
}
