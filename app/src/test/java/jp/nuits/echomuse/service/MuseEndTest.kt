package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CallSilenceTimer
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.VoiceCallEvent
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

class MuseEndTest {
    private val log: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val state = MutableStateFlow(EchoMuseUiState(callPhase = CallPhase.CONNECTING))
    private var now = 10_000L
    private var ends = 0
    private var leaves = 0
    private val events = CallCoordinator(state, { true }, CallSilence(CallSilenceTimer {}), { now }, museEnded = { ends++ }) { log += "chime" }
    private val phase get() = state.value.callPhase

    /** The call started for Muse, which prepares its first words while it connects. */
    private fun ending(call: Long = 1) = MuseEnd(call).apply {
        opens()
        connect { leaves++ }
    }

    /** Closes the microphone before the connection, as the device does. */
    private fun connect() {
        events.opening(true)
        events.preparing(true)
        events.quiet(true)
        events.onVoice(VoiceCallEvent.Ready)
        assertEquals(CallPhase.THINKING, phase)
    }

    private lateinit var opening: BriefingOpening

    /** Runs the first words of Muse. [speak] plays them, and [whole] is whether the player reports them played to their end. */
    private fun open(
        museEnd: MuseEnd, reply: ReplyLine? = ReplyLine("r", "明日は雨です。", done = true), whole: Boolean = true, speak: suspend () -> Unit = {},
    ) = runBlocking {
        opening = BriefingOpening(
            CallBriefing("facts", BriefingOpening.OPERATION), state, CallSilence(CallSilenceTimer {}),
            ask = { reply },
            load = { MuseSpeech.Clip(ByteArray(1), null) },
            play = ReplyPlayer(
                events,
                mute = { log += if (it) "mic closed" else "mic open" },
                speak = {
                    log += "play"
                    speak()
                    whole
                },
                museEnd = museEnd,
            )::play,
            heard = {},
            first = MuseFirst(
                BriefingOpening.OPERATION, 5_000,
                preparing = { on ->
                    log += if (on) "closed" else "open"
                    events.preparing(on)
                },
                ready = { log += "ready" },
                museEnd = museEnd,
            ),
        )
        withTimeout(5_000) { opening.run() }
    }

    /** The call ends [CallFarewell.LINGER_MS] after the words, without levels of the microphone. */
    private fun assertEndsAfterTheWords() {
        now += CallFarewell.LINGER_MS - 1
        events.tickWork(false)
        assertEquals(0, ends)
        now += 1
        events.tickWork(false)
        assertEquals(1, ends)
    }

    @Test fun aOneWayCallNeverOpensTheMicrophone() {
        val museEnd = ending()
        connect()
        open(museEnd) { assertTrue(MuseEnd.run { museEnd }.getBoolean("ends")) }
        assertEquals(listOf("closed", "mic closed", "play"), log)
        assertEquals("never asks the user to talk", CallPhase.SPEAKING, phase)
        assertEndsAfterTheWords()
        assertEquals(0, leaves)
    }

    @Test fun theCommandCanComeBeforeTheConnection() {
        val museEnd = ending()
        val result = MuseEnd.run { museEnd }
        assertTrue(result.getBoolean("ends"))
        assertTrue("ask nothing" in result.getString("do").lowercase())
        // The first words take long, which must not end the call.
        now += CallFarewell.NO_REPLY_MS * 2
        events.onVoice(VoiceCallEvent.AudioLevel(0, false))
        events.tickWork(false)
        assertEquals(0, ends)
        connect()
        now += CallFarewell.NO_REPLY_MS * 2
        events.onVoice(VoiceCallEvent.AudioLevel(0, false))
        events.tickWork(false)
        assertEquals(0, ends)
        open(museEnd)
        assertEquals(listOf("closed", "mic closed", "play"), log)
        assertEndsAfterTheWords()
    }

    @Test fun firstWordsThatFailMakeANormalCall() {
        val museEnd = ending()
        MuseEnd.run { museEnd }
        connect()
        open(museEnd, reply = null)
        assertEquals(listOf("closed", "open", "ready"), log)
        assertEquals(CallPhase.LISTENING, phase)
        now += CallFarewell.NO_REPLY_MS * 2
        events.tickWork(false)
        events.onVoice(VoiceCallEvent.AudioLevel(0, false))
        assertEquals("the request is dropped", 0, ends)
        // From now on, it ends the call after the next words.
        MuseEnd.run { museEnd }
        assertEquals(1, leaves)
    }

    @Test fun firstWordsThatTheUserStopsMakeANormalCall() {
        val museEnd = ending()
        connect()
        open(museEnd) {
            MuseEnd.run { museEnd }
            opening.stop()
            awaitCancellation()
        }
        assertEquals(listOf("closed", "mic closed", "play", "mic open", "open", "ready"), log)
        now += CallFarewell.NO_REPLY_MS * 2
        events.tickWork(false)
        events.onVoice(VoiceCallEvent.AudioLevel(0, false))
        assertEquals(0, ends)
        assertEquals(0, leaves)
    }

    @Test fun firstWordsThatThePlayerCutOffMakeANormalCall() {
        val museEnd = ending()
        connect()
        // The player fails partway, or takes too long, and returns normally.
        open(museEnd, whole = false) { MuseEnd.run { museEnd } }
        assertEquals(listOf("closed", "mic closed", "play", "mic open", "open", "ready"), log)
        assertEquals(CallPhase.LISTENING, phase)
        now += CallFarewell.NO_REPLY_MS * 2
        events.tickWork(false)
        events.onVoice(VoiceCallEvent.AudioLevel(0, false))
        assertEquals("the request is dropped", 0, ends)
        assertEquals(0, leaves)
    }

    @Test fun firstWordsWithoutTheCommandMakeANormalCall() {
        val museEnd = ending()
        connect()
        open(museEnd)
        assertEquals(listOf("closed", "mic closed", "play", "mic open", "open", "ready"), log)
        // After the microphone opened, the call ends after the next words.
        MuseEnd.run { museEnd }
        assertEquals(1, leaves)
    }

    @Test fun withoutACallTheCommandFails() {
        assertEquals("no_call", runCatching { MuseEnd.run { null } }.exceptionOrNull().let { (it as CommandFailure).code })
        // Connecting, but Muse does not speak first, so nothing can end yet.
        assertEquals("no_call", runCatching { MuseEnd.run { MuseEnd(1) } }.exceptionOrNull().let { (it as CommandFailure).code })
    }

    @Test fun theEndIsRecordedAndReported() {
        assertEquals("call muse_end", CallDiagnostics.message("call", "muse_end"))
        assertEquals("${MuseEnd.COMMAND} no_call", CallDiagnostics.message(MuseEnd.COMMAND, "no_call"))
        assertEquals("ended_by_muse", CallReport.resultOf("muse_end", userSpoke = false, museSpoke = true))
        assertEquals(CallEnd.TALK, CallEnd.of("muse_end"))
        assertTrue(MuseEnd.COMMAND in requireNotNull(EchoMuseRuntime.buildDeviceDescription("test").guide))
    }

    @Test fun aRequestDoesNotReachTheNextCall() {
        var active = 1L
        var current = ending(call = 1)
        fun call() = current.takeIf { it.call == active }
        MuseEnd.run(::call)
        // The call ends before its first words, and the next one begins.
        active = 0L
        assertEquals("no_call", runCatching { MuseEnd.run(::call) }.exceptionOrNull().let { (it as CommandFailure).code })
        active = 2L
        assertNull(call())
        current = ending(call = 2)
        connect()
        open(current)
        assertEquals(listOf("closed", "mic closed", "play", "mic open", "open", "ready"), log)
        assertFalse(ends > 0)
    }
}
