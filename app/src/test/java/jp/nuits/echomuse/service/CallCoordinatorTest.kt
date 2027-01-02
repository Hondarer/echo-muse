package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CallSilenceTimer
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.VoiceCallEvent
import jp.nuits.muse.protocol.VoicePcmSink
import jp.nuits.muse.rtc.VideoCallEvent
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class CallCoordinatorTest {
    private val state = MutableStateFlow(EchoMuseUiState(callPhase = CallPhase.CONNECTING))
    private var active = true
    private var chimes = 0
    private var farewells = 0
    private var museEnds = 0
    private var reactions = 0
    private var now = 0L
    private val events = CallCoordinator(state, { active }, CallSilence(CallSilenceTimer {}), { now }, farewell = { farewells++ },
        museEnded = { museEnds++ }, reactionShown = { reactions++ }) { chimes++ }

    private val speaker = object : VoicePcmSink {
        override val queueCapacityBytes = 1920 * 8
        override var queuedBytes = 0
        override fun writePcm(pcm: ByteArray) = queuedBytes + pcm.size
        override fun flushPcm() = 0
    }
    private val sink = events.watch(speaker)
    private val sound = ByteArray(1920) { if (it % 2 == 1) 16 else 0 } // 40 ms
    private val phase get() = state.value.callPhase

    private fun send(vararg voice: VoiceCallEvent) = voice.forEach { events.onVoice(it) }
    private fun level(speaking: Boolean) = send(VoiceCallEvent.AudioLevel(0, speaking))

    /** [ms] pass without a sound. */
    private fun quiet(ms: Long) {
        now += ms
        level(speaking = false)
    }

    @Test fun doesNotAskTheUserToTalkWhileSomethingIsPrepared() {
        events.preparing(true)
        assertEquals(CallPhase.CONNECTING, phase)
        send(VoiceCallEvent.Ready)
        level(speaking = false)
        assertEquals(CallPhase.THINKING, phase)
        assertEquals(0, chimes)
        assertTrue(state.value.callPreparing)
        events.preparing(false)
        assertEquals(CallPhase.LISTENING, phase)
        assertFalse(state.value.callPreparing)
    }

    @Test fun theFirstWordsOfMuseCannotBeInterrupted() {
        events.opening(true)
        events.preparing(true)
        send(VoiceCallEvent.Ready)
        assertFalse(state.value.canInterrupt)
        events.announcing(true)
        assertEquals(CallPhase.SPEAKING, phase)
        assertFalse(state.value.canInterrupt)
        events.announcing(false)
        events.preparing(false)
        events.opening(false)
        assertFalse(state.value.canInterrupt)
        // A reply after the ready sound.
        events.announcing(true)
        assertTrue(state.value.canInterrupt)
    }

    @Test fun callTimeStartsWhenTheUserCanTalk() {
        now = 5_000L
        val (call, cue) = connectWithoutCue()
        assertNull(state.value.callTalkSince)
        now = 6_000L
        assertTrue(cue())
        assertEquals(6_000L, state.value.callTalkSince)
        now = 60_000L
        call.onVoice(VoiceCallEvent.AudioLevel(200, false))
        call.announcing(true)
        assertEquals(6_000L, state.value.callTalkSince)
    }

    /** Connects a call that does not ask the user to talk before the returned function is called. */
    private fun connectWithoutCue(video: Boolean = false): Pair<CallCoordinator, () -> Boolean> {
        var cue: (() -> Boolean)? = null
        val call = CallCoordinator(state, { active }, CallSilence(CallSilenceTimer {}), { now }, awaitCue = { cue = it }) { chimes++ }
        if (video) call.onVideo(VideoCallEvent.Connected("udp")) else call.onVoice(VoiceCallEvent.Ready)
        return call to checkNotNull(cue)
    }

    @Test fun nothingIsHeardOrShownWhileTheCallIsQuiet() {
        state.value = EchoMuseUiState(callPhase = CallPhase.CONNECTING)
        val written = mutableListOf<ByteArray>()
        val output = object : VoicePcmSink by speaker {
            override fun writePcm(pcm: ByteArray): Int = speaker.writePcm(pcm).also { written += pcm }
        }
        val gate = events.gate(events.watch(output))
        events.preparing(true)
        events.quiet(true)
        events.onVoice(VoiceCallEvent.Ready)
        events.onVoice(VoiceCallEvent.TranscriptDelta("a", "もう一つのお知らせ"))
        events.onVoice(VoiceCallEvent.AudioChunk(null, 0, sound))
        gate.writePcm(sound)
        assertEquals(CallPhase.THINKING, phase)
        assertFalse(state.value.replyQueued)
        assertTrue(written.single().size == sound.size && written.single().all { it == 0.toByte() })
        assertTrue("The rest has to be stopped", events.quiet(false))
        events.preparing(false)
        events.onVoice(VoiceCallEvent.TranscriptDone("a", "もう一つのお知らせです"))
        assertEquals("", state.value.transcriptText)
        events.onVoice(VoiceCallEvent.AudioChunk(null, 0, sound))
        gate.writePcm(sound)
        assertSame(sound, written.last())
        events.onVoice(VoiceCallEvent.TranscriptDone("b", "返事"))
        assertEquals("返事", state.value.transcriptText)
        events.quiet(true)
        assertFalse("There was nothing", events.quiet(false))
    }

    @Test fun explanationStartsWithoutAskingTheUserToTalk() {
        for (video in listOf(false, true)) {
            state.value = EchoMuseUiState(callPhase = CallPhase.CONNECTING)
            val call = CallCoordinator(state, { active }, CallSilence(CallSilenceTimer {}), { now }, awaitCue = { fail("waits for the sound") }) { chimes++ }
            call.preparing(true)
            if (video) call.onVideo(VideoCallEvent.Connected("udp")) else call.onVoice(VoiceCallEvent.Ready)
            assertEquals(CallPhase.THINKING, phase)
            assertTrue(state.value.callPreparing)
            call.announcing(true)
            assertEquals(CallPhase.SPEAKING, phase)
            assertFalse(state.value.callPreparing)
            call.preparing(false)
            assertEquals(CallPhase.SPEAKING, phase)
            call.announcing(false)
            assertEquals(CallPhase.LISTENING, phase)
            assertEquals(0, chimes)
        }
    }

    @Test fun screenAsksToTalkTogetherWithTheSound() {
        val (voice, cue) = connectWithoutCue()
        voice.onVoice(VoiceCallEvent.AudioLevel(200, false))
        assertEquals(CallPhase.CONNECTING, phase)
        assertEquals(0, chimes)
        assertTrue(cue())
        assertEquals(CallPhase.LISTENING, phase)
        assertEquals(1, chimes)

        state.value = EchoMuseUiState(callPhase = CallPhase.WAKING_VM)
        val (video, videoCue) = connectWithoutCue(video = true)
        video.onVideo(VideoCallEvent.AudioLevel(200, false))
        assertEquals(CallPhase.CONNECTING, phase)
        assertTrue(videoCue())
        assertEquals(CallPhase.LISTENING, phase)
        assertEquals(2, chimes)
    }

    @Test fun answerBeforeTheSoundReplacesIt() {
        val (voice, cue) = connectWithoutCue()
        now += 600
        voice.onVoice(VoiceCallEvent.WorkingChanged(true))
        now += 500
        voice.onVoice(VoiceCallEvent.AudioLevel(0, false))
        assertEquals(CallPhase.THINKING, phase)
        assertFalse(cue())
        assertEquals(CallPhase.THINKING, phase)
        assertEquals(0, chimes)
    }

    @Test fun videoLinesBeforeTheSoundAreKept() {
        val (video, cue) = connectWithoutCue(video = true)
        video.onVideoUserLine(UserLine("a", "天気は?"))
        assertEquals("天気は?", state.value.transcriptText)
        active = false
        assertFalse(cue())
        assertEquals(0, chimes)
    }

    @Test fun levelsDoNotSignalReadinessOrEndThinking() {
        events.onVideo(VideoCallEvent.AudioLevel(10, false))
        assertEquals(CallPhase.CONNECTING, phase)
        level(speaking = false)
        assertEquals(CallPhase.CONNECTING, phase)
        send(VoiceCallEvent.Ready, VoiceCallEvent.WorkingChanged(true), VoiceCallEvent.AudioLevel(5, false))
        quiet(500)
        send(VoiceCallEvent.AudioLevel(5, false))
        assertEquals(CallPhase.THINKING, phase)
        assertEquals(5, state.value.micRms)
    }

    /** The SDK itself reports speech until about 1 s after the last sound. */
    @Test fun videoCallsEndTheSpeechWithTheSdk() {
        events.onVideo(VideoCallEvent.Connected("udp"))
        events.onVideo(VideoCallEvent.AudioLevel(0, true))
        now += 999
        events.onVideo(VideoCallEvent.AudioLevel(0, true))
        assertEquals(CallPhase.SPEAKING, phase)
        now += 1
        events.onVideo(VideoCallEvent.AudioLevel(20, false))
        assertEquals(CallPhase.LISTENING, phase)
    }

    @Test fun workThatStartsDuringTheSpeechOfAVideoCallShowsAfterIt() {
        fun video(ms: Long, speaking: Boolean) {
            now += ms
            events.onVideo(VideoCallEvent.AudioLevel(0, speaking))
        }
        events.onVideo(VideoCallEvent.Connected("udp"))
        video(0, speaking = true)
        events.onVideoWorking(true)
        video(2_000, speaking = true)
        assertEquals(CallPhase.SPEAKING, phase)
        video(10, speaking = false)
        assertEquals(CallPhase.THINKING, phase)
        events.onVideoWorking(false)
        video(3_000, speaking = false)
        assertEquals(CallPhase.LISTENING, phase)
    }

    /** The library reports work only when it changes, so the one report during the speech must not get lost. */
    @Test fun workThatStartsDuringTheSpeechShowsAfterIt() {
        for (stillSpeaking in listOf(false, true)) {
            state.value = EchoMuseUiState(callPhase = CallPhase.CONNECTING)
            send(VoiceCallEvent.Ready, VoiceCallEvent.AudioChunk("r", 0, sound))
            sink.writePcm(sound)
            level(speaking = true)
            assertEquals(CallPhase.SPEAKING, phase)
            send(VoiceCallEvent.WorkingChanged(true))
            assertEquals(CallPhase.SPEAKING, phase)
            now += 3_000
            level(stillSpeaking)
            now += 3_000
            level(stillSpeaking)
            assertEquals(CallPhase.THINKING, phase)
            send(VoiceCallEvent.WorkingChanged(false))
            level(speaking = false)
            assertEquals(CallPhase.LISTENING, phase)
        }
    }

    @Test fun videoCallsShowWorkOfTheChatThatLasts() {
        fun video(ms: Long, speaking: Boolean = false) {
            now += ms
            events.onVideo(VideoCallEvent.AudioLevel(0, speaking))
        }
        events.onVideo(VideoCallEvent.Connected("udp"))
        events.onVideoWorking(true)
        video(1_999)
        assertEquals(CallPhase.LISTENING, phase)
        events.onVideoWorking(true)
        video(1)
        assertEquals(CallPhase.THINKING, phase)
        video(0, speaking = true)
        assertEquals(CallPhase.SPEAKING, phase)
        video(1)
        assertEquals(CallPhase.THINKING, phase)
        events.onVideoWorking(false)
        video(2_999)
        assertEquals(CallPhase.THINKING, phase)
        video(1)
        assertEquals(CallPhase.LISTENING, phase)
    }

    @Test fun theWorkTextStaysUntilTheReplyIsHeard() {
        fun text() = state.value.workText
        fun video(ms: Long, speaking: Boolean = false) {
            now += ms
            events.onVideo(VideoCallEvent.AudioLevel(0, speaking))
        }
        fun work(text: String?) {
            events.onChatWork(text)
            events.onVideoWorking(text != null)
        }
        events.onVideo(VideoCallEvent.Connected("udp"))
        work("a")
        video(2_000)
        assertEquals(CallPhase.THINKING, phase)
        assertEquals("a", text())
        work("b")
        assertEquals("b", text())
        work(null)
        video(1_200)
        assertEquals(CallPhase.THINKING, phase)
        assertEquals("b", text())
        video(0, speaking = true)
        assertEquals("", text())
        work("")
        video(2_000)
        assertEquals(CallPhase.THINKING, phase)
        assertEquals("", text())
    }

    @Test fun videoCallsPutAReactionAfterTheLastLineOfTheUser() {
        events.onVideo(VideoCallEvent.Connected("udp"))
        events.onVideoUserLine(UserLine("1", "hi"))
        events.onVideoReplyLine(ReplyLine("a", "wait", done = false))
        events.onReaction("👀")
        assertEquals("hi\u00a0👀\n\nwait", state.value.transcriptText)
        assertEquals(listOf(0..1), state.value.transcriptUserParts)
        assertEquals(listOf(3..4), state.value.transcriptReactions)
        // Another emoji for the same line makes no sound.
        events.onReaction("🔍")
        assertEquals(1, reactions)
        events.onVideoUserLine(UserLine("2", "ho"))
        assertEquals(1, reactions)
        events.onReaction("👀")
        assertEquals(2, reactions)
    }

    @Test fun videoCallsKeepSpeakingWhileTheReplyIsUnfinished() {
        fun video(ms: Long, speaking: Boolean = false) {
            now += ms
            events.onVideo(VideoCallEvent.AudioLevel(0, speaking))
        }
        events.onVideo(VideoCallEvent.Connected("udp"))
        events.onVideoReplyLine(ReplyLine("a", "x", done = false))
        assertEquals(CallPhase.LISTENING, phase)
        video(0, speaking = true)
        video(2_999)
        assertEquals(CallPhase.SPEAKING, phase)
        video(1)
        assertEquals(CallPhase.LISTENING, phase)
        video(0, speaking = true)
        events.onVideoReplyLine(ReplyLine("a", "xy", done = true))
        video(1_000)
        assertEquals(CallPhase.LISTENING, phase)
    }

    @Test fun videoCallsNeverShowWorkBeforeAQuickReply() {
        events.onVideo(VideoCallEvent.AudioLevel(0, false))
        events.onVideoWorking(true)
        now += 5_000
        events.onVideo(VideoCallEvent.AudioLevel(0, false))
        assertEquals(CallPhase.CONNECTING, phase)
        events.onVideoWorking(false)
        events.onVideo(VideoCallEvent.Connected("udp"))
        events.onVideoWorking(true)
        now += 1_500
        events.onVideo(VideoCallEvent.AudioLevel(0, false))
        assertEquals(CallPhase.LISTENING, phase)
        events.onVideo(VideoCallEvent.AudioLevel(0, true))
        events.onVideoWorking(false)
        now += 1_000
        events.onVideo(VideoCallEvent.AudioLevel(0, false))
        assertEquals(CallPhase.LISTENING, phase)
    }

    /** Muse says something in the open response, and [ms] pass after the sound. */
    private fun say(id: String, ms: Long) {
        send(VoiceCallEvent.AudioChunk(id, 0, sound))
        sink.writePcm(sound)
        level(speaking = true)
        assertEquals(CallPhase.SPEAKING, phase)
        now += 40
        level(speaking = true)
        now += ms
        level(speaking = true)
    }

    @Test fun aQuickReplyNeverShowsWork() {
        send(VoiceCallEvent.Ready, VoiceCallEvent.WorkingChanged(true), VoiceCallEvent.ResponseStarted("r"))
        quiet(1_350)
        assertEquals(CallPhase.LISTENING, phase)
        say("r", ms = 0)
    }

    @Test fun aSlowReplyShowsWork() {
        send(VoiceCallEvent.Ready, VoiceCallEvent.WorkingChanged(true), VoiceCallEvent.ResponseStarted("r"))
        quiet(1_999)
        assertEquals(CallPhase.LISTENING, phase)
        quiet(1)
        assertEquals(CallPhase.THINKING, phase)
    }

    @Test fun workShowsAfterAFinishedResponseAndStaysUntilTheNextSound() {
        send(VoiceCallEvent.Ready, VoiceCallEvent.WorkingChanged(true), VoiceCallEvent.ResponseStarted("r"))
        send(VoiceCallEvent.AudioChunk("r", 0, sound + sound))
        sink.writePcm(sound)
        level(speaking = true)
        now += 40
        send(VoiceCallEvent.ResponseDone("r", "completed"))
        now += 600
        level(speaking = true)
        assertEquals(CallPhase.SPEAKING, phase) // The second piece is still waiting.
        sink.writePcm(sound)
        quiet(40)
        quiet(499)
        assertEquals(CallPhase.SPEAKING, phase)
        quiet(1)
        assertEquals(CallPhase.THINKING, phase)
        send(VoiceCallEvent.ResponseStarted("r2"))
        quiet(600)
        assertEquals(CallPhase.THINKING, phase)
        say("r2", ms = 0)
        send(VoiceCallEvent.WorkingChanged(false))
        level(speaking = false)
        assertEquals(CallPhase.LISTENING, phase)
    }

    @Test fun workThatEndsWithoutAReplyReturnsToListening() {
        send(VoiceCallEvent.Ready, VoiceCallEvent.WorkingChanged(true))
        quiet(500)
        assertEquals(CallPhase.THINKING, phase)
        send(VoiceCallEvent.WorkingChanged(false))
        assertEquals(CallPhase.LISTENING, phase)
    }

    @Test fun speakingShowsWhenTheReplyReachesTheSpeaker() {
        send(VoiceCallEvent.Ready, VoiceCallEvent.WorkingChanged(true), VoiceCallEvent.ResponseStarted("r"))
        quiet(2_000)
        assertFalse(state.value.replyQueued)
        send(VoiceCallEvent.AudioChunk("r", 0, sound + sound))
        assertEquals(CallPhase.THINKING, phase)
        assertTrue(state.value.replyQueued)
        speaker.queuedBytes = 300 * 48 // Silence that plays first
        sink.writePcm(sound)
        now += 40
        sink.writePcm(sound)
        now += 259
        level(speaking = true)
        assertEquals(CallPhase.THINKING, phase)
        now += 1
        level(speaking = true)
        assertEquals(CallPhase.SPEAKING, phase)
    }

    @Test fun pausesInsideAResponseKeepSpeaking() {
        send(VoiceCallEvent.Ready, VoiceCallEvent.WorkingChanged(true), VoiceCallEvent.ResponseStarted("r"))
        say("r", ms = 450)
        assertEquals(CallPhase.SPEAKING, phase)
        say("r", ms = 1_999)
        assertEquals(CallPhase.SPEAKING, phase)
        now += 1
        level(speaking = true)
        assertEquals(CallPhase.THINKING, phase)
        say("r", ms = 0)
        assertEquals(CallPhase.SPEAKING, phase)
    }

    @Test fun aTurnThatSettlesJustAfterItsLastSoundNeverShowsWork() {
        send(VoiceCallEvent.Ready, VoiceCallEvent.WorkingChanged(true), VoiceCallEvent.ResponseStarted("r"))
        say("r", ms = 3)
        send(VoiceCallEvent.ResponseDone("r", "completed"))
        quiet(499)
        assertEquals(CallPhase.SPEAKING, phase)
        send(VoiceCallEvent.WorkingChanged(false))
        assertEquals(CallPhase.LISTENING, phase)
    }

    @Test fun workSettledBeforeTheSoundEndsNeverShows() {
        send(VoiceCallEvent.Ready, VoiceCallEvent.WorkingChanged(true), VoiceCallEvent.AudioChunk("r", 0, sound))
        sink.writePcm(sound)
        send(VoiceCallEvent.WorkingChanged(false))
        now += 40
        level(speaking = true)
        assertEquals(CallPhase.SPEAKING, phase)
        level(speaking = false)
        assertEquals(CallPhase.LISTENING, phase)
    }

    @Test fun aReplyStoppedByTheUserKeepsListeningUntilTheNextResponse() {
        send(VoiceCallEvent.Ready, VoiceCallEvent.WorkingChanged(true), VoiceCallEvent.AudioChunk("r", 0, sound))
        sink.flushPcm()
        send(VoiceCallEvent.PlaybackFlushed(listOf("r")))
        quiet(2_000)
        assertEquals(CallPhase.LISTENING, phase)
        send(VoiceCallEvent.ResponseStarted("r2"))
        quiet(2_000)
        assertEquals(CallPhase.THINKING, phase)
    }

    @Test fun aGoodbyeEndsAVideoCallAfterTheReply() {
        // A line repeated before the connection belongs to an earlier call.
        events.onVideoUserLine(UserLine("old", "バイバイ"))
        events.onVideo(VideoCallEvent.Connected("udp"))
        now += 20_000
        events.onVideo(VideoCallEvent.AudioLevel(20, false))
        assertEquals(0, farewells)
        events.onVideoUserLine(UserLine("new", "バイバイ"))
        now += 1_000
        events.onVideo(VideoCallEvent.AudioLevel(0, true))
        now += CallFarewell.LINGER_MS - 1
        events.onVideo(VideoCallEvent.AudioLevel(20, false))
        assertEquals(0, farewells)
        now += 1
        repeat(2) { events.onVideo(VideoCallEvent.AudioLevel(20, false)) }
        assertEquals(1, farewells)
    }

    @Test fun aGoodbyeEndsAVoiceCallAlsoWhileMuseStillWorks() {
        events.onUserLine(UserLine("old", "バイバイ"))
        send(VoiceCallEvent.Ready)
        quiet(20_000)
        assertEquals(0, farewells)
        send(VoiceCallEvent.WorkingChanged(true))
        events.onUserLine(UserLine("new", "じゃあね、バイバイ。"))
        assertEquals("goodbye", assertThrows(CommandFailure::class.java) { events.onChosenReaction("👋") }.code)
        now += 1_000
        sink.writePcm(sound)
        level(speaking = true)
        quiet(39)
        level(speaking = true)
        quiet(CallFarewell.LINGER_MS - 1)
        assertEquals(0, farewells)
        repeat(2) { quiet(1) }
        assertEquals(1, farewells)
    }

    @Test fun theScreenStaysForAMomentAfterTheLastWordOfMuse() {
        now = 60_000
        send(VoiceCallEvent.Ready)
        assertEquals(0L, events.lingerMs())
        events.onUserLine(UserLine("a", "バイバイ"))
        sink.writePcm(sound)
        level(speaking = true)
        assertEquals(CallPhase.SPEAKING, phase)
        assertEquals(40 + CallFarewell.LINGER_MS, events.lingerMs())
        now += 240
        sink.flushPcm()
        quiet(0)
        assertEquals(CallPhase.SPEAKING, phase)
        assertEquals(CallFarewell.LINGER_MS - 200, events.lingerMs())
        now += CallFarewell.LINGER_MS - 200
        assertEquals(0L, events.lingerMs())
    }

    @Test fun moreWordsAfterAGoodbyeKeepAVoiceCallOpen() {
        send(VoiceCallEvent.Ready)
        events.onUserLine(UserLine("a", "またね"))
        events.onUserLine(UserLine("b", "あ、待って"))
        events.onChosenReaction("😊")
        quiet(20_000)
        assertEquals(0, farewells)
    }

    @Test fun museEndsAVoiceCallOnlyAfterItsWorkAndWords() {
        send(VoiceCallEvent.Ready, VoiceCallEvent.WorkingChanged(true), VoiceCallEvent.ResponseStarted("r"))
        now = 1_000
        events.leave(byMuse = true)
        quiet(CallFarewell.NO_REPLY_MS)
        assertEquals("Muse still works on its last words", 0, museEnds)
        say("r", ms = 0)
        send(VoiceCallEvent.ResponseDone("r", "completed"))
        quiet(CallFarewell.LINGER_MS + 100)
        assertEquals("Muse still works", 0, museEnds)
        send(VoiceCallEvent.WorkingChanged(false))
        quiet(1)
        assertEquals(1, museEnds)
        assertEquals(0, farewells)
    }

    @Test fun whatTheUserBeginsAfterMuseAskedToEndKeepsAVoiceCallOpen() {
        connect()
        events.leave(byMuse = true)
        starts("a")
        now += 500
        sink.writePcm(sound)
        level(speaking = true)
        quiet(CallFarewell.LINGER_MS + 1_000)
        assertEquals("The text is still to come", 0, museEnds)
        ends("a", "あ、もう一つ")
        quiet(CallFarewell.NO_REPLY_MS)
        quiet(CallFarewell.HOLD_MS)
        assertEquals(0, museEnds)
    }

    @Test fun theLateTextOfWhatCameBeforeDoesNotKeepTheEndOfMuse() {
        connect()
        starts("a")
        says("a", "じゃあ")
        events.leave(byMuse = true)
        ends("a", "じゃあお願い")
        events.onUserLine(UserLine("1", "じゃあお願い"))
        now += 500
        sink.writePcm(sound)
        level(speaking = true)
        quiet(39)
        level(speaking = true)
        quiet(CallFarewell.LINGER_MS - 1)
        assertEquals(0, museEnds)
        repeat(2) { quiet(1) }
        assertEquals(1, museEnds)
        assertEquals(0, farewells)
    }

    @Test fun wordsWithTheMicrophoneClosedEndTheCallWithoutLevels() {
        events.opening(true)
        events.preparing(true)
        events.quiet(true)
        send(VoiceCallEvent.Ready)
        assertEquals(CallPhase.THINKING, phase)
        now = 1_000
        events.announcing(true)
        now = 4_000
        events.spokeLast()
        events.announcing(false)
        assertEquals("never asks the user to talk", CallPhase.SPEAKING, phase)
        send(VoiceCallEvent.WorkingChanged(true))
        events.tickWork(false)
        assertEquals(CallPhase.SPEAKING, phase)
        now += CallFarewell.LINGER_MS - 1
        events.tickWork(false)
        assertEquals(0, museEnds)
        now += 1
        events.tickWork(false)
        assertEquals(1, museEnds)
        assertEquals(0, chimes)
        assertEquals(0, farewells)
    }

    @Test fun videoCallsShowTheCaptionsOfTheChat() {
        events.onVideoReplyLine(ReplyLine("old", "またね", true))
        events.onVideo(VideoCallEvent.Connected("udp"))
        events.onVideoUserLine(UserLine("a", "天気は?"))
        events.onVideoReplyLine(ReplyLine("b", "晴れ", false))
        events.onVideoReplyLine(ReplyLine("b", "晴れです。", true))
        events.onVideoUserLine(UserLine("c", "明日は?"))
        events.onVideoReplyLine(ReplyLine("d", "雨です。", true))
        assertEquals("天気は?\n\n晴れです。\n\n明日は?\n\n雨です。", state.value.transcriptText)
        assertEquals(2, state.value.transcriptUserParts.size)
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
        events.onVoice(VoiceCallEvent.AudioChunk("r", 0, sound))
        sink.writePcm(sound)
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

    private fun hear(vararg speech: UserSpeech) = speech.forEach(events::onUserSpeech)
    private fun starts(item: String) = hear(UserSpeech.Started(item))
    private fun says(item: String, vararg pieces: String) = pieces.forEach { hear(UserSpeech.Words(item, it)) }
    private fun ends(item: String, text: String) = hear(UserSpeech.Stopped(item), UserSpeech.Text(item, text))

    /** [ms] pass in the call, without a sound. */
    private fun pass(ms: Int) = repeat(ms / 200) {
        now += 200
        level(speaking = false)
        events.tickWork(false)
    }

    private fun shown() = state.value.run {
        jp.nuits.echomuse.ui.captionMessages(transcriptText, transcriptUserParts, transcriptReactions, transcriptWaiting)
            .map { if (it.waiting) "..." else if (it.user) "> ${it.text}" else it.text }
    }

    /** The user does not talk at once. */
    private fun connect() {
        send(VoiceCallEvent.Ready)
        now += 2_000
    }

    @Test fun theBubbleGrowsWithTheWordsOfTheUser() {
        connect()
        assertEquals(emptyList<String>(), shown())
        starts("a")
        assertEquals(listOf("..."), shown())
        assertTrue("nothing is known to be said", state.value.transcriptUserParts.isEmpty())
        says("a", "good")
        assertEquals(listOf("> good"), shown())
        assertNull(state.value.transcriptWaiting)
        says("a", " mor", "ning")
        assertEquals(listOf("> good morning"), shown())
        ends("a", "Good morning.")
        assertEquals(listOf("> Good morning."), shown())
        events.onUserLine(UserLine("1", "Good morning"))
        assertEquals("the first line waits for its turn", listOf("> Good morning."), shown())
        send(VoiceCallEvent.WorkingChanged(true))
        assertEquals(listOf("> Good morning"), shown())
        send(VoiceCallEvent.TranscriptDone("r", "hello"), VoiceCallEvent.WorkingChanged(false))
        assertEquals(listOf("> Good morning", "hello"), shown())
        starts("b")
        assertEquals(listOf("> Good morning", "hello", "..."), shown())
        says("b", "more")
        events.onUserLine(UserLine("2", "more"))
        assertEquals(listOf("> Good morning", "hello", "> more"), shown())
        says("b", " late")
        ends("b", "more late")
        assertEquals("the chat has the last word", listOf("> Good morning", "hello", "> more"), shown())
    }

    @Test fun theEndOfTheWakeWordLeavesTheHint() {
        val (call, cue) = connectWithoutCue()
        assertTrue(cue())
        now += 800
        call.onUserSpeech(UserSpeech.Started("a"))
        assertEquals(CallPhase.LISTENING, phase)
        assertEquals("", state.value.transcriptText)
        call.onUserSpeech(UserSpeech.Words("a", "hi"))
        assertEquals(listOf("> hi"), shown())
        now += 1_000
        call.onUserSpeech(UserSpeech.Started("b"))
        assertEquals(listOf("> hi", "..."), shown())
    }

    @Test fun whatBringsNoLineLeavesAlone() {
        connect()
        send(VoiceCallEvent.TranscriptDone("r", "hello"))
        starts("a")
        ends("a", "")
        assertEquals("not understood", listOf("hello"), shown())
        starts("b")
        says("b", "well")
        send(VoiceCallEvent.InputSuppressed)
        assertEquals("not meant for Muse", listOf("hello"), shown())
        starts("c")
        pass(6_000)
        assertEquals("the user may talk for long", listOf("hello", "..."), shown())
        says("c", "so")
        hear(UserSpeech.Stopped("c"))
        pass(3_000)
        assertEquals(listOf("hello", "> so"), shown())
        pass(2_000)
        assertEquals(listOf("hello"), shown())
        starts("d")
        pass(31_000)
        assertEquals("the end was never told", listOf("hello"), shown())
    }

    @Test fun theFirstDotsLeadBackToTheHint() {
        connect()
        starts("a")
        ends("a", "")
        assertEquals("", state.value.transcriptText)
    }

    @Test fun aReplyBeforeTheLineStaysBelowIt() {
        connect()
        starts("a")
        says("a", "hi")
        send(VoiceCallEvent.WorkingChanged(true), VoiceCallEvent.TranscriptDone("r", "hello"))
        assertEquals(listOf("> hi", "hello"), shown())
        events.onUserLine(UserLine("1", "Hi"))
        assertEquals(listOf("> Hi", "hello"), shown())
    }

    @Test fun theNextSentenceGoesOnBelowTheLineOfTheFirst() {
        connect()
        send(VoiceCallEvent.TranscriptDone("r", "hello"))
        starts("a")
        says("a", "one")
        ends("a", "one")
        starts("b")
        assertEquals(listOf("hello", "> one", "..."), shown())
        says("b", "tw")
        events.onUserLine(UserLine("1", "One"))
        assertEquals(listOf("hello", "> One", "> tw"), shown())
        says("b", "o")
        ends("b", "two")
        events.onUserLine(UserLine("2", "Two"))
        assertEquals(listOf("hello", "> One", "> Two"), shown())
    }

    @Test fun nothingIsShownWhileTheUserIsNotAsked() {
        connect()
        events.preparing(true)
        starts("a")
        assertEquals(emptyList<String>(), shown())
        events.preparing(false)
        starts("b")
        assertEquals(listOf("..."), shown())
        events.announcing(true)
        assertEquals(emptyList<String>(), shown())
    }

    @Test fun aLoudRoomBringsNoDotsInAVoiceCall() {
        connect()
        repeat(50) {
            now += 40
            send(VoiceCallEvent.AudioLevel(900, false))
        }
        assertEquals(emptyList<String>(), shown())
    }

    /** The microphone of a video call hears [rms] for [ms]. */
    private fun mic(rms: Int, ms: Int) = repeat(ms / 40) {
        now += 40
        events.onVideo(VideoCallEvent.AudioLevel(rms, false))
        if (it % 6 == 5) events.tickWork(false)
    }

    @Test fun videoCallsShowDotsUntilTheTextArrives() {
        events.onVideo(VideoCallEvent.Connected("udp"))
        mic(900, 600)
        mic(40, 1_000)
        assertEquals("the end of the wake word", emptyList<String>(), shown())
        mic(200, 800)
        assertEquals(listOf("..."), shown())
        events.onVideoUserLine(UserLine("1", "hi"))
        assertEquals(listOf("> hi"), shown())
        mic(40, 1_000)
        mic(200, 800)
        assertEquals(listOf("> hi", "..."), shown())
        mic(40, 5_000)
        assertEquals(listOf("> hi"), shown())
    }
}
