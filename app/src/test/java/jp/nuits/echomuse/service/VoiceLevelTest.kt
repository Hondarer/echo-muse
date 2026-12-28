package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.VoicePcmSink
import org.junit.Assert.*
import org.junit.Test

class VoiceLevelTest {
    private var now = 1_000L
    private val output = object : VoicePcmSink {
        override val queueCapacityBytes = 1920 * 8
        override var queuedBytes = 0
        override fun writePcm(pcm: ByteArray): Int {
            queuedBytes += pcm.size
            return queuedBytes
        }
        override fun flushPcm() = queuedBytes.also { queuedBytes = 0 }
    }
    private val voice = VoiceLevel { now }
    private val sink = voice.watch(output)

    /** 40 ms of sound. */
    private fun sound(amplitude: Int) = ByteArray(1920).also { pcm ->
        for (i in pcm.indices step 2) {
            pcm[i] = amplitude.toByte()
            pcm[i + 1] = (amplitude shr 8).toByte()
        }
    }

    @Test fun theLevelIsThatOfTheSoundThatIsHeardNow() {
        output.queuedBytes = 4800 // 100 ms of silence
        sink.writePcm(sound(8000))
        sink.writePcm(sound(1000))
        assertEquals(0f, voice.now()!!, 0f)
        now += 110
        assertEquals(1f, voice.now()!!, 0.01f)
        now += 40
        assertEquals(0.25f, voice.now()!!, 0.03f)
        now += 40
        assertEquals(0f, voice.now()!!, 0f)
    }

    @Test fun aQuietVoiceUsesTheWholeRangeButNoiseDoesNot() {
        sink.writePcm(sound(1200))
        assertEquals(1f, voice.now()!!, 0.01f)
        sink.flushPcm()
        val quiet = VoiceLevel { now }
        quiet.watch(output).writePcm(sound(50))
        assertEquals(0f, quiet.now()!!, 0f)
    }

    @Test fun theLevelIsUnknownWithoutAVoice() {
        assertNull(voice.now())
        sink.writePcm(sound(8000))
        sink.flushPcm()
        assertNull(voice.now())
        sink.writePcm(sound(8000))
        now += 1_000
        assertEquals(0f, voice.now()!!, 0f)
        now += 1_000
        assertNull(voice.now())
    }
}
