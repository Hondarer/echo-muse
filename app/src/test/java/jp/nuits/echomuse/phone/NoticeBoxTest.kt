package jp.nuits.echomuse.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

class NoticeBoxTest {
    private var now = Instant.parse("2026-12-30T06:00:00Z")
    private val box = NoticeBox { now }
    private val uids get() = box.notices.map { it.notice.uid }

    private fun add(uid: Int, app: String = "a", ringing: Boolean = false) = box.add(PhoneNotice(uid, "App", "Aoi", "Hi", ringing, app))

    @Test fun keepsTheNewestFirstForADay() {
        add(1)
        now += Duration.ofHours(23)
        add(2)
        assertEquals(listOf(2, 1), uids)
        now += Duration.ofHours(1)
        assertEquals(listOf(2), uids)
    }

    @Test fun keepsOnlySoMany() {
        for (uid in 1..NoticeBox.MAX + 5) add(uid)
        assertEquals((NoticeBox.MAX + 5 downTo 6).toList(), uids)
    }

    @Test fun leavesOutCallsAndWhatTheUserDoesNotWant() {
        add(1, ringing = true)
        add(2, "a")
        add(3, "b")
        box.forget("a")
        assertEquals(listOf(3), uids)
        box.clear()
        assertTrue(uids.isEmpty())
    }

    @Test fun doesNotPrintWhatIsPrivate() {
        add(1)
        assertFalse("Aoi" in box.notices.toString())
    }
}
