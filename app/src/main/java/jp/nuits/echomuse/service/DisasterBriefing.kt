package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
import jp.nuits.muse.protocol.CallSilenceTimer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

/** A call in which Muse speaks first. */
internal open class CallBriefing(
    /** The message to Muse, without its usual start. */
    val text: String,
    /** Its name in the records. */
    val operation: String,
    /** Takes the place of the captions from the start of the call. */
    val panel: Drawable? = null,
) {
    class Voice(val reply: ReplyLine, val clip: MuseSpeech.Clip)

    /** The explanation, prepared while the chime plays and the call connects. Gives null if that is not possible. */
    var early: Deferred<Voice?>? = null
    /** Muse has been asked already, so asking again would repeat the message in the chat. */
    @Volatile var asked = false
    /** Muse has begun to speak about it. */
    @Volatile var heard = false
}

/** A call that the device starts by itself, so that Muse explains a report. */
internal class DisasterBriefing(panel: Drawable, text: String) : CallBriefing(text, BriefingOpening.OPERATION, panel)

/** Takes the place of [NoticeOffer] in such a call. The user can ask about the report afterwards. */
internal class BriefingOpening(
    private val briefing: CallBriefing,
    private val state: StateFlow<EchoMuseUiState>,
    silenceTimer: CallSilenceTimer,
    private val ask: suspend (String) -> ReplyLine?,
    load: suspend (ReplyLine) -> MuseSpeech.Clip?,
    play: suspend (ReplyLine, MuseSpeech.Clip) -> Unit,
    private val heard: () -> Unit,
    /** Closes the microphone, and shows that Muse is at work, until the explanation begins. */
    private val preparing: (Boolean) -> Unit,
    /** The user can talk now, although there was no explanation. */
    private val ready: () -> Unit,
) : CallOpening {
    private var clip: MuseSpeech.Clip? = null
    private val spoken = SpokenReply(briefing.operation, state, silenceTimer, { clip ?: load(it) }, play)

    override fun stop() = spoken.stop()

    /** Never fails, so that the user can still talk in the call. */
    override suspend fun run() {
        try {
            state.first { it.callPhase == CallPhase.LISTENING || it.callPhase == CallPhase.THINKING }
            // The call may have been connected a second time.
            if (briefing.heard) return
            explain()
            if (!briefing.heard) ready()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CallDiagnostics.record(briefing.operation, "failed")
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
                        CallDiagnostics.record(briefing.operation, "requested")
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
