package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CallSilenceConfig
import jp.nuits.muse.protocol.CallSilenceTimer

/**
 * Ends a call in which nobody talks. [timer] belongs to the library, which starts it when the call connects.
 * The first wait counts from the ready sound instead, see [FirstWait], because that comes 1 to 3 seconds later.
 */
internal class CallSilence(val timer: CallSilenceTimer, private val first: FirstWait = FirstWait {}) {
    /** The user can talk from now on. The ready sound ends in [soundMs]. */
    fun asked(soundMs: Long, nowMs: Long) = first.begin(soundMs, nowMs)

    /** Something happens, so that the usual time starts again. */
    fun speech() {
        first.over()
        timer.speech()
    }

    fun reply(text: String) {
        first.over()
        timer.reply(text)
    }

    /** Call for each level of the microphone. */
    fun hear(rms: Int, nowMs: Long) {
        if (first.hear(rms, nowMs)) speech()
    }

    /** Call several times a second. Returns whether the call should end now. */
    fun tick(state: EchoMuseUiState, nowMs: Long): Boolean {
        if (!first.waits) return false
        when {
            // [MutedWait] and the camera give the user more time.
            state.hardwareMicMuted || state.callCamera != null -> speech()
            // Muse works or speaks. The library notices that itself, and may know already whether Muse asks something.
            state.callPhase != CallPhase.LISTENING -> first.over()
        }
        return first.expired(nowMs)
    }

    companion object {
        /**
         * The library must not end the first wait. It ends at the latest [ReadyCue.MAX_MS] and [FirstWait.TOTAL_MS] after the connection.
         * If there is no first wait, the usual time applies.
         */
        val CONFIG = CallSilenceConfig().let { it.copy(initialTimeoutMs = it.normalTimeoutMs) }
    }
}

/** How long a call waits for the first words after the ready sound. */
internal class FirstWait(private val onCountdown: (Int) -> Unit) {
    private var endsAt: Long? = null
    private var hearsFrom = 0L
    private var loudFrames = 0
    private var shown = 0

    val waits @Synchronized get() = endsAt != null

    @Synchronized
    fun begin(soundMs: Long, nowMs: Long) {
        endsAt = nowMs + soundMs + TOTAL_MS
        // The microphone hears the ready sound, too.
        hearsFrom = nowMs + soundMs + ECHO_MS
        loudFrames = 0
    }

    @Synchronized
    fun over() {
        endsAt = null
        show(0)
    }

    /** Returns whether the user talks, by the same measure as in the library. */
    @Synchronized
    fun hear(rms: Int, nowMs: Long): Boolean {
        if (endsAt == null || nowMs < hearsFrom) return false
        loudFrames = if (rms >= SPEECH_RMS) loudFrames + 1 else 0
        return loudFrames >= SPEECH_FRAMES
    }

    @Synchronized
    fun expired(nowMs: Long): Boolean {
        val left = (endsAt ?: return false) - nowMs
        if (left <= 0) {
            endsAt = null
            return true
        }
        show(if (left <= COUNTDOWN_MS) ((left + 999) / 1000).toInt() else 0)
        return false
    }

    private fun show(seconds: Int) {
        if (seconds == shown) return
        shown = seconds
        onCountdown(seconds)
    }

    companion object {
        const val TOTAL_MS = 5_000L
        /** Shorter than the 5 seconds of the library, so that the numbers do not appear together with the ready sound. */
        const val COUNTDOWN_MS = 3_000L
        private const val ECHO_MS = 120L
        private const val SPEECH_RMS = 120
        /** 80 ms */
        private const val SPEECH_FRAMES = 2
    }
}
