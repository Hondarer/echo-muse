package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/** A call that Muse has asked for, in which it speaks first. */
internal class MuseBriefing(text: String, val report: CallReport) : CallBriefing(text, MuseCalls.START) {
    override val byDevice = true
}

/** Lets Muse start a call by itself, with a chime, under the same conditions as a call for a new notice. See [AutoCalls]. */
internal class MuseCalls(
    private val state: () -> EchoMuseUiState,
    private val inCall: () -> Boolean,
    /** Whether it has been quiet around the device. */
    private val roomQuiet: () -> Boolean,
    private val chime: suspend () -> Unit,
    /** Gives the ID of a chat by its name or ID, null for the main chat. Throws [CommandFailure] if there is none. */
    private val chat: suspend (name: String) -> String?,
    /** Starts a call about the topic. Returns false if that is not possible. */
    private val call: (report: CallReport) -> Boolean,
) {
    private val starting = AtomicBoolean()

    /** The latest call that Muse has started since the start of the app. */
    @Volatile var last: CallReport? = null
        private set

    suspend fun start(params: JSONObject): JSONObject {
        val topic = (params.opt("topic") as? String)?.trim().orEmpty()
        if (topic.isEmpty() || topic.length > MAX_TOPIC) throw CommandFailure("invalid_params", "topic must have 1 to $MAX_TOPIC characters")
        val reportTo = params.opt("report_to")?.takeUnless { it == JSONObject.NULL }?.let {
            (it as? String)?.trim()?.takeIf { name -> name.length in 1..MAX_CHAT } ?: throw CommandFailure("invalid_params", "report_to must be the name or ID of a chat")
        }
        if (!starting.compareAndSet(false, true)) return refused(listOf("call_starting"))
        try {
            val chatId = reportTo?.let { chat(it) }
            // Before the chime, which the microphone hears, too.
            blocks(roomQuiet()).let { if (it.isNotEmpty()) return refused(it) }
            chime()
            // The user may have started a call or touched something meanwhile.
            blocks(quiet = true).let { if (it.isNotEmpty()) return refused(it) }
            val report = CallReport(topic, chatId)
            if (!call(report)) return refused(listOf("unavailable"))
            last = report
            return JSONObject().put("started", true).put("note", "The device asks you in the chat to begin. End this turn now, and speak about the topic only when asked. " +
                "After the call, the device tells the chat ${if (reportTo == null) "Main" else "in report_to"} how it ended, for example that nobody answered. Do not wait for it.")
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
            "It starts only where a notice would, see ${AutoCalls.STATUS}. Otherwise blocked_by tells why. " +
            "To only tell something that needs no answer, call ${MuseEnd.COMMAND} in the call before you speak: it then ends after your words.",
        required = mapOf("topic" to Parameter(JsonType.STRING, "What you want to talk about, with all facts you need, up to $MAX_TOPIC characters. The device hands it back to you as the call starts.")),
        optional = mapOf("report_to" to Parameter(JsonType.STRING, "The chat that is told how the call ended, such as that nobody answered: the chat you are in now. Its ID, or a name from echo_muse.chat.list. Main if missing.")),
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
        const val MAX_CHAT = 200
    }
}
