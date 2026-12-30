package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
import jp.nuits.muse.protocol.CallSilenceTimer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

/** A call that the device starts by itself, so that Muse explains a report. */
internal class DisasterBriefing(
    /** Takes the place of the captions from the start of the call. */
    val panel: Drawable,
    /** The message to Muse, without its usual start. */
    val text: String,
    /** A sound tells the user after it that they can talk now. */
    val cue: Boolean = false,
) {
    class Voice(val reply: ReplyLine, val clip: MuseSpeech.Clip)

    /** The explanation, prepared while the chime plays and the call connects. Gives null if that is not possible. */
    var early: Deferred<Voice?>? = null
    /** Muse has been asked already, so asking again would repeat the message in the chat. */
    @Volatile var asked = false
    /** Muse has begun to explain the report. */
    @Volatile var heard = false
}

/** Takes the place of [NoticeOffer] in such a call. The user can ask about the report afterwards. */
internal class BriefingOpening(
    private val briefing: DisasterBriefing,
    private val state: StateFlow<EchoMuseUiState>,
    silenceTimer: CallSilenceTimer,
    private val ask: suspend (String) -> ReplyLine?,
    load: suspend (ReplyLine) -> MuseSpeech.Clip?,
    play: suspend (ReplyLine, MuseSpeech.Clip) -> Unit,
    private val heard: () -> Unit,
    /** Closes the microphone, and shows that Muse is at work, until the explanation begins. */
    private val preparing: (Boolean) -> Unit,
    /** The user can talk now, after the explanation or without one. */
    private val ready: () -> Unit,
) : CallOpening {
    private var clip: MuseSpeech.Clip? = null
    private val spoken = SpokenReply(OPERATION, state, silenceTimer, { clip ?: load(it) }, play)

    override fun stop() = spoken.stop()

    /** Never fails, so that the user can still talk in the call. */
    override suspend fun run() {
        try {
            state.first { it.callPhase == CallPhase.LISTENING || it.callPhase == CallPhase.THINKING }
            // The call may have been connected a second time.
            if (briefing.heard) return
            explain()
            if (!briefing.heard || briefing.cue) ready()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CallDiagnostics.record(OPERATION, "failed")
        }
    }

    /** Nobody has said anything yet, so the explanation needs no pause, and the screen must not ask the user to talk before it. */
    private suspend fun explain() {
        preparing(true)
        try {
            spoken.run(
                QuietMoment(),
                ask = {
                    val early = briefing.early?.await()
                    clip = early?.clip
                    early?.reply ?: if (briefing.asked) null else {
                        CallDiagnostics.record(OPERATION, "requested")
                        ask(briefing.text)
                    }
                },
                ready = { museSpoke -> true.also { if (museSpoke) began() } },
                begin = ::began,
                closed = true,
            )
        } finally {
            preparing(false)
        }
    }

    private fun began() {
        briefing.heard = true
        heard()
    }

    companion object {
        const val OPERATION = "disaster.briefing"
    }
}
