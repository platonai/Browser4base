package ai.platon.pulsar.chrome.compat.patch

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper

/**
 * The frame-level rules every [CdpPatch] obeys, enforced once when a patch is built and once per
 * rewritten frame at the transport boundary.
 *
 * A CDP frame is not only a payload, it is also a routing envelope: `id` correlates a response
 * with its request, `method` selects the listener and `sessionId` decides which tab of a
 * multiplexed single socket owns the frame. A patch may rewrite `params`; rewriting `id` or
 * `sessionId` breaks routing in a way its author cannot see, so both are compared before a
 * rewritten frame is allowed through. Only in the command direction may `method` change — an
 * engine may need a different command name — because a request is correlated by `id` alone.
 */
internal object CdpFrameContract {
    private val mapper = ObjectMapper()

    private const val ID = "id"
    private const val METHOD = "method"
    private const val SESSION_ID = "sessionId"

    /** Command frames any patch must survive: a plain request and one with session context. */
    private val COMMAND_SAMPLES = listOf(
        """{"id":1,"method":"Page.enable","params":{}}""",
        """{"id":2,"method":"Runtime.callFunctionOn","params":{"functionDeclaration":"1"},"sessionId":"S1"}""",
    )

    /** Event frames any patch must survive: a browser event and a session event. */
    private val EVENT_SAMPLES = listOf(
        """{"method":"Network.requestWillBeSent","params":{"request":{"url":"https://example.com","method":"GET","headers":{}}}}""",
        """{"method":"Target.detachedFromTarget","params":{"sessionId":"S1"},"sessionId":"S1"}""",
    )

    /**
     * Verify the outbound half of [patch]: purity (no throw), totality (samples come back as valid
     * frames), idempotency (a second application changes nothing) and preservation of `id` /
     * `sessionId`.
     *
     * @return the first violation in human-readable form, or `null` when the patch obeys the
     * contract.
     */
    fun verifyCommand(patch: CdpCommandPatch): String? {
        for (sample in COMMAND_SAMPLES) {
            check(sample, outbound = true, apply = patch::patchCommand)?.let { return it }
        }
        return null
    }

    /**
     * Verify the inbound half of [patch]: as [verifyCommand], plus `method` must survive — the
     * event dispatcher selects a listener by it.
     */
    fun verifyEvent(patch: CdpEventPatch): String? {
        for (sample in EVENT_SAMPLES) {
            check(sample, outbound = false, apply = patch::patchEvent)?.let { return it }
        }
        return null
    }

    /**
     * The reason [patched] cannot replace [original], or `null` when it can.
     *
     * @param outbound `true` for an outbound command frame (JVM -> engine), where `id` and
     *   `sessionId` must survive but `method` may be rewritten; `false` for a received frame,
     *   where `method` must survive too because the dispatcher routes on it.
     */
    fun violation(original: String, patched: String, outbound: Boolean): String? {
        if (patched.isEmpty()) {
            return "the patch returned an empty frame"
        }
        val before = readTree(original) ?: return null
        val after = readTree(patched) ?: return "the patch returned invalid JSON"
        val fields = if (outbound) listOf(ID, SESSION_ID) else listOf(ID, METHOD, SESSION_ID)
        for (field in fields) {
            if (before.get(field) != after.get(field)) {
                return "the patch changed '$field'"
            }
        }
        return null
    }

    /** The `method` of [frame], or `null` when it is not a JSON frame carrying one. */
    fun methodOf(frame: String): String? =
        readTree(frame)?.get(METHOD)?.takeIf { it.isTextual }?.asText()

    private fun check(sample: String, outbound: Boolean, apply: (String) -> String): String? {
        val once = runCatching { apply(sample) }.getOrElse { return "the patch threw: ${it.message}" }
        violation(sample, once, outbound)?.let { return it }
        val twice = runCatching { apply(once) }
            .getOrElse { return "the patch threw on its own output: ${it.message}" }
        if (twice != once) {
            return "the patch is not idempotent"
        }
        return null
    }

    private fun readTree(frame: String): JsonNode? =
        runCatching { mapper.readTree(frame) }.getOrNull()?.takeIf { it.isObject }
}
