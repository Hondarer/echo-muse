package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CallSilenceTimer
import org.junit.Assert.assertEquals
import org.junit.Test

class MutedWaitTest {
    private val listening = EchoMuseUiState(callPhase = CallPhase.LISTENING)
    private val muted = listening.copy(hardwareMicMuted = true)

    /** The second in which the call ends if [state] tells what goes on in each. */
    private fun end(state: (Int) -> EchoMuseUiState): Int {
        val timer = CallSilenceTimer {}
        val wait = MutedWait(CallSilence(timer))
        timer.speech()
        return (0..1_000).first { second ->
            wait.tick(state(second), second * 1_000L)
            timer.expired(busy = state(second).callPhase != CallPhase.LISTENING, nowMs = second * 1_000L)
        }
    }

    @Test fun silenceEndsACallAsBefore() = assertEquals(15, end { listening })

    @Test fun aMutedCallWaitsForTwoMinutes() = assertEquals(120, end { muted }, 1)

    @Test fun theUserCanGoOnAfterwards() = assertEquals(75, end { if (it < 60) muted else listening }, 1)

    @Test fun theTimeStartsAgainAfterAReply() =
        assertEquals(230, end { if (it in 100..109) muted.copy(callPhase = CallPhase.SPEAKING) else muted }, 1)

    private fun assertEquals(expected: Int, actual: Int, off: Int) = assertEquals(expected.toDouble(), actual.toDouble(), off.toDouble())
}
