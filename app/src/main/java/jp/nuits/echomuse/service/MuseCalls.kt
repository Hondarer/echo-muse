package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/** A call that Muse has asked for, in which it speaks first. */
internal class MuseBriefing(text: String) : CallBriefing(text, MuseCalls.START) {
    override val byDevice = true
}

/** Lets Muse start a call by itself, with a chime, under the same conditions as a call for a new notice. See [AutoCalls]. */
internal class MuseCalls(
    private val state: () -> EchoMuseUiState,
    private val inCall: () -> Boolean,
    /** Whether it has been quiet around the device. */
    private val roomQuiet: () -> Boolean,
    private val chime: suspend () -> Unit,
    /** Starts a call about the topic. Returns false if that is not possible. */
    private val call: (topic: String) -> Boolean,
) {
    private val starting = AtomicBoolean()

    suspend fun start(params: JSONObject): JSONObject {
        val topic = (params.opt("topic") as? String)?.trim().orEmpty()
        if (topic.isEmpty() || topic.length > MAX_TOPIC) throw CommandFailure("invalid_params", "topic must have 1 to $MAX_TOPIC characters")
        if (!starting.compareAndSet(false, true)) return refused(listOf("call_starting"))
        try {
            // Before the chime, which the microphone hears, too.
            blocks(roomQuiet()).let { if (it.isNotEmpty()) return refused(it) }
            chime()
            // The user may have started a call or touched something meanwhile.
            blocks(quiet = true).let { if (it.isNotEmpty()) return refused(it) }
            if (!call(topic)) return refused(listOf("unavailable"))
            return JSONObject().put("started", true).put("note", "The device asks you in the chat to begin. End this turn now, and speak about the topic only when asked.")
        } finally {
            starting.set(false)
        }
    }

    private fun blocks(quiet: Boolean): List<String> {
        val st = state()
        val all = listOfNotNull("in_call".takeIf { inCall() || st.callPhase != CallPhase.IDLE }) + AutoCalls.noticeBlocks(st, quiet) +
            // The device is about to read a notice to the user.
            listOfNotNull("notice_first".takeIf { st.heldNotices.isNotEmpty() })
        return all.ifEmpty { if (st.mayStartCall()) all else listOf("unavailable") }
    }

    private fun refused(reasons: List<String>) = JSONObject().put("started", false).put("blocked_by", JSONArray(reasons))
        .put("message", "No call was started. Do not try again and again. If it matters, leave a message in the chat or a card instead.")

    fun command(allowed: () -> Unit) = Command(
        name = START,
        description = "Start a voice call on this Echo Show yourself, with a chime, and speak first (もふこから話しかける). Only when the user asked for it or it cannot wait, never in a call. " +
            "It starts only where a notice would, see ${AutoCalls.STATUS}. Otherwise blocked_by tells why.",
        required = mapOf("topic" to Parameter(JsonType.STRING, "What you want to talk about, with all facts you need, up to $MAX_TOPIC characters. The device hands it back to you as the call starts.")),
        timeoutMs = 30_000L,
    ) { params ->
        try {
            allowed()
            start(params).also { CallDiagnostics.record(START, if (it.getBoolean("started")) "ok" else "unavailable") }
        } catch (e: CommandFailure) {
            CallDiagnostics.record(START, e.code)
            throw e
        }
    }

    companion object {
        const val START = "echo_muse.auto_call.start"
        const val MAX_TOPIC = 1_000
    }
}
