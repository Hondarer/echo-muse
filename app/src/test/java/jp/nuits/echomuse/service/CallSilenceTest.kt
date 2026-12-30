package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CallSilenceTimer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CallSilenceTest {
    private val listening = EchoMuseUiState(callPhase = CallPhase.LISTENING)
    private val shown = mutableListOf<Pair<Long, Int>>()
    private var now = 0L

    /**
     * When a call ends that connected at 0 and asked the user to talk at [cueMs]. [happens] runs every 40 ms after that,
     * like the levels of the microphone.
     */
    private fun end(cueMs: Long, wakeWordMs: Long? = null, happens: (CallSilence, Long) -> EchoMuseUiState = { _, _ -> listening }): Long {
        val countdown = { seconds: Int -> shown += now to seconds; Unit }
        val timer = CallSilenceTimer(CallSilence.CONFIG, countdown)
        val silence = CallSilence(timer, FirstWait(countdown))
        now = 0
        while (now < 300_000) {
            var state = listening.copy(callPhase = CallPhase.CONNECTING)
            if (now == wakeWordMs) timer.speech()
            if (now == cueMs) silence.asked(CHIME_MS, now)
            if (now >= cueMs) state = happens(silence, now - cueMs)
            if (silence.tick(state, now) || timer.expired(state.callPhase == CallPhase.SPEAKING, now)) return now
            now += 40
        }
        return now
    }

    @Test fun theFirstWaitCountsFromTheEndOfTheReadySound() {
        for (cue in listOf(1_000L, 2_000L, 3_000L)) {
            shown.clear()
            assertEquals((cue + CHIME_MS + 5_000).toDouble(), end(cue).toDouble(), 40.0)
            assertEquals(listOf(3, 2, 1), shown.map { it.second })
            assertEquals((cue + CHIME_MS + 2_000).toDouble(), shown.first().first.toDouble(), 40.0)
        }
    }

    @Test fun theWakeWordInTheFirstSoundDoesNotMakeItLonger() =
        assertEquals((2_000 + CHIME_MS + 5_000).toDouble(), end(2_000, wakeWordMs = 200).toDouble(), 40.0)

    @Test fun theReadySoundItselfIsNotSpeech() = assertEquals(
        (1_000 + CHIME_MS + 5_000).toDouble(),
        end(1_000) { silence, ms -> listening.also { if (ms <= CHIME_MS + 80) silence.hear(900, now) } }.toDouble(), 40.0,
    )

    @Test fun afterWordsTheUsualTimeApplies() {
        val end = end(1_000) { silence, ms -> listening.also { silence.hear(if (ms in 4_000..4_500) 200 else 40, now) } }
        // In a call, the library itself also notices the later words.
        assertEquals(1_000 + 4_000 + 15_000.0, end.toDouble(), 80.0)
        // The numbers of the first wait leave the screen.
        assertTrue(shown.any { it.first in 5_000..5_200 && it.second == 0 })
    }

    @Test fun aQuestionOfMuseStillGetsThirtySeconds() {
        val end = end(1_000) { silence, ms ->
            if (ms == 2_000L) silence.reply("何をしますか?")
            if (ms in 2_000..4_000) listening.copy(callPhase = CallPhase.SPEAKING) else listening
        }
        assertEquals(5_000 + 30_000.0, end.toDouble(), 80.0)
    }

    @Test fun aClosedMicrophoneOrTheCameraGivesTheUsualTime() {
        val muted = end(1_000) { _, ms -> listening.copy(hardwareMicMuted = ms < 4_000) }
        assertTrue("$muted", muted >= 15_000)
    }

    private companion object {
        const val CHIME_MS = 135L
    }
}
