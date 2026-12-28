package jp.nuits.echomuse.service

import org.json.JSONObject

/**
 * Where a picture stands in the chat: by message, and in a message first the pictures in its text, then its cards.
 * A card often arrives before the text above it is finished, so the order of arrival is a different one.
 */
internal data class PicturePlace(val message: Int, val card: Boolean, val index: Int) : Comparable<PicturePlace> {
    override fun compareTo(other: PicturePlace) =
        compareValuesBy(this, other, PicturePlace::message, PicturePlace::card, PicturePlace::index)

    companion object {
        val FIRST = PicturePlace(-1, card = false, index = 0)
    }
}

/** Follows the messages of a chat to tell the places of their pictures. */
internal class PictureOrder {
    private val messages = mutableMapOf<String, Int>()
    /** Texts that Muse has started and not finished yet. */
    private val writing = linkedSetOf<String>()
    private var count = 0
    private var cards = 0

    /** Call for each event before asking for the places of its pictures. */
    fun feed(event: JSONObject) {
        val payload = event.optJSONObject("payload") ?: return
        val id = messageId(event, payload) ?: return
        when (event.opt("event")) {
            "delta.message_start", "delta.text_append" -> {
                number(id)
                writing.add(id)
            }
            "delta.message_done", "message.assistant" -> writing.remove(id)
        }
    }

    fun ofText(messageId: String, index: Int) = PicturePlace(number(bare(messageId)), card = false, index)

    /** A card can have an ID of its own. It then belongs to the text that Muse is writing. */
    fun ofCard(event: JSONObject): PicturePlace {
        val id = event.optJSONObject("payload")?.let { messageId(event, it) }
        val message = if (id != null && id in messages) id else writing.lastOrNull() ?: id
        return PicturePlace(message?.let(::number) ?: count++, card = true, cards++)
    }

    /** After everything so far. */
    fun next() = PicturePlace(count++, card = true, cards++)

    /** Whether pictures can still come in before [place], because the text above it is not finished. */
    fun isOpen(place: PicturePlace) = place.card && writing.any { messages[it] == place.message }

    private fun number(id: String) = messages.getOrPut(id) { count++ }

    private fun messageId(event: JSONObject, payload: JSONObject) =
        listOf(payload.opt("host_message_id"), payload.opt("message_id"), event.opt("message_id"), payload.opt("id"))
            .firstNotNullOfOrNull { (it as? String)?.takeIf(String::isNotEmpty) }?.let(::bare)

    private fun bare(id: String) = id.removePrefix("assistant-msg-")
}
