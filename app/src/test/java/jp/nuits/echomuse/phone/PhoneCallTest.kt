package jp.nuits.echomuse.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneCallTest {
    @Test
    fun theCallThatGoesOnIsShown() {
        assertNull(PhoneCall.chosen(emptyList()))
        assertNull(PhoneCall.chosen(listOf(7)))
        assertEquals(0 to PhoneCall.Stage.RINGING, PhoneCall.chosen(listOf(4)))
        assertEquals(1 to PhoneCall.Stage.DIALING, PhoneCall.chosen(listOf(7, 3)))
        assertEquals(1 to PhoneCall.Stage.ACTIVE, PhoneCall.chosen(listOf(4, 0)))
    }

    @Test
    fun nobodyTalksBeforeTheAnswer() {
        val ringing = PhoneCall(PhoneCall.Stage.RINGING, soundHere = true)
        assertFalse(PhoneCall.talksHere(null))
        assertFalse(PhoneCall.talksHere(ringing))
        assertTrue(PhoneCall.talksHere(ringing.copy(stage = PhoneCall.Stage.DIALING)))
        assertTrue(PhoneCall.talksHere(ringing.copy(stage = PhoneCall.Stage.ACTIVE)))
        assertFalse(PhoneCall.talksHere(PhoneCall(PhoneCall.Stage.ACTIVE)))
    }

    @Test
    fun theLogHoldsNoNameOrNumber() {
        val text = PhoneCall(PhoneCall.Stage.ACTIVE, "090-1234-5678", "山田").toString()
        assertFalse("090" in text)
        assertFalse("山田" in text)
    }
}
