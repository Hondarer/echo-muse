package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CallSilenceTimer
import jp.nuits.muse.protocol.CommandFailure
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class ContinuedTalkTest {
    private val state = MutableStateFlow(EchoMuseUiState())
    private var now = LocalDateTime.of(2026, 12, 30, 9, 41)
    private val talks = ContinuedTalks(state) { now }

    private fun handOver(topic: String = "京都旅行", summary: String = "宿は 2 つに絞った", next: String? = "宿を決める") =
        talks.handOver("me", JSONObject().put("topic", topic).put("summary", summary).put("next", next))

    @Test fun theNewestTalkWaits() {
        handOver("前の話")
        assertTrue(handOver().getBoolean("ready"))
        assertEquals("京都旅行", state.value.talk?.topic)
    }

    @Test fun aTalkNeedsATopicAndASummary() {
        assertThrows(CommandFailure::class.java) { handOver(topic = " ") }
        assertThrows(CommandFailure::class.java) { handOver(summary = "") }
        assertNull(state.value.talk)
    }

    @Test fun theCardGoesOnlyWhenTheUserAnswersMuse() {
        handOver()
        talks.callStarts()
        talks.heard("weather")
        assertNotNull(state.value.talk)
        talks.begins(state.value.talk!!.id)
        // The text of the earlier line changes.
        talks.heard("weather")
        assertNotNull(state.value.talk)
        talks.heard("answer")
        assertNull(state.value.talk)
        // Muse may still need it in the call.
        assertEquals("宿は 2 つに絞った", talks.read("me").getString("summary"))
    }

    @Test fun theCardStaysIfTheCallEndsWithoutAnAnswer() {
        handOver()
        talks.callStarts()
        talks.begins(state.value.talk!!.id)
        talks.callStarts()
        talks.heard("something else")
        assertNotNull(state.value.talk)
    }

    @Test fun aTalkIsKeptForAnHourAndForItsOwner() {
        assertFalse(talks.read("me").getBoolean("found"))
        handOver(next = null)
        assertFalse(talks.read("other").getBoolean("found"))
        now = now.plusMinutes(59)
        talks.closeOld()
        assertNotNull(state.value.talk)
        now = now.plusMinutes(1)
        talks.closeOld()
        assertNull(state.value.talk)
        assertFalse(talks.read("me").getBoolean("found"))
    }

    @Test fun museBeginsWithTheTalkOnceItIsQuiet() = runBlocking {
        handOver()
        val talk = state.value.talk!!
        state.update { it.copy(callPhase = CallPhase.LISTENING) }
        var asked = 0
        val played = mutableListOf<String>()
        fun offer() = TalkOffer(
            talk, talks, state, CallSilenceTimer {},
            ask = { asked++; ReplyLine("r", "京都旅行の続きだね", done = true) },
            load = { MuseSpeech.Clip(ByteArray(1), null) },
            play = { reply, _ -> played.add(reply.id) },
        )
        offer().run()
        assertEquals(listOf("r"), played)
        assertTrue(talks.hasBegun(talk.id))
        // Read by command before the pause, so the device adds nothing.
        offer().run()
        assertEquals(1, asked)
    }

    @Test fun readingTheTalkInACallCountsAsItsBeginning() {
        handOver()
        talks.read("me")
        assertFalse(talks.hasBegun(state.value.talk!!.id))
        state.update { it.copy(callPhase = CallPhase.THINKING) }
        talks.read("me")
        assertTrue(talks.hasBegun(state.value.talk!!.id))
    }
}
