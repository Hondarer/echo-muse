package jp.nuits.echomuse.service

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class UserSpeechEventsTest {
    private val lines = mutableListOf<String>()
    private val heard = mutableListOf<UserSpeech>()
    private val events = UserSpeechEvents(lines::add, heard::add)
    private val text = "conversation.item.input_audio_transcription"

    private fun feed(type: String, vararg fields: Pair<String, Any>) =
        events.feed(JSONObject(mapOf("type" to type, *fields)))

    @Test fun readsAnUtteranceInTheOrderOfTheServer() {
        feed("input_audio_buffer.speech_started", "item_id" to "a", "audio_start_ms" to 2_700)
        feed("$text.delta", "item_id" to "a", "delta" to "secret")
        feed("$text.delta", "item_id" to "a", "delta" to " words")
        feed("input_audio_buffer.speech_stopped", "item_id" to "a")
        feed("$text.completed", "item_id" to "a", "transcript" to "secret words")
        assertEquals(
            listOf(
                UserSpeech.Started("a", opening = false), UserSpeech.Words("a", "secret"), UserSpeech.Words("a", " words"),
                UserSpeech.Stopped("a"), UserSpeech.Text("a", "secret words"),
            ),
            heard,
        )
        assertEquals(listOf("user starts", "user words", "user stops", "user text length=12"), lines)
    }

    @Test fun knowsWhatBeganWithTheCall() {
        feed("input_audio_buffer.speech_started", "item_id" to "a", "audio_start_ms" to 300)
        feed("input_audio_buffer.speech_started", "item_id" to "b")
        assertEquals(listOf(UserSpeech.Started("a", opening = true), UserSpeech.Started("b", opening = false)), heard)
    }

    @Test fun nothingUnderstoodIsAnEmptyText() {
        feed("$text.failed", "item_id" to "a")
        feed("$text.completed", "item_id" to "b")
        assertEquals(listOf(UserSpeech.Text("a", ""), UserSpeech.Text("b", "")), heard)
    }

    @Test fun leavesOutOtherEvents() {
        feed("response.output_audio_transcript.delta", "item_id" to "a", "delta" to "x")
        feed("$text.delta", "delta" to "x")
        feed("$text.delta", "item_id" to "a", "delta" to 5)
        assertTrue(heard.isEmpty() && lines.isEmpty())
    }
}
