package jp.nuits.echomuse.service

/** How a call ended, as far as the note and the card on the standby screen are concerned. */
internal enum class CallEnd {
    /** The user ended it with a button, so Muse could not finish the note. */
    BUTTON,
    /** The user or Muse ended it by talking. */
    TALK,
    /** It ended by itself, after silence or at the limit for the length of a call. */
    TIMEOUT,
    /** It failed. That says nothing about whether there was something to note. */
    BROKEN;

    /** Whether a card that is open in the call stays on the standby screen. Whoever ends the call by talking has the bubbles on the screen by then. */
    val keepsCard get() = this == BUTTON || this == TIMEOUT

    companion object {
        fun of(hangupReason: String) = when (hangupReason) {
            "user_hangup", "back_button" -> BUTTON
            "farewell", "muse_end" -> TALK
            // These two are from the library.
            "idle_timeout", "overall_timeout" -> TIMEOUT
            else -> BROKEN
        }

        /** For the [reason] of a call that came to its end without a failure. */
        fun ofFinished(reason: String) = of(reason).takeIf { it == TIMEOUT } ?: TALK
    }
}

/** The note after a call. It tells about the last conversation, so an older one goes unless Muse wrote it again. */
internal fun EchoMuseUiState.noteAfterCall(end: CallEnd): String {
    val clear = when (end) {
        // Before the user could talk, there was no conversation.
        CallEnd.BUTTON -> callTalkSince != null
        // A call that starts by itself can remain without an answer.
        CallEnd.TALK, CallEnd.TIMEOUT -> transcriptUserParts.isNotEmpty() && !noteWrittenInCall
        CallEnd.BROKEN -> false
    }
    return if (clear) "" else pinnedNotice
}
