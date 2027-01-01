package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Test

class UserSpeechEventsTest {
    private val lines = mutableListOf<String>()
    private val heard = mutableListOf<UserSpeech>()
    private val events = UserSpeechEvents(lines::add, heard::add)

    @Test fun passesOnAnUtteranceButNeverRecordsItsText() {
        events.onSpeechStarted("a")
        events.onTranscriptDelta("a", "secret")
        events.onTranscriptDelta("a", " words")
        events.onSpeechStopped("a")
        events.onTranscriptDone("a", "secret words")
        assertEquals(
            listOf(
                UserSpeech.Started("a"), UserSpeech.Words("a", "secret"), UserSpeech.Words("a", " words"),
                UserSpeech.Stopped("a"), UserSpeech.Text("a", "secret words"),
            ),
            heard,
        )
        assertEquals(listOf("user starts", "user words", "user stops", "user text length=12"), lines)
    }
}
