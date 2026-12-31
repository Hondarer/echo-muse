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

    @Test
    fun theTimeBeginsWithTheTalkAndGoesOnUntilAnotherCall() {
        val ringing = PhoneCall(PhoneCall.Stage.RINGING, "1")
        assertNull(PhoneCall.since(null, ringing, 5))
        val talking = ringing.copy(stage = PhoneCall.Stage.ACTIVE).let { it.copy(since = PhoneCall.since(ringing, it, 7)) }
        assertEquals(7L, talking.since)
        assertEquals(7L, PhoneCall.since(talking, talking.copy(soundHere = true, since = null), 9))
        assertEquals(9L, PhoneCall.since(talking, PhoneCall(PhoneCall.Stage.ACTIVE, "2"), 9))
        assertEquals(PhoneEnded("", "1", 13), PhoneEnded.of(talking, 20))
        assertNull("nobody took it", PhoneEnded.of(ringing, 20))
        assertNull(PhoneEnded.of(null, 20))
    }

    @Test
    fun theLogHoldsNothingAboutTheCaller() {
        assertFalse("090" in PhoneEnded("山田", "090-1234-5678", 1).toString())
        assertFalse("公表" in CallerCheck(verdict = "○○の番号として公表").toString())
    }
}
