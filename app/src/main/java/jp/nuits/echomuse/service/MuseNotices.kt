package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.LiveReplies
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** Something Muse said of its own accord, such as a reminder. Shown until the user closes it. */
data class MuseNotice(val id: String, val text: String, val time: LocalDateTime)

/**
 * Finds the messages that Muse starts itself among those of the chats.
 * The server does not mark them. Replies carry the ID of the device that asked in `chat_context.device_id`,
 * and a reminder has a `chat_context` without it.
 */
internal class MuseNotices(private val clock: () -> LocalDateTime = LocalDateTime::now) {
    private val known = linkedSetOf<String>()

    /** The same message can arrive through several subscriptions, and again after a reconnection. */
    @Synchronized
    private fun isNew(id: String): Boolean {
        if (!known.add(id)) return false
        if (known.size > 256) known.remove(known.first())
        return true
    }

    /** One subscription to a chat. Null is the main chat. */
    inner class Subscription(private val threadId: String?) {
        private val replies = LiveReplies(threadId)
        private val users = linkedSetOf<String>()
        private val unasked = linkedMapOf<String, Boolean>()
        private var unnamedUser: LocalDateTime? = null

        fun feed(event: JSONObject): MuseNotice? {
            val payload = event.optJSONObject("payload") ?: return null
            if (threadId == null && payload.opt("is_thread") == true) return null
            val id = payload.text("message_id") ?: event.text("message_id") ?: payload.text("id")
            val context = payload.optJSONObject("chat_context")
            val device = context?.text("device_id")
            if (event.opt("event") == "message.user") {
                users.addAll(listOfNotNull(id, payload.text("reply_to_message_id")))
                while (users.size > 256) users.remove(users.first())
                // Replies to such a message cannot be told from a reminder.
                unnamedUser = if (device == null) clock() else null
                return null
            }
            val reply = replies.feed(event)
            if (id != null && context != null && id !in unasked) {
                val parent = payload.text("reply_to_message_id") ?: payload.text("parent_message_id")
                unasked[id] = device == null && parent !in users && !unnamedUserWaits()
                if (unasked.size > 64) unasked.remove(unasked.keys.first())
            }
            if (reply == null || !reply.done || id == null || unasked[id] != true) return null
            val text = plain(reply.text)
            if (text.isEmpty() || !isNew(reply.messageId)) return null
            return MuseNotice(id, text, clock())
        }

        private fun unnamedUserWaits() =
            unnamedUser?.let { ChronoUnit.SECONDS.between(it, clock()) < ANSWER_SECONDS } == true
    }

    companion object {
        const val MAX_KEPT = 20
        private const val ANSWER_SECONDS = 600L
        private const val MAX_CHARS = 2_000
        private val link = Regex("""\[([^\]]+)]\([^)]*\)""")
        private val heading = Regex("""(?m)^#{1,6}\s+""")

        /** The text without pictures, widgets and Markdown signs. */
        internal fun plain(text: String) = heading.replace(link.replace(ChatReplyLines.spoken(text), "$1"), "")
            .replace("**", "").replace("`", "").let(::sanitizeDisplayText).trim().take(MAX_CHARS)
    }
}

private fun JSONObject.text(key: String) = (opt(key) as? String)?.takeIf { it.isNotEmpty() }
