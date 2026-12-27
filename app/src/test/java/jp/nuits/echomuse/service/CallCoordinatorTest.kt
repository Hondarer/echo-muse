package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CallSilenceTimer
import jp.nuits.muse.protocol.VoiceCallEvent
import jp.nuits.muse.rtc.VideoCallEvent
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class CallCoordinatorTest {
    private val state = MutableStateFlow(EchoMuseUiState(callPhase = CallPhase.CONNECTING))
    private var active = true
    private var chimes = 0
    private var now = 0L
    private val events = CallCoordinator(state, { active }, CallSilenceTimer {}, { now }) { chimes++ }

    @Test fun levelsDoNotSignalReadinessOrEndThinking() {
        events.onVideo(VideoCallEvent.AudioLevel(10, false))
        assertEquals(CallPhase.CONNECTING, state.value.callPhase)
        events.onVoice(VoiceCallEvent.Ready)
        events.onVoice(VoiceCallEvent.WorkingChanged(true))
        events.onVoice(VoiceCallEvent.AudioLevel(5, false))
        assertEquals(CallPhase.THINKING, state.value.callPhase)
        events.onVoice(VoiceCallEvent.AudioLevel(0, true))
        assertEquals(CallPhase.SPEAKING, state.value.callPhase)
        events.onVoice(VoiceCallEvent.AudioLevel(10, false))
        assertEquals(CallPhase.LISTENING, state.value.callPhase)
    }

    @Test fun videoCallsKeepSpeakingThroughShortPauses() {
        events.onVideo(VideoCallEvent.Connected("udp"))
        events.onVideo(VideoCallEvent.AudioLevel(0, true))
        now += 999
        events.onVideo(VideoCallEvent.AudioLevel(20, false))
        assertEquals(CallPhase.SPEAKING, state.value.callPhase)
        events.onVideo(VideoCallEvent.AudioLevel(0, true))
        now += 999
        events.onVideo(VideoCallEvent.AudioLevel(20, false))
        assertEquals(CallPhase.SPEAKING, state.value.callPhase)
        now += 1
        events.onVideo(VideoCallEvent.AudioLevel(20, false))
        assertEquals(CallPhase.LISTENING, state.value.callPhase)
    }

    private fun level(speaking: Boolean, afterMs: Long = 0) {
        now += afterMs
        events.onVoice(VoiceCallEvent.AudioLevel(0, speaking))
    }

    @Test fun workThatOutlastsAReplyShowsAgainAfterHalfASecond() {
        events.onVoice(VoiceCallEvent.Ready)
        events.onVoice(VoiceCallEvent.WorkingChanged(true))
        level(speaking = true)
        level(speaking = false, afterMs = 499)
        assertEquals(CallPhase.LISTENING, state.value.callPhase)
        level(speaking = true)
        level(speaking = false, afterMs = 499)
        assertEquals(CallPhase.LISTENING, state.value.callPhase)
        level(speaking = false, afterMs = 1)
        assertEquals(CallPhase.THINKING, state.value.callPhase)
        level(speaking = true)
        assertEquals(CallPhase.SPEAKING, state.value.callPhase)
    }

    @Test fun workSettledSoonAfterAReplyNeverShows() {
        events.onVoice(VoiceCallEvent.Ready)
        events.onVoice(VoiceCallEvent.WorkingChanged(true))
        level(speaking = true)
        level(speaking = false, afterMs = 400)
        events.onVoice(VoiceCallEvent.WorkingChanged(false))
        level(speaking = false, afterMs = 1_000)
        assertEquals(CallPhase.LISTENING, state.value.callPhase)
    }

    @Test fun aReplyStoppedByTheUserKeepsListening() {
        events.onVoice(VoiceCallEvent.Ready)
        events.onVoice(VoiceCallEvent.WorkingChanged(true))
        level(speaking = true)
        events.onVoice(VoiceCallEvent.PlaybackFlushed(listOf("r")))
        level(speaking = false, afterMs = 1_000)
        assertEquals(CallPhase.LISTENING, state.value.callPhase)
        level(speaking = true)
        level(speaking = false, afterMs = 500)
        assertEquals(CallPhase.THINKING, state.value.callPhase)
    }

    @Test fun closedAndReplacedCallsCannotUpdateTheScreenOrPlayReady() {
        events.onVideo(VideoCallEvent.Connected("udp"))
        assertEquals("udp", state.value.videoTransport)
        events.onVideo(VideoCallEvent.AudioLevel(30, true))
        assertEquals(CallPhase.SPEAKING, state.value.callPhase)
        active = false
        val before = state.value
        events.onVideo(VideoCallEvent.VideoFrame(320, 240))
        events.onVideo(VideoCallEvent.Connected("tcp"))
        assertSame(before, state.value)
        active = true
        state.value = EchoMuseUiState()
        events.onVoice(VoiceCallEvent.Ready)
        assertEquals(CallPhase.IDLE, state.value.callPhase)
        assertEquals(1, chimes)
    }

    @Test fun cachedTargetsRequireMatchingOwnerVmAndAge() {
        val target = LinkCoordinator.CachedVmTarget("a", "one", "", "", 10L)
        assertTrue(target.usableBy("a", null, 10L))
        assertTrue(target.usableBy("a", "one", 10L))
        assertFalse(target.usableBy("a", "two", 10L))
        assertFalse(target.usableBy("b", "one", 10L))
        assertFalse(target.usableBy("a", "one", 10L + 25 * 60_000L))
    }

    @Test fun whatTheUserSaidKeepsThePhaseAndThePicture() {
        events.onVoice(VoiceCallEvent.Ready)
        events.onVoice(VoiceCallEvent.WorkingChanged(true))
        events.onVoice(VoiceCallEvent.TranscriptDelta("r", "answer"))
        val picture = android.graphics.drawable.ColorDrawable()
        state.value = state.value.copy(callPicture = picture)
        events.onUserLine(UserLine("u", "question"))
        assertEquals("question\n\nanswer", state.value.transcriptText)
        assertEquals(listOf(0..7), state.value.transcriptUserParts)
        assertEquals(CallPhase.SPEAKING, state.value.callPhase)
        assertSame(picture, state.value.callPicture)
        active = false
        events.onUserLine(UserLine("v", "late"))
        assertEquals("question\n\nanswer", state.value.transcriptText)
    }
}
