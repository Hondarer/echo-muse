package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.RealtimeVoiceCall
import jp.nuits.muse.wakeword.PreRollFrameBuffer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallInputCoverTest {
    private var now = 10_000L
    private val buffer = PreRollFrameBuffer().apply { startCapture(includePreRoll = false) }
    private val input = CallInput(buffer, clock = { now }) { true }

    /** Sends one frame of the microphone, and returns the level that the call gets. */
    private fun hear(level: Int): Int {
        buffer.pushFrame(ByteArray(RealtimeVoiceCall.FRAME_BYTES) { if (it % 2 == 0) level.toByte() else (level shr 8).toByte() }, now)
        val sent = next()
        now += 40
        return sent
    }

    private fun next() = runBlocking { RealtimeVoiceCall.pcmRms(input.nextFrame()!!) }

    @Test fun speechThatGoesOnAfterTheCoverIsNotLost() {
        input.cover(400, keepSpeech = true)
        // Two frames of silence, then speech.
        assertEquals(List(10) { 0 }, List(10) { hear(if (it < 2) 5 else 1_000 + it) })
        val sent = mutableListOf(hear(2_000))
        while (input.backlogBytes() > 0) sent += next()
        assertEquals(listOf(5, 5) + (2..9).map { 1_000 + it } + 2_000, sent)
        assertEquals(3_000, hear(3_000))
        assertTrue(input.userTalks)
    }

    @Test fun theSoundItselfIsNotSent() {
        input.cover(400, keepSpeech = true)
        repeat(10) { assertEquals(0, hear(if (it < 4) 1_000 else 5)) }
        assertEquals(6, hear(6))
        assertEquals(0, input.backlogBytes())
        assertFalse(input.userTalks)
    }

    @Test fun withoutKeepingNothingComesLater() {
        input.cover(400)
        repeat(10) { assertEquals(0, hear(1_000)) }
        assertEquals(2_000, hear(2_000))
        assertEquals(0, input.backlogBytes())
    }
}
