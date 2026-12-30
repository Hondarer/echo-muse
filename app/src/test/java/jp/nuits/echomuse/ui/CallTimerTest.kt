package jp.nuits.echomuse.ui

import jp.nuits.echomuse.service.CallLimit
import org.junit.Assert.assertEquals
import org.junit.Test

class CallTimerTest {
    private fun color(minutes: Int, seconds: Int) = CallTimer.color((minutes * 60 + seconds) * 1000L, 15 * 60_000L)

    @Test fun colorChangesShortlyBeforeTheLongestCallEnds() {
        assertEquals(CallTimer.NORMAL, color(0, 0))
        assertEquals(CallTimer.NORMAL, color(13, 29))
        assertEquals(CallTimer.LATE, color(13, 30))
        assertEquals(CallTimer.LATE, color(14, 14))
        assertEquals(CallTimer.LAST, color(14, 15))
        assertEquals(CallTimer.LAST, color(15, 0))
    }

    @Test fun colorFollowsTheChosenLimit() {
        assertEquals(CallTimer.NORMAL, CallTimer.color(53 * 60_000L, 60 * 60_000L))
        assertEquals(CallTimer.LATE, CallTimer.color(54 * 60_000L, 60 * 60_000L))
        assertEquals(CallTimer.LAST, CallTimer.color(285_000L, 5 * 60_000L))
    }

    @Test fun textHasTheLimit() {
        assertEquals("0:07 / 5:00", CallTimer.text(7_000L, 5 * 60_000L))
        assertEquals("12:34 / 15:00", CallTimer.text(754_000L, 15 * 60_000L))
    }

    @Test fun onlyTheChoicesAreValid() {
        for (minutes in CallLimit.CHOICES) assertEquals(minutes, CallLimit.of(minutes))
        for (minutes in listOf(-1, 0, 14, 61)) assertEquals(CallLimit.DEFAULT, CallLimit.of(minutes))
    }
}
