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
import java.util.concurrent.atomic.AtomicInteger

/**
 * Plays a chime for each notice. Silent in night mode, and waits for the end of a call.
 * Muse does not provide the sound of these messages, so it reads them in the next call. See [NoticeOffer].
 * In a quiet room, the device starts that call itself. The standby screen then does not show the notice before.
 */
internal class NoticeAnnouncer(
    private val context: () -> Context?,
    private val state: StateFlow<EchoMuseUiState>,
    private val inCall: () -> Boolean,
    private val wakeScreen: () -> Unit,
    /** Whether it has been quiet around the device. */
    private val roomQuiet: () -> Boolean,
    /** Starts a call in which Muse reads the notices. Returns false if that is not possible. */
    private val call: () -> Boolean,
    /** Shows held notices on the standby screen, all of them for null. */
    private val show: (Set<String>?) -> Unit,
    /** Records why a notice did or did not start a call, never what it says. */
    private val note: (String) -> Unit = {},
    private val chime: suspend (Context) -> Unit = {
        EarconPlayer.playNoticeChime()
        delay(CHIME_MS)
    },
) {
    /** How many chimes and sounds of reports play now. */
    private val sounding = AtomicInteger()
    private val waiting = Channel<MuseNotice>(MuseNotices.MAX_KEPT)

    /** Whether a notice that arrives now is likely to start a call, or to be told in one that is about to start. */
    fun leadsToCall(): Boolean {
        val st = state.value
        return idle() && (st.notices.any { it.id in st.heldNotices } || st.mayCallForNotice() && roomQuiet())
    }

    fun announce(notice: MuseNotice) {
        if (!waiting.trySend(notice).isSuccess) show(setOf(notice.id))
    }

    /** Runs until cancelled. */
    suspend fun run() = try {
        announceAll()
    } finally {
        // Nothing may stay hidden without anyone to tell it.
        show(null)
    }

    private suspend fun announceAll() {
        // What waited when the device started a call. After that call, these need no chime of their own.
        var offered = emptySet<String>()
        for (notice in waiting) {
            waitForIdle()
            val st = state.value
            if (st.notices.none { it.id == notice.id } || notice.id in offered) {
                note(if (notice.id in offered) "no already_offered_in_last_call" else "no closed_or_read")
                show(setOf(notice.id))
                continue
            }
            if (st.nightDimEnabled) {
                CallDiagnostics.record(OPERATION, "silent")
                note("no night_mode")
                show(setOf(notice.id))
                continue
            }
            // Before the chime, which the microphone hears, too.
            val quiet = roomQuiet()
            val calls = st.mayCallForNotice() && quiet
            note(if (calls) "yes" else "no " + AutoCalls.noticeBlocks(st, quiet).joinToString(",").ifEmpty { "other" })
            if (!calls) show(setOf(notice.id))
            wakeScreen()
            try {
                stopWhen({ it.notices.none { left -> left.id == notice.id } || !it.noCall }) { play(chime) }
                // The user may have closed it or started a call, or a report on a disaster may have arrived.
                if (!calls || !idle() || !state.value.mayCallForNotice() || state.value.notices.none { it.id == notice.id }) {
                    if (calls) note("no changed_during_chime")
                    continue
                }
                val waiting = state.value.notices.mapTo(mutableSetOf()) { it.id }
                if (call()) {
                    offered = waiting
                    // What is still unread then appears together with the standby screen.
                    state.first { it.callPhase == CallPhase.IDLE }
                    show(null)
                } else {
                    CallDiagnostics.record(OPERATION, "unavailable")
                    note("no call_not_started")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                CallDiagnostics.record(OPERATION, "failed")
            } finally {
                show(setOf(notice.id))
            }
        }
    }

    private suspend fun waitForIdle() {
        while (!idle()) {
            state.first { it.noCall }
            // Leaves room for the chime that ends the call.
            delay(AFTER_CALL_MS)
        }
    }

    private fun idle() = !inCall() && state.value.noCall

    private suspend fun stopWhen(ended: (EchoMuseUiState) -> Boolean, action: suspend () -> Unit) = coroutineScope {
        val work = launch { action() }
        val guard = launch {
            state.first(ended)
            work.cancel()
        }
        work.join()
        guard.cancel()
    }

    /** Only the sound, for something that the user has asked for. Nothing sounds at night or while something else has the attention. */
    suspend fun chime() {
        if (!idle() || state.value.let { it.nightDimEnabled || it.alertPanel != null || it.earlyWarning != null }) return
        wakeScreen()
        stopWhen({ !it.noCall }) { play(chime) }
    }

    /** Announces a report on a disaster. */
    suspend fun chime(sound: DisasterSound) {
        // Not into a call of the iPhone that has just begun to ring.
        stopWhen({ it.phone != null }) { play { DisasterSoundPlayer.play(it, sound).await() } }
    }

    private suspend fun play(sound: suspend (Context) -> Unit) {
        val ctx = context() ?: return
        sounding.incrementAndGet()
        try {
            // The music becomes quieter, as in a call.
            CallVolume.begin(ctx)
            sound(ctx)
        } finally {
            // A call or another sound that has begun keeps the music low.
            if (sounding.decrementAndGet() == 0 && !inCall()) CallVolume.end(ctx)
        }
    }

    /** Plays a sound that gives way to all others. It has to end once its argument returns false. Returns false if it could not begin. */
    suspend fun yielding(sound: suspend (wanted: () -> Boolean) -> Unit): Boolean {
        if (sounding.get() > 0 || !idle()) return false
        play { sound { sounding.get() == 1 && idle() } }
        return true
    }

    /** The soft sound for a notification of the iPhone that has just appeared on the standby screen. Returns false if nothing sounded. */
    suspend fun iphone(sound: suspend (wanted: () -> Boolean) -> Unit): Boolean {
        val st = state.value
        if (!st.standbyInFront || st.nightDimEnabled || st.wakeTuning || st.alertPanel != null || st.earlyWarning != null || st.callCamera != null) return false
        return yielding(sound)
    }

    companion object {
        const val OPERATION = "chat.notice"
        private const val AFTER_CALL_MS = 1_500L
        private const val CHIME_MS = 1_000L
    }
}

/** Night mode, music and a warning on the screen come first. The notice then only has its chime, if any. */
internal fun EchoMuseUiState.mayCallForNotice(atNight: Boolean = false) = autoCalls && isPaired && (atNight || !nightDimEnabled) && !wakeTuning &&
    music?.playing != true && alertPanel == null && earlyWarning == null && callCamera == null && phone == null
