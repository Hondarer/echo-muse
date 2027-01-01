package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.UserSpeechListener

/** What a voice call hears of the user. The [item] is the same for everything about one utterance. */
internal sealed interface UserSpeech {
    val item: String

    data class Started(override val item: String) : UserSpeech
    /** The next piece of the text. */
    data class Words(override val item: String, val text: String) : UserSpeech
    data class Stopped(override val item: String) : UserSpeech
    /** All of the text, or an empty one if nothing was understood. */
    data class Text(override val item: String, val text: String) : UserSpeech
}

/**
 * Passes on what the user says in a voice call, while the user is still talking.
 * Records when that happens and how long the text is, but never the text.
 */
internal class UserSpeechEvents(
    private val record: (String) -> Unit, private val heard: (UserSpeech) -> Unit,
) : UserSpeechListener {
    /** The utterance that already has some text. */
    private var wordsOf: String? = null

    override fun onSpeechStarted(itemId: String) {
        record("user starts")
        heard(UserSpeech.Started(itemId))
    }

    override fun onTranscriptDelta(itemId: String, text: String) {
        if (wordsOf != itemId) record("user words")
        wordsOf = itemId
        heard(UserSpeech.Words(itemId, text))
    }

    override fun onSpeechStopped(itemId: String) {
        record("user stops")
        heard(UserSpeech.Stopped(itemId))
    }

    override fun onTranscriptDone(itemId: String, text: String) {
        record("user text length=${text.length}")
        heard(UserSpeech.Text(itemId, text))
    }
}
