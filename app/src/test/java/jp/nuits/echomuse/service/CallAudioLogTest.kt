package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.VoicePcmSink
import jp.nuits.muse.rtc.MediaStats
import jp.nuits.muse.rtc.VideoH264Sink
import org.junit.Assert.*
import org.junit.Test

class CallAudioLogTest {
    private var now = 1_000L
    private val lines = mutableListOf<String>()
    private val stats = MediaStats()
    private val log = CallAudioLog({ now }, { stats }, { "wifi" }, { lines += it })
    private val output = object : VoicePcmSink {
        override val queueCapacityBytes = 15_360
        override var queuedBytes = 0
        override fun writePcm(pcm: ByteArray) = queuedBytes
        override fun flushPcm() = 0
    }
    private val speaker = log.watch(output)
    private val speech = ByteArray(960)

    private fun write(afterMs: Long, queued: Int) {
        now += afterMs
        output.queuedBytes = queued
        speaker.writePcm(speech)
    }

    @Test fun onlyAnEmptyQueueDuringSpeechIsAGap() {
        write(0, 0) // The first reply
        write(20, 9_600)
        write(400, 480)
        assertEquals("gap=400ms queued=10ms noAudio=0ms noVideo=0ms decode=0ms timer=0ms wifi", lines.single())
        write(5_000, 0) // The next reply
        speaker.flushPcm()
        write(100, 0) // After the user stopped the reply
        assertEquals(1, lines.size)
        log.end()
        assertTrue(lines.last().startsWith("end gaps=1 longest=400ms"))
    }

    @Test fun slowDecodingIsNotedForAWhile() {
        val video = log.watch(object : VideoH264Sink {
            override val needsKeyframe = false
            override val dropped = 7L
            override fun writeUnit(accessUnit: ByteArray, size: Pair<Int, Int>?) { now += 350 }
        })
        assertEquals(7L, video.dropped)
        write(0, 0)
        video.writeUnit(speech, null)
        write(0, 0)
        assertTrue(lines.single().contains(" decode=350ms "))
        write(1_500, 9_600)
        write(600, 0)
        assertTrue(lines.last().contains(" decode=0ms "))
    }
}
