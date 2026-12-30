package jp.nuits.echomuse.service

import org.json.JSONObject

/** What a voice call hears of the user. The [item] is the same for everything about one utterance. */
internal sealed interface UserSpeech {
    val item: String

    /** With [opening], it began with the first sound of the call. */
    data class Started(override val item: String, val opening: Boolean) : UserSpeech
    /** The next piece of the text. */
    data class Words(override val item: String, val text: String) : UserSpeech
    data class Stopped(override val item: String) : UserSpeech
    /** All of the text, or an empty one if nothing was understood. */
    data class Text(override val item: String, val text: String) : UserSpeech
}

/**
 * Reads what the user says from the events of a voice call, while the user is still talking.
 * Records when that happens and how long the text is, but never the text.
 */
internal class UserSpeechEvents(private val record: (String) -> Unit, private val heard: (UserSpeech) -> Unit) {
    /** The utterance that already has some text. */
    private var wordsOf: String? = null

    fun feed(event: JSONObject) {
        val item = (event.opt("item_id") as? String)?.takeIf { it.length in 1..512 } ?: return
        when (event.opt("type")) {
            "input_audio_buffer.speech_started" -> {
                val opening = (event.opt("audio_start_ms") as? Number)?.let { it.toLong() < OPENING_MS } == true
                record("user starts${if (opening) " with the call" else ""}")
                heard(UserSpeech.Started(item, opening))
            }
            "$TEXT.delta" -> {
                val text = event.opt("delta") as? String
                if (text.isNullOrEmpty()) return
                if (wordsOf != item) record("user words")
                wordsOf = item
                heard(UserSpeech.Words(item, text))
            }
            "input_audio_buffer.speech_stopped" -> {
                record("user stops")
                heard(UserSpeech.Stopped(item))
            }
            "$TEXT.completed" -> {
                val text = (event.opt("transcript") as? String).orEmpty()
                record("user text length=${text.length}")
                heard(UserSpeech.Text(item, text))
            }
            "$TEXT.failed" -> {
                record("user text failed")
                heard(UserSpeech.Text(item, ""))
            }
        }
    }

    private companion object {
        const val TEXT = "conversation.item.input_audio_transcription"
        /** The end of a wake word is in the first second of the sound. */
        const val OPENING_MS = 1_000L
    }
}
