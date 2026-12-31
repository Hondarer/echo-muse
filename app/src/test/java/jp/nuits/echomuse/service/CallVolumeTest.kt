package jp.nuits.echomuse.service

import jp.nuits.echomuse.service.CallVolume.Ducked
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallVolumeTest {
    @Test fun lowersTheMusicByTheSetting() {
        assertEquals(listOf(0, 1, 1, 1, 3, 4), listOf(0, 1, 2, 3, 10, 15).map { CallVolume.lowered(it, 25) })
        assertEquals(12, CallVolume.lowered(12, 100))
        assertEquals(0, CallVolume.lowered(12, 0))
    }

    @Test fun returnsToTheVolumeBeforeTheCall() {
        assertEquals(12, CallVolume.levelAfterCall(4, Ducked(12, 4)))
        // The phone answered with its own rounded volume.
        assertEquals(12, CallVolume.levelAfterCall(5, Ducked(12, 4)))
    }

    @Test fun keepsAVolumeThatSomeoneElseSet() {
        assertNull(CallVolume.levelAfterCall(9, Ducked(12, 4)))
        assertNull(CallVolume.levelAfterCall(2, Ducked(1, 1)))
    }

    @Test fun lowersMusicThatStartsDuringTheCall() {
        val ducked = Ducked(8, 2)
        fun again(current: Int, previous: Int = 2, justStarted: Boolean = false) =
            CallVolume.levelToLowerAgain(current, previous, ducked, justStarted)

        // The phone returns to the volume before the call, with or without a notice that it plays.
        assertEquals(8, again(8))
        assertEquals(8, again(7))
        // A phone with a volume of its own.
        assertEquals(12, again(12, justStarted = true))
        // Already low, also after rounding.
        assertNull(again(2, justStarted = true))
        assertNull(again(3, justStarted = true))
    }

    @Test fun leavesMusicThatTheUserTurnsUpOnThePhone() {
        val ducked = Ducked(8, 2)
        for (current in 3..12) {
            assertNull(CallVolume.levelToLowerAgain(current, current - 1, ducked, justStarted = false))
        }
    }

    @Test fun matchesTheVoiceToTheMusic() {
        val db = mapOf(1 to -24f, 2 to -16f, 3 to -8f, 4 to 0f)
        fun match(target: Float) = CallVolume.voiceLevel(target, 1..4) { db.getValue(it) }

        assertEquals(3 to 1f, match(-8f))
        val (index, gain) = match(-14f)
        assertEquals(3, index)
        assertEquals(0.501f, gain, 0.001f) // -6 dB
        // Quieter than the voice stream goes on its own.
        val (lowest, quiet) = match(-44f)
        assertEquals(1, lowest)
        assertEquals(0.1f, quiet, 0.001f)
        // A boost cannot go above the maximum.
        assertEquals(4 to 1f, match(3f))
    }

    @Test fun aVolumeInPercentCanBeBetweenTwoSteps() {
        val db = mapOf(1 to -40f, 2 to -20f, 3 to -10f, 4 to 0f)
        fun share(percent: Int) = CallVolume.shareDb(percent, 4) { db.getValue(it) }
        assertEquals(listOf(-40f, -40f, -20f, -15f, 0f), listOf(5, 25, 50, 63, 100).map { Math.round(share(it)).toFloat() })
    }
}
