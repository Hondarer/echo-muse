package jp.nuits.echomuse.phone

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeRouterTest {
    private val asked = mutableListOf<ByteArray>()
    private val steps = mutableListOf<() -> Unit>()
    private val shown = mutableListOf<PhoneNotice>()
    private val gone = mutableListOf<Int>()
    private val router = NoticeRouter({ asked += it }, { _, step -> steps += step }, { shown += it }, { gone += it })

    private fun arrives(uid: Int, category: Int = 4, flags: Int = 0) = router.onEvent(Ancs.Event(Ancs.EVENT_ADDED, flags, category, uid))
    private fun leaves(uid: Int) = router.onEvent(Ancs.Event(Ancs.EVENT_REMOVED, 0, 4, uid))
    private fun says(uid: Int, title: String = "Aoi", message: String = "Hi") = router.onReply(Ancs.Attributes(uid, "chat", title, message))

    @Test fun showsANewNoticeWithTheNameOfItsApp() {
        arrives(1)
        assertArrayEquals(Ancs.askAttributes(1), asked[0])
        says(1, message = "Hi\nthere")
        assertTrue(shown.isEmpty())
        router.onReply(Ancs.AppName("chat", "Chat"))
        assertEquals(listOf(PhoneNotice(1, "Chat", "Aoi", "Hi there", app = "chat")), shown)
        arrives(2); says(2)
        assertEquals("the name is asked for once", 3, asked.size)
        assertEquals("Chat", shown[1].appName)
    }

    @Test fun showsItWithoutTheNameWhenThatDoesNotCome() {
        arrives(1); says(1)
        steps.single()()
        assertEquals("", shown.single().appName)
    }

    @Test fun aLongerTextStaysLonger() {
        fun ms(length: Int) = PhoneNotice(1, "Chat", "", "a".repeat(length)).readingMs
        assertEquals(listOf(10_000L, 10_000L, 14_000L, 20_000L), listOf(0, 40, 80, 500).map(::ms))
    }

    @Test fun ignoresOldSilentAndUnaskedOnes() {
        arrives(1, flags = Ancs.FLAG_PRE_EXISTING)
        arrives(2, flags = Ancs.FLAG_SILENT)
        says(3)
        assertTrue(asked.isEmpty() && shown.isEmpty())
        assertEquals("2 added, of these 1 silent and 1 from before", router.counts)
    }

    @Test fun oneRemovedBeforeTheAnswerIsNotShown() {
        arrives(1); leaves(1); says(1)
        arrives(2); says(2); leaves(2)
        router.onReply(Ancs.AppName("chat", "Chat"))
        assertTrue(shown.isEmpty())
        assertEquals(listOf(1, 2), gone)
    }

    @Test fun aRingingCallComesAtOnce() {
        arrives(1, category = Ancs.CATEGORY_INCOMING_CALL)
        says(1, title = "Aoi", message = "Incoming call")
        assertEquals(PhoneNotice(1, "", "Aoi", "", ringing = true), shown.single())
    }

    @Test fun afterAResetOldStepsDoNothing() {
        arrives(1); says(1)
        router.reset()
        steps.single()()
        assertTrue(shown.isEmpty())
    }

    @Test fun aNoticeDoesNotPrintItsText() {
        assertFalse("Aoi" in PhoneNotice(1, "Chat", "Aoi", "Hi").toString())
    }
}
