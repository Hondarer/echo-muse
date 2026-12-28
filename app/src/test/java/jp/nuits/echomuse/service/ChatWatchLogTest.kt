package jp.nuits.echomuse.service

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime

class ChatWatchLogTest {
    @get:Rule val folder = TemporaryFolder()
    private var now = LocalDateTime.of(2026, 12, 28, 13, 0)
    private val file by lazy { File(folder.root, ChatWatchLog.FILE) }
    private fun newLog() = ChatWatchLog({ file }, clock = { now })
    private val log by lazy { newLog() }
    private val chat by lazy { log.Subscription("main", null) }

    private fun feed(name: String, payload: String) =
        chat.feed(JSONObject().put("type", "event").put("event", name).put("payload", JSONObject(payload)))

    private fun messages() = log.snapshot().filter { " user " in it.substringBefore("chat=") || " reply " in it }

    @Test fun aReminderIsRecordedWithTheTimeSinceTheUserSpoke() {
        feed("message.user", """{"message_id":"u1","session_id":"s","display_text":"remind me"}""")
        now = now.plusSeconds(4)
        feed("message.assistant", """{"message_id":"a1","session_id":"s","content":"Sure","reply_to_message_id":"u1"}""")
        now = now.plusSeconds(180)
        feed("message.assistant", """{"message_id":"a2","session_id":"s","content":"Tea time","source":"reminder"}""")
        assertEquals(
            listOf(
                "2026-12-28T13:00 chat.watch user main chat=c1 call=no open=0s",
                "2026-12-28T13:00:04 chat.watch reply done main chat=c1 call=no open=4s user=4s parent=user text=yes",
                "2026-12-28T13:03:04 chat.watch reply done main chat=c1 call=no open=184s user=184s parent=none text=yes source=reminder",
            ),
            messages(),
        )
    }

    @Test fun aStreamedReplyGivesOneStartAndOneEnd() {
        feed("delta.message_start", """{"message_id":"a"}""")
        feed("delta.text_append", """{"message_id":"a","text":"Hel"}""")
        feed("delta.text_append", """{"message_id":"a","text":"lo"}""")
        feed("delta.message_done", """{"message_id":"a"}""")
        feed("message.assistant", """{"message_id":"a","content":"Hello"}""")
        assertEquals(1, messages().count { "reply start" in it })
        assertEquals(1, messages().count { "reply done" in it })
    }

    @Test fun textAndIdsAreNeverRecorded() {
        feed("message.user", """{"message_id":"id-secret","session_id":"chat-secret","display_text":"text-secret","source":"My Secret"}""")
        feed("message.assistant", """{"message_id":"id-secret2","content":"text-secret","extra":{"name secret":["secret"]}}""")
        assertTrue(log.snapshot().isNotEmpty())
        assertFalse(file.readText().contains("secret", ignoreCase = true))
    }

    @Test fun theRecordSurvivesARestartAndStaysSmall() {
        log.add("connection open")
        assertTrue(newLog().snapshot().single().endsWith("chat.watch connection open"))
        repeat(ChatWatchLog.MAX_LINES + 5) { log.add("n$it") }
        assertEquals(ChatWatchLog.MAX_LINES, newLog().snapshot().size)
    }
}
