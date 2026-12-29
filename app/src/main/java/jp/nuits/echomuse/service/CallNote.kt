package jp.nuits.echomuse.service

/** How a call ended, as far as the note on the standby screen is concerned. */
internal enum class CallEnd {
    /** The user ended it with a button, so Muse could not finish the note. */
    BUTTON,
    /** The user or Muse ended it by talking, or it ended after silence. */
    TALK,
    /** It failed. That says nothing about whether there was something to note. */
    BROKEN;

    companion object {
        fun of(hangupReason: String) = when (hangupReason) {
            "user_hangup", "back_button" -> BUTTON
            "farewell" -> TALK
            else -> BROKEN
        }
    }
}

/** The note after a call. It tells about the last conversation, so an older one goes unless Muse wrote it again. */
internal fun EchoMuseUiState.noteAfterCall(end: CallEnd): String {
    val clear = when (end) {
        // Before the user could talk, there was no conversation.
        CallEnd.BUTTON -> callTalkSince != null
        // A call that starts by itself can remain without an answer.
        CallEnd.TALK -> transcriptUserParts.isNotEmpty() && !noteWrittenInCall
        CallEnd.BROKEN -> false
    }
    return if (clear) "" else pinnedNotice
}
