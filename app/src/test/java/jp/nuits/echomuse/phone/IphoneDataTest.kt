package jp.nuits.echomuse.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class IphoneDataTest {
    private fun message(handle: Int, at: Long = handle.toLong()) = PhoneMessage("$handle", "Aoi", "Hi $handle", Instant.ofEpochSecond(at))

    @Test fun keepsTheNewestFirstAndEachOnce() {
        val box = MessageBox()
        for (n in listOf(2, 1, 3, 2)) box.add(message(n))
        assertEquals(listOf("3", "2", "1"), box.messages.map { it.handle })
    }

    @Test fun keepsOnlySoMany() {
        val box = MessageBox()
        for (n in 1..MessageBox.MAX + 5) box.add(message(n))
        assertEquals(MessageBox.MAX, box.messages.size)
        assertEquals("${MessageBox.MAX + 5}", box.messages.first().handle)
        box.clear()
        assertTrue(box.messages.isEmpty())
    }

    @Test fun knowsTheKindsOfCalls() {
        assertEquals(listOf(PastCall.Kind.INCOMING, PastCall.Kind.OUTGOING, PastCall.Kind.MISSED, PastCall.Kind.MISSED), (1..3).plus(5).map(PastCall::kindOf))
    }

    @Test fun doesNotPrintWhatIsPrivate() {
        assertFalse("Aoi" in message(1).toString())
        assertFalse("Aoi" in PastCall("Aoi", "090", PastCall.Kind.MISSED, Instant.EPOCH).toString())
    }
}
