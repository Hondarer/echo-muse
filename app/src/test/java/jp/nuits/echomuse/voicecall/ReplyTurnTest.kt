package jp.nuits.echomuse.voicecall

import jp.nuits.muse.protocol.VoiceCallEvent
import jp.nuits.muse.protocol.VoicePcmSink
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReplyTurnTest {
    private var now = 1_000L
    private var done = false
    private val sink = object : VoicePcmSink {
        override val queueCapacityBytes = 3_840
        override var queuedBytes = 0
        override fun writePcm(pcm: ByteArray): Int { queuedBytes += pcm.size; return queuedBytes }
        override fun flushPcm() = queuedBytes.also { queuedBytes = 0 }
    }

    /** Muse has said one sentence, and the next one has not arrived. */
    private fun pause(hold: Boolean?): VoicePlayback {
        val playback = if (hold == null) VoicePlayback(sink, true, {}, clock = { now })
            else VoicePlayback(sink, true, {}, holdReplyTurn = hold, replyDone = { done }, clock = { now })
        playback.audio(
            JSONObject().put("type", "continuous_audio_video.delta").put("response_id", "p"), ByteArray(1_920) { 2 }, true, "r",
        )
        playback.play()
        assertTrue(playback.gated)
        sink.queuedBytes = 0
        now += 40
        playback.observe()
        now += 1_500
        return playback
    }

    @Test fun theMicrophoneOpensBetweenSentencesUnlessTheUserWantsItClosed() {
        assertFalse(pause(hold = null).gated)
        assertFalse(pause(hold = false).gated)
        assertTrue(pause(hold = true).gated)
    }

    @Test fun theMicrophoneOpensWhenTheReplyIsOver() {
        val playback = pause(hold = true)
        done = true
        assertFalse(playback.gated)
        assertFalse(playback.speaking)
    }

    @Test fun aLostEndOpensItAfterThreeSeconds() {
        val playback = pause(hold = true)
        now += 1_800
        assertFalse(playback.gated)
    }

    @Test fun stoppingTheReplyOpensItAtOnce() {
        val playback = pause(hold = true)
        playback.interrupt()
        assertFalse(playback.gated)
    }

    @Test fun aReplyIsDoneWhenItsTurnHasSettled() {
        val turns = VoiceTurns {}
        fun event(type: String, vararg fields: Pair<String, Any>) = JSONObject().put("type", type).also { fields.forEach { (k, v) -> it.put(k, v) } }
        assertTrue(turns.isReplyDone)
        turns.turn(event("hatch.voice.turn_started", "submission_message_id" to "s", "item_id" to "i"))
        assertFalse(turns.isReplyDone)
        turns.response("response.created", JSONObject().put("id", "r").put("submission_message_id", "s"))
        assertFalse(turns.isReplyDone)
        turns.turn(event("hatch.voice.turn_settled", "response_message_id" to "s"))
        assertTrue(turns.isReplyDone)
        turns.turn(event("hatch.voice.turn_started", "submission_message_id" to "s2", "item_id" to "i2"))
        assertFalse(turns.isReplyDone)
        turns.response("response.created", JSONObject().put("id", "r2").put("submission_message_id", "s2"))
        turns.response("response.done", JSONObject().put("id", "r2"))
        assertTrue(turns.isReplyDone)
    }

    @Test fun aResponseWithoutSoundCountsAsSpeechOnlyWithoutTheHold() {
        for (hold in listOf(false, true)) {
            val playback = VoicePlayback(sink, true, {}, holdReplyTurn = hold, replyDone = { done }, clock = { now })
            playback.event(JSONObject().put("type", "response.created").put("response", JSONObject().put("id", "r")))
            assertEquals("r", playback.response)
            assertEquals(!hold, playback.speaking)
        }
    }

    @Test fun suppressedSpeechOfTheUserIsNoWork() {
        val reports = mutableListOf<VoiceCallEvent>()
        val turns = VoiceTurns { reports += it }
        turns.turn(JSONObject().put("type", "hatch.voice.turn_started").put("submission_message_id", "s").put("item_id", "i"))
        assertTrue(turns.working)
        turns.suppress("i")
        assertFalse(turns.working)
        assertEquals(listOf(true, false), reports.filterIsInstance<VoiceCallEvent.WorkingChanged>().map { it.working })
    }
}
