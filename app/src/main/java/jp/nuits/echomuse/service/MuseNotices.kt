package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
import jp.nuits.muse.protocol.LiveReplies
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** Something Muse said of its own accord, such as a reminder. Shown until the user closes it. */
@ConsistentCopyVisibility
data class MuseNotice internal constructor(
    val id: String,
    /** Empty if Muse only sent pictures. */
    val text: String,
    val time: LocalDateTime,
    internal val pictures: List<ChatPicture> = emptyList(),
    /** Those of [pictures] that have been loaded. */
    val images: List<Drawable> = emptyList(),
)

/**
 * Finds the messages that Muse starts itself among those of the chats.
 * The server does not mark them. Replies carry the ID of the device that asked in `chat_context.device_id`,
 * and a reminder has a `chat_context` without it.
 */
internal class MuseNotices(private val clock: () -> LocalDateTime = LocalDateTime::now) {
    /** Which subscription reports a message. */
    private val reporters = linkedMapOf<String, Subscription>()

    /** The same message can arrive through several subscriptions, and again after a reconnection. */
    @Synchronized
    private fun reports(subscription: Subscription, key: String): Boolean {
        val reporter = reporters.getOrPut(key) { subscription }
        if (reporters.size > 256) reporters.remove(reporters.keys.first())
        return reporter === subscription
    }

    private inner class Draft {
        var id: String? = null
        val since = clock()
        var text = ""
        var done = false
        val pictures = linkedMapOf<String, ChatPicture>()
        var reported: MuseNotice? = null
    }

    /** One subscription to a chat. Null is the main chat. */
    inner class Subscription(private val threadId: String?) {
        private val replies = LiveReplies(threadId)
        private val users = linkedSetOf<String>()
        private val unasked = linkedMapOf<String, Boolean>()
        private val drafts = linkedMapOf<String, Draft>()
        private var unnamedUser: LocalDateTime? = null
        /** A message that Muse has started and not finished yet. */
        private var writingSince: LocalDateTime? = null
        /** The latest notice, until the user says something. Pictures can follow the text in a message of their own. */
        private var latest: Draft? = null

        /** Returns a new notice, or one with the same ID again when pictures have been added. */
        fun feed(event: JSONObject): MuseNotice? {
            val payload = event.optJSONObject("payload") ?: return null
            if (threadId == null && payload.opt("is_thread") == true) return null
            // A card has an ID of its own, and may name the message that it belongs to.
            val id = payload.text("host_message_id") ?: payload.text("message_id") ?: event.text("message_id") ?: payload.text("id")
            val context = payload.optJSONObject("chat_context")
            val device = context?.text("device_id")
            if (event.opt("event") == "message.user") {
                users.addAll(listOfNotNull(id, payload.text("reply_to_message_id")))
                while (users.size > 256) users.remove(users.first())
                // Replies to such a message cannot be told from a reminder.
                unnamedUser = if (device == null) clock() else null
                latest = null
                drafts.keys.removeAll { unasked[it] == null }
                return null
            }
            val reply = replies.feed(event)
            if (id == null) {
                val before = latest?.takeIf(::isRecent) ?: return null
                add(before, ChatPicture.inEvent(event))
                return report(before)
            }
            val key = id.removePrefix("assistant-msg-")
            if (context != null && key !in unasked) {
                val parent = payload.text("reply_to_message_id") ?: payload.text("parent_message_id")
                unasked[key] = device == null && parent !in users && !unnamedUserWaits()
                if (unasked.size > 64) unasked.remove(unasked.keys.first())
            }
            if (unasked[key] == false) return null
            val done = reply?.takeIf { it.done }
            val begins = reply != null || event.opt("event") == "delta.message_start"
            if (done != null) writingSince = null else if (begins && unasked[key] == true) writingSince = clock()
            val inText = done?.let { ChatPicture.inText(it.messageId, it.text) }.orEmpty()
            val pictures = ChatPicture.inEvent(event)
            if (done == null && pictures.isEmpty()) return null
            val draft = drafts.getOrPut(key) { Draft() }
            if (drafts.size > 32) drafts.remove(drafts.keys.first())
            draft.id = draft.id ?: id
            if (done != null) {
                draft.done = true
                draft.text = plain(done.text)
            }
            // The chat shows the cards of a message below its text, even if they arrive first.
            val cards = draft.pictures.values + pictures
            draft.pictures.clear()
            add(draft, inText + cards)
            // Muse sends some cards without telling whom they answer.
            val follows = unasked[key] == null || draft.text.isEmpty()
            val before = latest?.takeIf { follows && !isWriting() && it !== draft && draft.reported == null && isRecent(it) }
            if (before != null && draft.pictures.isNotEmpty()) {
                add(before, draft.pictures.values)
                return report(before)
            }
            if (!draft.done || unasked[key] != true || draft.text.isEmpty() && draft.pictures.isEmpty()) return null
            if (!reports(this, key)) return null
            // In the recorded order, the card arrives between the start and the end of the text.
            if (draft.reported == null && draft.text.isNotEmpty()) {
                val waiting = drafts.values.filter { it !== draft && !it.done && it.pictures.isNotEmpty() && isRecent(it.since) }
                for (other in waiting) add(draft, other.pictures.values)
                drafts.values.removeAll(waiting.toSet())
            }
            latest = draft
            return report(draft)
        }

        private fun add(draft: Draft, pictures: Collection<ChatPicture>) {
            for (picture in pictures) draft.pictures.putIfAbsent(picture.address, picture)
            // A linked page is only of use without a picture.
            if (draft.pictures.values.any { !it.page }) draft.pictures.values.removeAll { it.page }
        }

        /** Returns null if nothing has changed. A text that arrives again does not count. */
        private fun report(draft: Draft): MuseNotice? {
            val old = draft.reported
            val pictures = draft.pictures.values.take(MAX_PICTURES)
            if (old != null && old.pictures == pictures) return null
            val notice = old?.copy(pictures = pictures) ?: MuseNotice(checkNotNull(draft.id), draft.text, clock(), pictures)
            draft.reported = notice
            return notice
        }

        private fun isRecent(draft: Draft) = draft.reported?.let { isRecent(it.time) } == true

        private fun isWriting() = writingSince?.let(::isRecent) == true

        private fun isRecent(time: LocalDateTime) = ChronoUnit.SECONDS.between(time, clock()) < FOLLOW_SECONDS

        private fun unnamedUserWaits() =
            unnamedUser?.let { ChronoUnit.SECONDS.between(it, clock()) < ANSWER_SECONDS } == true
    }

    companion object {
        const val MAX_KEPT = 20
        const val MAX_PICTURES = 4
        private const val FOLLOW_SECONDS = 120L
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
