package jp.nuits.echomuse.audio

import jp.nuits.muse.protocol.RealtimeVoiceCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.log10

class EarconPlayerTest {
    /** The loudest 100 ms, in dB. */
    private fun loudness(pcm: ByteArray): Double {
        val window = RealtimeVoiceCall.SAMPLE_RATE * 2 / 10
        return 20 * log10((0..pcm.size - window step 480).maxOf { RealtimeVoiceCall.pcmRms(pcm.copyOfRange(it, it + window)) }.toDouble())
    }

    @Test fun theEnterKeyHasAThirdOfTheAmplitudeOfAPicture() {
        val picture = loudness(EarconPlayer.pictureShownPcm)
        assertEquals(picture + 20 * log10(0.33), loudness(EarconPlayer.enterPcm), 1.0)
    }

    @Test fun aNoticeOfTheIphoneIsAsLoudAsAPicture() =
        assertEquals(loudness(EarconPlayer.pictureShownPcm), loudness(EarconPlayer.iphoneNoticePcm), 1.0)

    private fun samples(pcm: ByteArray) = (pcm.indices step 2).map { (pcm[it].toInt() and 0xff) or (pcm[it + 1].toInt() shl 8) }

    @Test fun theRingtoneLastsAbout1Point2Seconds() {
        val pcm = EarconPlayer.ringtonePcm
        assertEquals(1_200.0, pcm.size / 2 * 1000.0 / RealtimeVoiceCall.SAMPLE_RATE, 50.0)
        val tenth = RealtimeVoiceCall.SAMPLE_RATE * 2 / 10
        // It still sounds shortly before the end, and has faded out at it.
        assertTrue(RealtimeVoiceCall.pcmRms(pcm.copyOfRange(pcm.size - 2 * tenth, pcm.size - tenth)) > 500)
        assertTrue(samples(pcm).takeLast(20).all { abs(it) < 200 })
    }

    @Test fun theRingtoneDoesNotClip() {
        val peak = samples(EarconPlayer.ringtonePcm).maxOf { abs(it) }
        assertTrue("peak $peak", peak < (0.95 * 32767).toInt())
    }

    @Test fun theRingtoneIsLouderThanTheNoticeChime() {
        val notice = loudness(EarconPlayer.noticeChimePcm)
        assertTrue(loudness(EarconPlayer.ringtonePcm) >= notice)
    }
}
