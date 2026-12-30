package jp.nuits.echomuse.audio

import jp.nuits.muse.protocol.RealtimeVoiceCall
import org.junit.Assert.assertEquals
import org.junit.Test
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
}
