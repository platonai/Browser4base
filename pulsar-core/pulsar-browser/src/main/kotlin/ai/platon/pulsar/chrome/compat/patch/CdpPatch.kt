package ai.platon.pulsar.chrome.compat.patch

/**
 * An outbound (JVM -> engine) rewrite of one raw CDP command frame.
 *
 * A non-Chromium engine that speaks CDP may execute a command differently from what the shared
 * protocol types promise — for example compiling a `Runtime.callFunctionOn` declaration in the
 * wrong JavaScript realm. Such a defect is engine-specific, so it is repaired here, on the wire,
 * instead of in the shared decoder, the driver or the DOM scripts. Core classes never know which
 * engine a patch belongs to; they only apply whatever the engine registered.
 *
 * Contract:
 * - the patch is a pure `String -> String` function: no I/O, no hidden state;
 * - it is **total** — a frame it does not understand is returned unchanged, and it never returns
 *   an empty string or invalid JSON for a valid JSON input;
 * - it is **idempotent** — applying it twice yields the same frame as applying it once;
 * - it keeps the routing envelope: `id` and `sessionId` must survive unchanged. `method` is the
 *   one field a command patch may rewrite, because a request is correlated by `id` alone.
 *
 * `CdpPatchTransport` and [CdpFrameContract] enforce the last three at runtime.
 */
fun interface CdpCommandPatch {
    /** Return [command] repaired, or [command] itself when this patch does not apply. */
    fun patchCommand(command: String): String

    companion object {
        /** The identity patch: every frame is returned unchanged. */
        val NONE: CdpCommandPatch = CdpCommandPatch { it }
    }
}

/**
 * An inbound (engine -> JVM) rewrite of one raw CDP event frame.
 *
 * Engines that omit schema-required event fields would otherwise lose the whole event: the
 * shared decoder rejects a frame whose payload does not match the protocol types, and everything
 * built on that event (network-idle waits, response headers, request tracing) silently loses the
 * data. The repair belongs to the engine that produces the defect, see [CdpCommandPatch] for the
 * contract every implementation obeys.
 *
 * Unlike a command, a received frame is also a routing envelope: `id` (a response),
 * `method` (the listener key, and here it may **not** be rewritten — the dispatcher looks the
 * listener up by it) and `sessionId` (the owning tab of a multiplexed socket) must come back
 * unchanged, because the patch runs before the multiplexer routes the frame. Only `params` may be
 * rewritten.
 */
fun interface CdpEventPatch {
    /** Return [event] repaired, or [event] itself when this patch does not apply. */
    fun patchEvent(event: String): String

    companion object {
        /** The identity patch: every frame is returned unchanged. */
        val NONE: CdpEventPatch = CdpEventPatch { it }
    }
}

/**
 * One browser engine's CDP compatibility patch: its outbound and inbound frame repairs.
 *
 * An engine implements only the halves it needs — an engine that mangles events but executes
 * commands correctly overrides [eventPatch] alone. Implementations live under
 * `ai.platon.pulsar.chrome.compat.patch.<engine>` and are contributed by that engine's plugin
 * through a [CdpPatchProvider]; no core class refers to them.
 */
interface CdpPatch {
    /** The outbound repair; [CdpCommandPatch.NONE] when this engine needs none. */
    val commandPatch: CdpCommandPatch
        get() = CdpCommandPatch.NONE

    /** The inbound repair; [CdpEventPatch.NONE] when this engine needs none. */
    val eventPatch: CdpEventPatch
        get() = CdpEventPatch.NONE

    /** Return [command] repaired for this engine. */
    fun patchCommand(command: String): String = commandPatch.patchCommand(command)

    /** Return [event] repaired for this engine. */
    fun patchEvent(event: String): String = eventPatch.patchEvent(event)

    /**
     * `true` when this patch cannot change any frame, i.e. it is safe to skip wrapping the
     * transport entirely. The default implementation compares against the identity patches, so a
     * patch that intentionally delegates to them also keeps the engine on the zero-copy path.
     *
     * Note that this is a reference comparison: `CdpCommandPatch { it }` is an identity *lambda*,
     * not [CdpCommandPatch.NONE], so a patch built from it is wrapped even though every frame
     * comes back unchanged. That is harmless (the transport forwards identical frames) but it is
     * cheaper to simply not override [commandPatch] / [eventPatch] for a half the engine does not
     * need.
     */
    val isIdentity: Boolean
        get() = commandPatch === CdpCommandPatch.NONE && eventPatch === CdpEventPatch.NONE

    companion object {
        /** The no-op patch used for engines that registered nothing. */
        val NONE: CdpPatch = object : CdpPatch {}
    }
}
