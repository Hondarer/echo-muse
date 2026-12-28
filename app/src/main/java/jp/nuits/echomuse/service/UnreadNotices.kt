package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.time.format.DateTimeFormatter

/** The notices that the user has neither closed nor dealt with in a call, oldest first. */
internal class UnreadNotices(private val state: MutableStateFlow<EchoMuseUiState>) {
    /** What Muse was last told. Its numbers stay valid while notices come and go. */
    private var told = emptyList<String>()

    fun add(notice: MuseNotice) =
        state.update { it.copy(notices = (it.notices + notice).takeLast(MuseNotices.MAX_KEPT)) }

    fun remove(ids: Collection<String>) =
        state.update { it.copy(notices = it.notices.filter { notice -> notice.id !in ids }) }

    /** The oldest notices that fit in one message to Muse, at least one if there is any. */
    @Synchronized
    fun tell(): List<MuseNotice> {
        var chars = 0
        val list = state.value.notices.let { all ->
            all.filterIndexed { i, notice ->
                chars += notice.text.length
                i == 0 || chars <= MAX_CHARS
            }
        }
        told = list.map { it.id }
        return list
    }

    /** Marks the first [count] of the told notices as read. */
    @Synchronized
    fun markRead(count: Int): JSONObject {
        if (count !in 1..told.size) {
            throw CommandFailure("bad_params", "count must be from 1 to ${told.size}. Call $LIST for the unread messages.")
        }
        remove(told.take(count))
        return JSONObject().put("unread", state.value.notices.size)
    }

    fun commands(allowed: () -> Unit): List<Command> = listOf(
        Command(
            LIST,
            "List the messages you sent on your own, such as reminders, that the user has not read on this device yet. Oldest first. " +
                "This device asks about them at the start of a call. If the user then says something short such as \"yes\", \"はい\" or \"確認して\", " +
                "it is about these messages (お知らせ) and not about an earlier topic: call this and read them aloud.",
        ) {
            allowed()
            val list = tell()
            JSONObject().put("unread", state.value.notices.size).put("messages", JSONArray(list.mapIndexed { i, notice ->
                JSONObject().put("number", i + 1).put("time", TIME.format(notice.time)).put("text", notice.text)
            })).also { CallDiagnostics.record(LIST, "ok") }
        },
        Command(
            MARK_READ,
            "Mark unread messages on this device as read. Call it after you read them aloud, or when the user does not want to hear them. " +
                "Do not call it while the user has not answered.",
            required = mapOf("count" to Parameter(JsonType.INTEGER, "How many to mark, counted from the oldest of those last listed.")),
        ) { args ->
            allowed()
            try {
                markRead(args.optInt("count")).also { CallDiagnostics.record(MARK_READ, "ok") }
            } catch (e: CommandFailure) {
                CallDiagnostics.record(MARK_READ, e.code)
                throw e
            }
        },
    )

    companion object {
        const val LIST = "notices.list"
        const val MARK_READ = "notices.mark_read"
        private const val MAX_CHARS = 4_000
        private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

        fun lines(notices: List<MuseNotice>) =
            notices.withIndex().joinToString("\n") { (i, notice) -> "${i + 1}. (${TIME.format(notice.time)}) ${notice.text}" }
    }
}
