package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.VoicePcmSink
import org.junit.Assert.*
import org.junit.Test

class CushionedSinkTest {
    private class Output : VoicePcmSink {
        override val queueCapacityBytes = 1920 * 8
        override var queuedBytes = 0
        val written = mutableListOf<ByteArray>()
        override fun writePcm(pcm: ByteArray): Int {
            check(queuedBytes + pcm.size <= queueCapacityBytes)
            written += pcm
            queuedBytes += pcm.size
            return queuedBytes
        }
        override fun flushPcm() = queuedBytes.also { queuedBytes = 0 }
    }

    private val output = Output()
    private val sink = CushionedSink(output)
    private val speech = ByteArray(960) { 1 }

    @Test fun silenceIsAddedOnlyWhenTheQueueRunsDry() {
        assertEquals(CushionedSink.CUSHION + 960, sink.writePcm(speech))
        assertTrue(output.written.dropLast(1).all { pcm -> pcm.all { it == 0.toByte() } })
        assertSame(speech, output.written.last())

        output.written.clear()
        output.queuedBytes = 1920
        assertEquals(1920 + 960, sink.writePcm(speech))
        assertSame(speech, output.written.single())

        output.queuedBytes = 400
        assertEquals(CushionedSink.CUSHION + 960, sink.writePcm(speech))
        assertSame(speech, output.written.last())
    }

    @Test fun theLongestFrameStillFitsAfterTheSilence() {
        val longest = ByteArray(1920) { 1 }
        assertEquals(output.queueCapacityBytes, sink.writePcm(longest))
        assertSame(longest, output.written.last())
    }

    @Test fun flushedAudioIsCushionedAgain() {
        sink.writePcm(speech)
        assertEquals(CushionedSink.CUSHION + 960, sink.flushPcm())
        assertEquals(CushionedSink.CUSHION + 960, sink.writePcm(speech))
    }
}
