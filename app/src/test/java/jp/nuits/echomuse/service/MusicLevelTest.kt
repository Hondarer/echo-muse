package jp.nuits.echomuse.service

import org.junit.Assert.*
import org.junit.Test

class MusicLevelTest {
    private val scale = LoudnessScale(quietestPeak = 0.25f, forget = 0.995f, rangeDb = 14f)

    @Test fun silenceIsAtTheMiddleOfTheBytes() {
        assertEquals(0f, MusicLevel.rms(ByteArray(1024) { 128.toByte() }), 0f)
        assertEquals(3f, MusicLevel.rms(ByteArray(1024) { (if (it % 2 == 0) 125 else 131).toByte() }), 0.001f)
        assertEquals(128f, MusicLevel.rms(ByteArray(1024)), 0.001f)
        assertEquals(0f, MusicLevel.rms(ByteArray(0)), 0f)
    }

    @Test fun aLowVolumeMovesLikeAHighOne() {
        val quiet = LoudnessScale(quietestPeak = 0.25f, forget = 0.995f, rangeDb = 14f)
        for (rms in listOf(40f, 10f, 20f, 40f)) assertEquals(scale.of(rms), quiet.of(rms / 20), 0.001f)
    }

    @Test fun theScaleFollowsWhenTheVolumeIsTurnedDown() {
        assertEquals(1f, scale.of(40f), 0f)
        assertEquals(0f, scale.of(4f), 0f)
        repeat(460) { scale.of(4f) } // 15 s
        assertEquals(1f, scale.of(4f), 0.01f)
    }

    @Test fun silenceIsNeverLoud() {
        repeat(5_000) { assertEquals(0f, scale.of(0f), 0f) }
    }
}
