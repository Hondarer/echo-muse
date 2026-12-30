package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CallSilenceTimer
import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

/** A talk from the phone that the user wants to go on with on this device. */
data class ContinuedTalk(
    val topic: String,
    /** What was said and decided. */
    val summary: String,
    /** What to talk about next, or empty. */
    val next: String,
    val time: LocalDateTime,
    val id: String = UUID.randomUUID().toString(),
)

/**
 * Keeps the talk that Muse handed over until the user has gone on with it.
 * A call cannot move between devices, and may know nothing of the talk before it, so Muse hands over the gist.
 */
internal class ContinuedTalks(
    private val state: MutableStateFlow<EchoMuseUiState>,
    private val clock: () -> LocalDateTime = LocalDateTime::now,
) {
    /** Also after the card is gone, because Muse may need it later in the call. */
    private var last: Pair<String, ContinuedTalk>? = null
    /** Muse has begun with the card's talk in a call. */
    private var begun: String? = null
    private val lines = mutableSetOf<String>()

    /** The talk of the card on the standby screen. */
    val waiting get() = state.value.talk

    /** Only the newest talk waits. */
    @Synchronized
    fun put(owner: String, talk: ContinuedTalk) {
        last = owner to talk
        begun = null
        state.update { it.copy(talk = talk) }
    }

    @Synchronized
    fun close(id: String) = state.update { if (it.talk?.id == id) it.copy(talk = null) else it }

    fun closeOld() {
        waiting?.takeIf(::isOld)?.let { close(it.id) }
    }

    private fun isOld(talk: ContinuedTalk) = Duration.between(talk.time, clock()) >= KEPT

    /** Call when a call starts. What Muse began in an earlier call may not have reached the user. */
    @Synchronized
    fun callStarts() {
        begun = null
        lines.clear()
    }

    @Synchronized
    fun begins(id: String) {
        begun = id
    }

    fun hasBegun(id: String) = begun == id

    /** The user said something. After Muse has begun with the talk, it goes on in this call, and the card has served its purpose. */
    @Synchronized
    fun heard(line: String) {
        // The text of a line can change later.
        if (lines.add(line)) begun?.let(::close)
    }

    @Synchronized
    fun read(owner: String): JSONObject {
        val talk = last?.takeIf { it.first == owner && !isOld(it.second) }?.second
            ?: return JSONObject().put("found", false).put("do", "Say that no talk was handed over to this device, and ask what it was about.")
        // Only during a call does the user go on with it.
        if (state.value.callPhase != CallPhase.IDLE) begun = talk.id
        return JSONObject().put("found", true).put("topic", talk.topic).put("summary", talk.summary).put("next", talk.next)
            .put("time", TIME.format(talk.time)).put("do", "Go on with this talk as if it had never stopped. Do not read the summary aloud.")
    }

    /** [arrived] is called with a new talk. */
    fun commands(owner: String, allowed: () -> Unit, arrived: () -> Unit): List<Command> = listOf(
        Command(
            HAND_OVER,
            "Hand the present talk over to this Echo Show. Call it when the user, in the chat or in a call on the phone, wants to go on here, " +
                "such as \"続きは Echo で\", \"この会話の続きを echo でして\", \"エコーに引き継いで\" or \"continue on the Echo\". The Echo Show knows nothing of the talk, so pass all it needs. " +
                "It shows a card and waits: the talk goes on when the user taps the card or says the wake word. " +
                "Then tell the user in one short sentence that it is ready there. Only the newest talk is kept, for an hour.",
            required = mapOf(
                "topic" to Parameter(JsonType.STRING, "What the talk is about, for the card. At most 20 Japanese or 40 Latin characters, in the language of the user."),
                "summary" to Parameter(JsonType.STRING, "What was said and decided, with the names, numbers and dates needed to go on. At most $SUMMARY characters."),
            ),
            optional = mapOf("next" to Parameter(JsonType.STRING, "The open question or next step to begin with, in a few words.")),
        ) { args ->
            allowed()
            handOver(owner, args).also { arrived() }
        },
        Command(
            READ,
            "Read the talk that was last handed over to this Echo Show. In a call on it, the device itself may speak the first words about that talk, " +
                "which you may not know. So if the user says \"続き\" or answers something that you did not ask, call this before you reply. " +
                "Never ask the user what it is about before that.",
        ) {
            allowed()
            read(owner).also { CallDiagnostics.record(READ, if (it.getBoolean("found")) "ok" else "not_found") }
        },
    )

    fun handOver(owner: String, args: JSONObject): JSONObject {
        try {
            put(owner, talk(args))
        } catch (e: CommandFailure) {
            CallDiagnostics.record(HAND_OVER, e.code)
            throw e
        }
        CallDiagnostics.record(HAND_OVER, "ok")
        return JSONObject().put("ready", true).put("in_call", state.value.callPhase != CallPhase.IDLE)
    }

    private fun talk(args: JSONObject): ContinuedTalk {
        fun text(name: String, limit: Int) = sanitizeDisplayText(args.optString(name)).trim().take(limit)
        val topic = text("topic", TOPIC).replace(Regex("\\s+"), " ")
        val summary = text("summary", SUMMARY)
        if (topic.isEmpty() || summary.isEmpty()) throw CommandFailure("bad_params", "topic and summary must not be empty")
        return ContinuedTalk(topic, summary, text("next", NEXT).replace(Regex("\\s+"), " "), clock())
    }

    companion object {
        const val HAND_OVER = "echo_muse.talk.hand_over"
        const val READ = "echo_muse.talk.read"
        const val OPERATION = "talk.continue"
        /**
         * Muse once took "この会話の続きを echo でして" for a change of the chat for calls. The results of the chat commands say this as well,
         * because they reach Muse even if it still has older descriptions.
         */
        const val NOT_A_SWITCH = "Not for going on with the present talk on the Echo (\"続きは Echo で\"): " +
            "for that, do not switch or create a chat, but call $HAND_OVER with topic (a few words) and summary (what was said and decided)."
        fun undoSwitch(before: String) = "If the user only wanted to go on with the present talk on the Echo, this was the wrong command: " +
            "switch back to \"$before\" and call $HAND_OVER with topic (a few words) and summary (what was said and decided). Do not say it is ready before that."
        val KEPT: Duration = Duration.ofHours(1)
        private const val TOPIC = 60
        private const val SUMMARY = 1_500
        private const val NEXT = 200
        private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    }
}

/** In a call that the user started by voice or with the usual button. What the user asks for comes first. */
internal class TalkOffer(
    private val talk: ContinuedTalk,
    private val talks: ContinuedTalks,
    state: StateFlow<EchoMuseUiState>,
    silenceTimer: CallSilenceTimer,
    private val ask: suspend () -> ReplyLine?,
    load: suspend (ReplyLine) -> MuseSpeech.Clip?,
    play: suspend (ReplyLine, MuseSpeech.Clip) -> Unit,
) : CallOpening {
    private val spoken = SpokenReply(ContinuedTalks.OPERATION, state, silenceTimer, load, play)

    override fun stop() = spoken.stop()

    /** Never fails, so that the user can still talk in the call. */
    override suspend fun run() {
        try {
            val moment = QuietMoment()
            spoken.waitFor(moment)
            // The user may have asked for the talk already.
            if (!isWanted()) return
            CallDiagnostics.record(ContinuedTalks.OPERATION, "requested")
            spoken.run(
                moment, ask,
                ready = { museSpoke -> isWanted().also { if (it && museSpoke) talks.begins(talk.id) } },
                begin = { talks.begins(talk.id) },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CallDiagnostics.record(ContinuedTalks.OPERATION, "failed")
        }
    }

    private fun isWanted() = talks.waiting?.id == talk.id && !talks.hasBegun(talk.id)
}
