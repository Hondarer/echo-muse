package jp.nuits.echomuse.ui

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
}
