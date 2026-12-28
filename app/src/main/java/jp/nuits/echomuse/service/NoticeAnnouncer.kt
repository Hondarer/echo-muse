package jp.nuits.echomuse.service

import android.content.Context
import jp.nuits.echomuse.audio.DisasterSound
import jp.nuits.echomuse.audio.DisasterSoundPlayer
import jp.nuits.echomuse.audio.EarconPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Plays a chime for each notice. Silent in night mode, and waits for the end of a call.
 * Muse does not provide the sound of these messages, so it reads them in the next call. See [NoticeOffer].
 * In a quiet room, the device starts that call itself.
 */
internal class NoticeAnnouncer(
    private val context: () -> Context?,
    private val state: StateFlow<EchoMuseUiState>,
    private val inCall: () -> Boolean,
    private val wakeScreen: () -> Unit,
    /** Whether it has been quiet around the device. */
    private val roomQuiet: () -> Boolean,
    /** Starts a call in which Muse asks about the notices. Returns false if that is not possible. */
    private val call: () -> Boolean,
    /** The IDs of the notices that Muse was told of in the last call. */
    private val told: () -> Set<String>,
    private val chime: suspend (Context) -> Unit = {
        EarconPlayer.playNoticeChime()
        delay(CHIME_MS)
    },
) {
    private val waiting = Channel<MuseNotice>(MuseNotices.MAX_KEPT)

    fun announce(notice: MuseNotice) {
        waiting.trySend(notice)
    }

    /** Runs until cancelled. */
    suspend fun run() {
        // What Muse asked about in a call that the device started. These need no further chime.
        var asked = emptySet<String>()
        for (notice in waiting) {
            waitForIdle()
            val st = state.value
            if (st.notices.none { it.id == notice.id } || notice.id in asked) continue
            if (st.nightDimEnabled) {
                CallDiagnostics.record(OPERATION, "silent")
                continue
            }
            // Before the chime, which the microphone hears, too.
            val calls = st.mayCallForNotice() && roomQuiet()
            wakeScreen()
            try {
                stopWhen({ it.notices.none { left -> left.id == notice.id } || it.callPhase != CallPhase.IDLE }) { play(chime) }
                // The user may have closed it or started a call, or a report on a disaster may have arrived.
                if (!calls || !idle() || !state.value.mayCallForNotice() || state.value.notices.none { it.id == notice.id }) continue
                if (call()) {
                    waitForIdle()
                    asked = told()
                } else CallDiagnostics.record(OPERATION, "unavailable")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                CallDiagnostics.record(OPERATION, "failed")
            }
        }
    }

    private suspend fun waitForIdle() {
        while (!idle()) {
            state.first { it.callPhase == CallPhase.IDLE }
            // Leaves room for the chime that ends the call.
            delay(AFTER_CALL_MS)
        }
    }

    private fun idle() = !inCall() && state.value.callPhase == CallPhase.IDLE

    private suspend fun stopWhen(ended: (EchoMuseUiState) -> Boolean, action: suspend () -> Unit) = coroutineScope {
        val work = launch { action() }
        val guard = launch {
            state.first(ended)
            work.cancel()
        }
        work.join()
        guard.cancel()
    }

    /** Announces a report on a disaster. */
    suspend fun chime(sound: DisasterSound) = play { DisasterSoundPlayer.play(it, sound).await() }

    private suspend fun play(sound: suspend (Context) -> Unit) {
        val ctx = context() ?: return
        // The music becomes quieter, as in a call.
        CallVolume.begin(ctx)
        try {
            sound(ctx)
        } finally {
            // A call that has begun keeps the music low.
            if (!inCall()) CallVolume.end(ctx)
        }
    }

    companion object {
        const val OPERATION = "chat.notice"
        private const val AFTER_CALL_MS = 1_500L
        private const val CHIME_MS = 1_000L
    }
}

/** Night mode, music and a warning on the screen come first. The notice then only has its chime, if any. */
internal fun EchoMuseUiState.mayCallForNotice() = noticeCalls && isPaired && !nightDimEnabled && !wakeTuning &&
    music?.playing != true && alertPanel == null && earlyWarning == null
