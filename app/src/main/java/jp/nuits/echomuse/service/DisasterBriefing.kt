package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
import jp.nuits.muse.protocol.CallSilenceTimer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

/** A call that the device starts by itself, so that Muse explains a report. */
internal class DisasterBriefing(
    /** Takes the place of the captions from the start of the call. */
    val panel: Drawable,
    /** The message to Muse, without its usual start. */
    val text: String,
) {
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
) : CallOpening {
    private val spoken = SpokenReply(OPERATION, state, silenceTimer, load, play)

    override fun stop() = spoken.stop()

    /** Never fails, so that the user can still talk in the call. */
    override suspend fun run() {
        try {
            state.first { it.callPhase == CallPhase.LISTENING }
            // The call may have been connected a second time.
            if (briefing.heard) return
            CallDiagnostics.record(OPERATION, "requested")
            spoken.run(
                QuietMoment(),
                ask = { ask(briefing.text) },
                ready = { museSpoke -> true.also { if (museSpoke) began() } },
                begin = ::began,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CallDiagnostics.record(OPERATION, "failed")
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
