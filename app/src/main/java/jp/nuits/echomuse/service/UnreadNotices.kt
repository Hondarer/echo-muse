package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.time.format.DateTimeFormatter

/** The notices that the user has neither closed nor dealt with in a call, oldest first. */
internal class UnreadNotices(
    private val state: MutableStateFlow<EchoMuseUiState>,
    /** What the user is asked to say after each notice in a call that the device started. */
    private val phrase: () -> String = { "I got the message" },
) {
    /** What Muse was last told. Its numbers stay valid while notices come and go. */
    @Volatile var told = emptyList<MuseNotice>()
        private set
    private val seen = linkedSetOf<String>()
    /** The device started the call. Muse then reads one notice at a time, and the user confirms each. */
    @Volatile private var guided = false
    /** Read aloud in such a call, now or earlier. Without a confirmation, they come after the new ones. */
    private val presented = linkedSetOf<String>()
    /** The user has said something since the notice was read. */
    @Volatile private var answered = false
    private val lines = mutableSetOf<String>()

    /** Returns true if the notice is new. One that is known only gets its new content, unless it has been read. If [held], the standby screen does not show it until [show]. */
    @Synchronized
    fun put(notice: MuseNotice, held: Boolean = false): Boolean {
        if (!seen.add(notice.id)) {
            change(notice.id) { notice.copy(images = it.images) }
            return false
        }
        if (seen.size > 256) seen.remove(seen.first())
        state.update {
            it.copy(
                notices = (it.notices + notice).takeLast(MuseNotices.MAX_KEPT),
                heldNotices = if (held) it.heldNotices + notice.id else it.heldNotices,
            )
        }
        return true
    }

    /** Shows them on the standby screen as well, all of them without [ids]. */
    fun show(ids: Set<String>? = null) = state.update { it.copy(heldNotices = if (ids == null) emptySet() else it.heldNotices - ids) }

    fun change(id: String, change: (MuseNotice) -> MuseNotice) =
        state.update { it.copy(notices = it.notices.map { notice -> if (notice.id == id) change(notice) else notice }) }

    /** Call when a call starts. Numbers from an earlier call no longer count. Set [guide] if the device started the call. */
    @Synchronized
    fun forgetTold(guide: Boolean = false) {
        told = emptyList()
        guided = guide
        answered = false
        lines.clear()
    }

    /** The user said something. The text of a line can change later, which is not another answer. */
    @Synchronized
    fun heard(line: String) {
        if (lines.add(line)) answered = true
    }

    /** What the user said until now is no answer to the notice that was just read. */
    @Synchronized
    fun awaitAnswer() {
        answered = false
    }

    fun remove(ids: Collection<String>) =
        state.update { it.copy(notices = it.notices.filter { notice -> notice.id !in ids }) }

    /** The oldest notices that fit in one message to Muse, at least one if there is any. In a guided call, the current one. */
    @Synchronized
    fun tell(): List<MuseNotice> {
        if (guided) {
            val all = state.value.notices
            val current = told.firstNotNullOfOrNull { old -> all.find { it.id == old.id } }
                ?: all.firstOrNull { it.id !in presented } ?: all.firstOrNull()
            current?.let { presented.add(it.id) }
            presented.retainAll(all.mapTo(mutableSetOf()) { it.id })
            told = listOfNotNull(current)
            return told
        }
        var chars = 0
        val list = state.value.notices.let { all ->
            all.filterIndexed { i, notice ->
                chars += notice.text.length
                i == 0 || chars <= MAX_CHARS
            }
        }
        told = list
        return list
    }

    /** Marks the first [count] of the told notices as read. */
    @Synchronized
    fun markRead(count: Int): JSONObject {
        if (count !in 1..told.size) {
            throw CommandFailure("bad_params", "count must be from 1 to ${told.size}. Call $LIST for the unread messages.")
        }
        remove(told.take(count).map { it.id })
        return JSONObject().put("unread", state.value.notices.size)
    }

    /** Marks the current notice of a guided call as read and gives the next one. Does nothing before the user has answered. */
    suspend fun confirm(count: Int): JSONObject {
        // The text of the user can arrive just after the command.
        withTimeoutOrNull(ANSWER_MS) { while (!answered) delay(50) }
        return synchronized(this) {
            // Muse does not get the reason of a failed command.
            if (!answered) return JSONObject().put("marked", false).put("reason", "no_answer").put("do", WAIT)
            val result = markRead(count)
            answered = false
            told = emptyList()
            val next = tell()
            if (next.isEmpty()) guided = false
            result.put("marked", true)
            if (next.isEmpty()) result.put("do", "$PICKED $DONE")
            else result.put("next", describe(1, next.single())).put("do", "$PICKED ${step()}")
        }
    }

    /** What Muse says before the first message, if the user asks for them. */
    private fun opening(count: Int) = when (count) {
        0 -> null
        1 -> "Before you read it, say that there is a message. Do not say the number. $ONCE"
        else -> "Before you read the first, say that there are $count messages. $ONCE"
    }

    private fun step() = "Tell the user this message now, without asking first. Do not say how many are left. $SHOW Then ask the user to say \"${phrase()}\" " +
        "if they got it, or, if the message offers options, ask which one they pick. " +
        "If the user agrees in any words or picks any of the options, call $MARK_READ with count=1, which gives the next message. " +
        "If the user does not want to hear it or refuses the message itself, call $LATER. If the user asks something about it, answer and ask again. " +
        "Never call either before the user has answered. $STAY"

    private fun describe(number: Int, notice: MuseNotice) =
        JSONObject().put("number", number).put("time", TIME.format(notice.time)).put("text", notice.text)
            .put("picture", if (notice.images.isEmpty()) NOT_HERE else HERE)

    fun listed(): JSONObject {
        val list = tell()
        val result = JSONObject().put("unread", state.value.notices.size)
            .put("messages", JSONArray(list.mapIndexed { i, notice -> describe(i + 1, notice) }))
        if (guided && list.isNotEmpty()) result.put("do", step()) else opening(list.size)?.let { result.put("opening", it) }
        return result
    }

    /** [leave] ends the call after Muse's next words. */
    fun commands(allowed: () -> Unit, leave: () -> Unit = {}): List<Command> = listOf(
        Command(
            LIST,
            "List the messages you sent on your own, such as reminders, that the user has not read on this device yet. Oldest first. " +
                "This device asks about them at the start of a call. If the user then says something short such as \"yes\", \"はい\" or \"確認して\", " +
                "it is about these messages (お知らせ) and not about an earlier topic: call this and read them aloud. " +
                "The picture field says what to do about a picture. Never wait for the user to ask for it. If the result has a do field, follow that instead.",
        ) {
            allowed()
            listed().also { CallDiagnostics.record(LIST, "ok") }
        },
        Command(
            MARK_READ,
            "Mark unread messages on this device as read. Call it after you read them aloud, or when the user does not want to hear them. " +
                "Do not call it while the user has not answered. When the user says that they got a message, such as \"分かった\" or \"ありがとう\", " +
                "call this first and only then answer. The same goes when a message offers options and the user picks one, " +
                "whichever it is, even \"しない\" or \"あとで\": call this first, then do what they picked. If the result has a do field, follow it at once. " +
                "The answer of the user to a message is not a goodbye, so do not end the call after this.",
            required = mapOf("count" to Parameter(JsonType.INTEGER, "How many to mark, counted from the oldest of those last listed.")),
        ) { args ->
            allowed()
            try {
                val count = args.optInt("count")
                val result = if (guided) confirm(count) else markRead(count)
                result.also { CallDiagnostics.record(MARK_READ, if (it.optBoolean("marked", true)) "ok" else "no_answer") }
            } catch (e: CommandFailure) {
                CallDiagnostics.record(MARK_READ, e.code)
                throw e
            }
        },
        Command(
            LATER,
            "Only in a call that this device started to tell the user unread messages: call it if the user refuses a message itself or does not " +
                "want to hear it now. The messages stay unread, and the call ends after your next words. " +
                "Picking an option that a message offers is no refusal. Do not call it while the user has not answered.",
        ) {
            allowed()
            val ends = guided
            if (ends) leave()
            CallDiagnostics.record(LATER, if (ends) "ok" else "no_call")
            JSONObject().put("ends", ends).put("do", if (ends) LEAVE else "This is a normal call, so go on with it.")
        },
    )

    companion object {
        const val LIST = "echo_muse.notices.list"
        const val MARK_READ = "echo_muse.notices.mark_read"
        const val LATER = "echo_muse.notices.later"
        private const val MAX_CHARS = 4_000
        private const val ANSWER_MS = 2_000L
        private const val ONCE = "Leave this out if you have already said it in this call."
        private const val WAIT = "The user has not answered. Say nothing and wait for the answer. Do not go on to another message."
        /** The next message must not make Muse forget what the user chose in the last one. */
        private const val PICKED = "If the user picked an option of the last message, first do what they picked and say so in a few words."
        /** Muse once ended the call by itself right after the last message was confirmed. */
        private const val STAY = "Do not end the call: the user has confirmed a message and not said goodbye."
        private const val DONE = "Say in a few words that there are no more messages, and ask whether there is anything else. $STAY " +
            "Only once the user has nothing else, you may call ${MuseEnd.COMMAND} and then say a short goodbye."
        private const val LEAVE = "Answer in one short sentence that the message stays for later. Do not ask anything."
        private const val SHOW = "If it is about a disaster, a warning or the weather, first show that on the screen with " +
            "${Disasters.SHOW} or ${Disasters.WEATHER}. Follow the picture field."
        private const val HERE = "This screen shows it by itself while you read the text word for word. Do not send it again."
        private const val NOT_HERE =
            "If you sent a picture with this message, show it with ${MusePictures.COMMAND} right before you read the text. Otherwise just read the text."
        private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

        /** [note] follows the text of those whose pictures the device has. */
        fun lines(notices: List<MuseNotice>, note: (Int) -> String = { "" }) = notices.withIndex().joinToString("\n") { (i, notice) ->
            "${i + 1}. (${TIME.format(notice.time)}) ${notice.text}" +
                notice.images.size.takeIf { it > 0 }?.let { " " + note(it) }.orEmpty()
        }
    }
}
