package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.LiveReplies
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/**
 * What arrived from the chats while nobody was calling, without any message text or IDs.
 * Kept in a file, so that a night's record survives a restart of the app.
 */
internal class ChatWatchLog(
    private val file: () -> File?,
    private val inCall: () -> Boolean = { false },
    private val clock: () -> LocalDateTime = LocalDateTime::now,
) {
    private val lines = ArrayDeque<String>()
    private val shapes = linkedSetOf<String>()
    private val chats = mutableListOf<String>()
    private var loaded = false

    @Synchronized
    fun add(text: String) {
        load()
        lines.addLast("${clock().truncatedTo(ChronoUnit.SECONDS)} $TAG ${text.filter { it in ' '..'~' }.take(MAX_LINE)}")
        while (lines.size > MAX_LINES) lines.removeFirst()
        try {
            file()?.writeText(lines.joinToString("\n", postfix = "\n"))
        } catch (_: IOException) {
            // The record in memory is still shown.
        }
    }

    @Synchronized
    fun snapshot(): List<String> {
        load()
        return lines.toList()
    }

    private fun load() {
        if (loaded) return
        val saved = file() ?: return
        loaded = true
        try {
            if (saved.isFile) saved.readLines().takeLast(MAX_LINES).asReversed().forEach(lines::addFirst)
        } catch (_: IOException) {
        }
    }

    @Synchronized
    private fun chatNumber(id: String): Int {
        if (id !in chats) chats.add(id)
        return chats.indexOf(id) + 1
    }

    @Synchronized
    private fun isNewShape(shape: String) = shapes.size < MAX_SHAPES && shapes.add(shape)

    /** One subscription to a chat. [name] is "main" or "selected". */
    inner class Subscription(private val name: String, threadId: String?) {
        private val replies = LiveReplies(threadId)
        private val users = linkedSetOf<String>()
        private val started = mutableSetOf<String>()
        private val finished = mutableSetOf<String>()
        private val opened = clock()
        private var lastUser: LocalDateTime? = null

        fun feed(event: JSONObject) {
            val payload = event.optJSONObject("payload") ?: JSONObject()
            val kind = event.text("event") ?: "unnamed"
            // Shows whether Muse marks messages of its own in some field.
            if (kind != "delta.text_append") {
                val shape = "$kind ${shape(payload, 0)}"
                if (isNewShape(shape)) add("shape $shape")
                ChatPicture.shapes(event).filter(::isNewShape).forEach { add("shape $it") }
            }
            val chat = (payload.text("session_id") ?: event.text("session_id"))?.let { "c${chatNumber(it)}" } ?: "none"
            val where = "$name chat=$chat call=${if (inCall()) "yes" else "no"} open=${since(opened)}"
            if (kind == "message.user") {
                val id = payload.text("message_id") ?: event.text("message_id") ?: payload.text("id") ?: return
                if (!users.add(id)) return
                lastUser = clock()
                add("user $where${marks(payload)}")
                return
            }
            val reply = replies.feed(event) ?: return
            val first = started.add(reply.messageId)
            if (first || reply.done && finished.add(reply.messageId)) {
                if (reply.done) {
                    finished.add(reply.messageId)
                    ChatPicture.textShape(reply.text)?.let { add("shape $it") }
                }
                val parent = payload.text("reply_to_message_id") ?: payload.text("parent_message_id")
                val answers = when (parent) {
                    null -> "none"
                    in users -> "user"
                    else -> "other"
                }
                add(
                    "reply ${if (reply.done) "done" else "start"} $where user=${lastUser?.let(::since) ?: "never"} " +
                        "parent=$answers text=${if (reply.text.isBlank()) "no" else "yes"}${marks(payload)}",
                )
            }
        }

        private fun since(time: LocalDateTime) = "${ChronoUnit.SECONDS.between(time, clock())}s"
    }

    companion object {
        const val TAG = "chat.watch"
        const val FILE = "chat-watch.log"
        const val MAX_LINES = 400
        private const val MAX_LINE = 1_200
        private const val MAX_SHAPES = 40
        /** Fields that may say who started a message. Only plain words of these are recorded. */
        private val nested = listOf("chat_context", "metadata")
        private val markers = listOf("source", "origin", "trigger", "kind", "type", "reason", "initiator", "category", "output_modality",
            "event_kind", "chat_kind", "originating_channel", "message_kind")
        private val word = Regex("[a-z][a-z0-9_.-]{0,31}")
        private val fieldName = Regex("[A-Za-z_][A-Za-z0-9_]{0,39}")

        private fun marks(payload: JSONObject): String {
            val context = payload.optJSONObject("chat_context")
            val device = if (context == null) "" else if (context.text("device_id") == null) " device=no" else " device=yes"
            return device + words(payload, "") + nested.joinToString("") { key ->
                payload.optJSONObject(key)?.let { words(it, "$key.") }.orEmpty()
            }
        }

        private fun words(fields: JSONObject, prefix: String) = markers.mapNotNull { key ->
            fields.text(key)?.takeIf(word::matches)?.let { " $prefix$key=$it" }
        }.joinToString("")

        /** Field names and value types only. */
        internal fun shape(value: Any?, depth: Int): String = when (value) {
            is JSONObject -> if (depth >= 3) "{}" else value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") {
                "${if (fieldName.matches(it)) it else "key"}:${shape(value.opt(it), depth + 1)}"
            }
            is JSONArray -> if (value.length() == 0) "[]" else "[${shape(value.opt(0), depth + 1)}]"
            is String -> "string"
            is Number -> "number"
            is Boolean -> "boolean"
            else -> "null"
        }
    }
}

private fun JSONObject.text(key: String) = (opt(key) as? String)?.takeIf { it.isNotEmpty() }
