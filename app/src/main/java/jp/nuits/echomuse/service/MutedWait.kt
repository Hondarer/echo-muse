package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CallSilenceTimer

/**
 * Keeps a call open for up to [TOTAL_MS] while the user has turned off the microphone with the button on top of the device,
 * which is meant to be for a moment. The time runs only while Muse waits for the user, and starts again after each reply.
 */
internal class MutedWait(private val timer: CallSilenceTimer) {
    private var since: Long? = null

    /** Call several times a second. */
    fun tick(state: EchoMuseUiState, nowMs: Long) {
        val start = since
        if (!state.listensMuted) {
            since = null
            // The user gets the usual time to go on.
            if (start != null) timer.speech()
            return
        }
        if (start == null) since = nowMs
        if (nowMs - (start ?: nowMs) < TOTAL_MS - SILENCE_MS) timer.speech()
    }

    companion object {
        const val TOTAL_MS = 120_000L
        /** How long the timer runs after the last [CallSilenceTimer.speech]. */
        private const val SILENCE_MS = 15_000L
    }
}
