package jp.nuits.echomuse.service

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallNoteTest {
    private val talked = EchoMuseUiState(
        callPhase = CallPhase.LISTENING, callTalkSince = 1L, transcriptUserParts = listOf(0 until 3), pinnedNotice = "old",
    )

    private fun write(state: EchoMuseUiState, text: String): EchoMuseUiState {
        val flow = MutableStateFlow(state)
        DeviceCommandHandler(flow, { null }, { null }, {})
            .executeDeviceCommand("echo_muse.display.card", JSONObject().put("text", text))
        return flow.value
    }

    @Test fun aNoteOfThisCallStays() {
        val state = write(talked, "7:00 reminder")
        assertTrue(state.noteWrittenInCall)
        assertEquals("7:00 reminder", state.noteAfterCall(CallEnd.TALK))
    }

    @Test fun anOlderNoteGoesWhenThereIsNothingToNote() {
        assertEquals("", talked.noteAfterCall(CallEnd.TALK))
        assertEquals("", talked.noteAfterCall(CallEnd.TIMEOUT))
    }

    @Test fun theButtonRemovesAnyNote() {
        assertEquals("", talked.noteAfterCall(CallEnd.BUTTON))
        assertEquals("", write(talked, "new").noteAfterCall(CallEnd.BUTTON))
    }

    @Test fun withoutAConversationTheNoteStays() {
        assertEquals("old", talked.copy(transcriptUserParts = emptyList()).noteAfterCall(CallEnd.TALK))
        assertEquals("old", talked.copy(callTalkSince = null).noteAfterCall(CallEnd.BUTTON))
    }

    @Test fun aFailedCallKeepsTheNote() {
        assertEquals("old", talked.noteAfterCall(CallEnd.BROKEN))
    }

    @Test fun aNoteFromTheChatDoesNotCountForACall() {
        assertFalse(write(talked.copy(callPhase = CallPhase.IDLE), "from the chat").noteWrittenInCall)
    }

    @Test fun tellsHowACallEnded() {
        assertEquals(CallEnd.BUTTON, CallEnd.of("user_hangup"))
        assertEquals(CallEnd.BUTTON, CallEnd.of("back_button"))
        assertEquals(CallEnd.TALK, CallEnd.of("farewell"))
        assertEquals(CallEnd.TALK, CallEnd.of("muse_end"))
        assertEquals(CallEnd.BROKEN, CallEnd.of("input_overflow"))
        for (reason in listOf("idle_timeout", "overall_timeout")) assertEquals(CallEnd.TIMEOUT, CallEnd.ofFinished(reason))
        for (reason in listOf("remote_end", "remote_stop", "farewell")) assertEquals(CallEnd.TALK, CallEnd.ofFinished(reason))
        assertEquals(listOf(CallEnd.BUTTON, CallEnd.TIMEOUT), CallEnd.entries.filter { it.keepsCard })
    }
}
