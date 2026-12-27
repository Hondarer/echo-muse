package jp.nuits.echomuse.service

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPicturesTest {
    private fun event(name: String, payload: String) =
        JSONObject().put("type", "event").put("event", name).put("payload", JSONObject(payload))

    private fun presentation(data: String) = event("delta.presentation", """{"message_id":"m1","data":$data}""")

    @Test fun findsImagesInPresentations() {
        val path = "workspace/your_files/cat.png"
        for (data in listOf(
            """{"images":[{"mime":"image/png","path":"sandbox://$path"}]}""",
            """{"image":{"path":"sandbox:/$path","url":"https://example.com/x"}}""",
            """{"images":[{"mime":"image/png","url":"https://example.com/x","variants":{"large":{"path":"sandbox://$path"}}}]}""",
            """{"files":[{"path":"$path"}]}""",
        )) assertEquals(data, path, ChatPicture.find(presentation(data))?.path)
        assertEquals("workspace/a", ChatPicture.find(presentation("""{"images":[{"path":"sandbox://workspace/a"}]}"""))?.path)
    }

    @Test fun findsImageLinksInTheMessageText() {
        val message = event("message.assistant", """{"message_id":"assistant-msg-m1","display_text":"Here: ![cat](sandbox://workspace/cat.jpg)"}""")
        assertEquals("workspace/cat.jpg", ChatPicture.find(message)?.path)
        assertEquals(
            ChatPicture.find(presentation("""{"image":{"path":"sandbox://workspace/cat.jpg"}}"""))?.key,
            ChatPicture.find(message)?.key,
        )
    }

    @Test fun ignoresOtherMediaWebAddressesAndUserMessages() {
        for (data in listOf(
            """{"videos":[{"mime":"video/mp4","path":"sandbox://workspace/a.mp4","image":"sandbox://workspace/a.png"}]}""",
            """{"audio":{"mime":"audio/mpeg","path":"sandbox://workspace/a.mp3"}}""",
            """{"images":[{"mime":"image/png","path":"https://example.com/a.png"}]}""",
            """{"file":{"path":"sandbox://workspace/a.txt"}}""",
        )) assertNull(data, ChatPicture.find(presentation(data)))
        assertNull(ChatPicture.find(event("message.user", """{"images":[{"path":"sandbox://workspace/a.png"}]}""")))
        assertNull(ChatPicture.find(event("message.assistant", """{"role":"user","images":[{"path":"sandbox://workspace/a.png"}]}""")))
    }

    @Test fun theSameFileInAnotherMessageIsNew() {
        val again = event("delta.presentation", """{"message_id":"m2","image":{"path":"sandbox://workspace/a.png"}}""")
        assertNotEquals(ChatPicture.find(presentation("""{"image":{"path":"sandbox://workspace/a.png"}}"""))?.key, ChatPicture.find(again)?.key)
    }

    @Test fun diagnosticsContainOnlyKnownNamesAndStatusCodes() {
        val unread = presentation("""{"images":[{"secret name":"private","mime":"image/png","url":"https://example.com/private"}]}""")
        val keys = ChatPicture.knownKeys(unread).joinToString(",")
        assertEquals("data,images,mime,url", keys)
        assertEquals("chat.picture unread $keys", CallDiagnostics.message("chat.picture", "unread $keys"))
        assertEquals("chat.picture http_403", CallDiagnostics.message("chat.picture", "http_403"))
        assertEquals("chat.picture other", CallDiagnostics.message("chat.picture", "http_403 /private"))
        assertEquals("chat.picture other", CallDiagnostics.message("chat.picture", "unread https://example.com"))
    }

    @Test fun workKeepsTheCallOnlyWhileMuseIsWorking() {
        val work = ChatWork()
        assertFalse(work.hold(false))
        assertTrue(work.hold(true))
        work.feed(event("agent.status", """{"activity_code":"generating"}"""))
        assertTrue(work.hold(false))
        for (activity in listOf("listening", "idle", "")) {
            work.feed(event("agent.status", """{"activity_code":"$activity"}"""))
            assertFalse(activity, work.hold(false))
        }
        work.feed(event("task.status", """{"task_id":"t","status":"running"}"""))
        assertTrue(work.hold(false))
        work.feed(event("task.status", """{"task_id":"t","status":"completed"}"""))
        assertFalse(work.hold(false))
    }

    @Test fun holdingTheCallHasATotalLimit() {
        val work = ChatWork()
        work.feed(event("agent.status", """{"activity_code":"working"}"""))
        repeat((ChatWork.MAX_HOLD_MS / ChatWork.TICK_MS).toInt()) { assertTrue(work.hold(false)) }
        assertTrue(work.exhausted)
        work.feed(event("agent.status", """{"activity_code":"idle"}"""))
        work.feed(event("agent.status", """{"activity_code":"working"}"""))
        assertFalse(work.hold(true))
    }
}
