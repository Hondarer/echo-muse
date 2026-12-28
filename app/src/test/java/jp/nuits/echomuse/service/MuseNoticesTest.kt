package jp.nuits.echomuse.service

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class MuseNoticesTest {
    private var now = LocalDateTime.of(2026, 12, 28, 13, 0)
    private val notices = MuseNotices { now }
    private val chat = notices.Subscription(null)

    private fun MuseNotices.Subscription.send(name: String, payload: String) =
        feed(JSONObject().put("type", "event").put("event", name).put("payload", JSONObject(payload)))

    private val phone = """"chat_context":{"device_id":"phone","chat_kind":"dm"}"""
    private val nobody = """"chat_context":{"chat_kind":"dm"}"""

    /** The order of events that the device recorded for a reminder. */
    private fun MuseNotices.Subscription.reminder(id: String, text: String = "お茶の時間です"): MuseNotice? {
        assertNull(send("delta.message_start", """{"message_id":"$id",$nobody,"reply_to_message_id":"x"}"""))
        assertNull(send("delta.text_append", """{"message_id":"$id","text":"お茶"}"""))
        return send("delta.message_done", """{"message_id":"$id",$nobody,"display_text":"$text"}""")
    }

    @Test fun aReminderIsANoticeOnce() {
        assertEquals(MuseNotice("assistant-msg-r", "お茶の時間です", now), chat.reminder("assistant-msg-r"))
        assertNull(chat.send("message.assistant", """{"message_id":"assistant-msg-r",$nobody,"content":"お茶の時間です"}"""))
        assertNull(notices.Subscription(null).reminder("assistant-msg-r"))
    }

    @Test fun repliesAreNotNotices() {
        chat.send("message.user", """{"message_id":"u","reply_to_message_id":"v",$phone,"display_text":"5 分後に"}""")
        assertNull(chat.send("message.assistant", """{"message_id":"a",$phone,"content":"了解"}"""))
        assertNull(chat.send("message.assistant", """{"message_id":"b",$nobody,"reply_to_message_id":"v","content":"了解"}"""))
        assertNull(chat.send("message.assistant", """{"message_id":"c","content":"印のない返事"}"""))
        assertNotNull(chat.reminder("r"))
    }

    @Test fun anAnswerToAnUnnamedDeviceIsNotTakenForAReminder() {
        chat.send("message.user", """{"message_id":"u",$nobody,"display_text":"天気は?"}""")
        assertNull(chat.reminder("a"))
        now = now.plusMinutes(11)
        assertNotNull(chat.reminder("r"))
    }

    @Test fun otherChatsAreIgnoredInTheMainChat() {
        assertNull(chat.send("message.assistant", """{"message_id":"a",$nobody,"is_thread":true,"content":"別の話"}"""))
    }

    @Test fun marksAreRemovedFromTheText() {
        assertEquals("予定\n会議は 10 時です。資料", MuseNotices.plain("## 予定\n**会議**は `10 時`です。[資料](https://example.com)![](x.png)"))
    }

    private fun card(id: String, path: String, context: String = "") =
        """{"message_id":"$id"$context,"kind":"image","data":{"image":{"path":"$path"}}}"""

    @Test fun picturesBelongToTheNotice() {
        assertNull(chat.send("delta.presentation", card("p", "workspace/a.png", ",$nobody")))
        val first = checkNotNull(chat.reminder("p"))
        assertEquals(listOf("workspace/a.png"), first.pictures.map { it.address })
        val more = checkNotNull(chat.send("delta.presentation", card("p", "workspace/b.png")))
        assertEquals("p" to 2, more.id to more.pictures.size)
        assertNull(chat.send("delta.presentation", card("p", "workspace/b.png")))
    }

    @Test fun aPictureInAMessageOfItsOwnJoinsTheTextBeforeIt() {
        chat.reminder("t")
        val joined = checkNotNull(chat.send("message.assistant",
            """{"message_id":"q",$nobody,"content":"","presentations":[{"kind":"image","data":{"image":{"path":"a.png"}}}]}"""))
        assertEquals("t" to "a.png", joined.id to joined.pictures.single().address)
        now = now.plusMinutes(5)
        val alone = checkNotNull(chat.send("message.assistant",
            """{"message_id":"r",$nobody,"content":"![](sandbox:/workspace/b.png)"}"""))
        assertEquals("r" to "", alone.id to alone.text)
    }

    /** The device recorded these fields in this order. Which IDs the card has in common with the text is not known. */
    @Test fun aCardThatArrivesBeforeTheEndOfTheTextJoinsIt() {
        for ((i, ids) in listOf(""""message_id":"r0"""", """"message_id":"c1"""", """"message_id":"c2","host_message_id":"r2"""").withIndex()) {
            assertNull(chat.send("delta.message_start", """{"message_id":"r$i",$nobody}"""))
            assertNull(chat.send("delta.presentation",
                """{$ids,$nobody,"kind":"x","data":{"fallback_text":"","images":[{}]},"image_path":"/workspace/$i.png"}"""))
            val notice = checkNotNull(chat.send("delta.message_done", """{"message_id":"r$i",$nobody,"display_text":"描いたよ","presentations":[]}"""))
            assertEquals("r$i" to "/workspace/$i.png", notice.id to notice.pictures.single().address)
        }
        assertEquals(0, checkNotNull(chat.reminder("next")).pictures.size)
    }

    @Test fun picturesHaveTheOrderOfTheChat() {
        for (id in listOf("r", "c")) {
            val chat = MuseNotices { now }.Subscription(null)
            assertNull(chat.send("delta.message_start", """{"message_id":"r",$nobody}"""))
            assertNull(chat.send("delta.presentation", card(id, "last.png", ",$nobody")))
            val notice = checkNotNull(chat.send("delta.message_done",
                """{"message_id":"r",$nobody,"display_text":"[1](https://example.com/1.jpg) ![2](2.png)"}"""))
            assertEquals(id, listOf("https://example.com/1.jpg", "2.png", "last.png"), notice.pictures.map { it.address })
        }
    }

    @Test fun picturesInOtherFormsAreFound() {
        chat.reminder("t")
        assertEquals("a.png", checkNotNull(chat.send("delta.presentation", card("", "a.png"))).pictures.single().address)
        val image = checkNotNull(chat.send("delta.message_done",
            """{"message_id":"m",$nobody,"display_text":"描いたよ ![絵](/workspace/b c.png)![絵](workspace/d.png)"}"""))
        assertEquals("描いたよ" to "workspace/d.png", image.text to image.pictures.single().address)
        val file = checkNotNull(chat.send("delta.message_done",
            """{"message_id":"n",$nobody,"display_text":"どうぞ","attachments":[{"mime_type":"image/png","path":"workspace/e"}]}"""))
        assertEquals("workspace/e", file.pictures.single().address)
    }

    @Test fun picturesOfAnswersAreNotNotices() {
        chat.reminder("t")
        chat.send("message.user", """{"message_id":"u",$phone,"display_text":"写真を見せて"}""")
        assertNull(chat.send("delta.presentation", card("a", "a.png")))
        assertNull(chat.send("message.assistant", """{"message_id":"a",$phone,"content":"どうぞ"}"""))
        assertNull(chat.send("delta.presentation", card("b", "b.png", ",$phone")))
    }
}
