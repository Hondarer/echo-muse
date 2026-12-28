package jp.nuits.echomuse.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class RestTimerTest {
    private val timer = RestTimer()

    @Test fun aNewNoticeStartsTheTimeAgain() {
        assertEquals(0, timer.rested(1_000, emptySet()))
        assertEquals(9_000, timer.rested(10_000, emptySet()))
        assertEquals(0, timer.rested(11_000, setOf("a")))
        assertEquals("It still waits", 5_000, timer.rested(16_000, setOf("a")))
        assertEquals("A second one", 0, timer.rested(17_000, setOf("a", "b")))
        assertEquals("One is closed", 3_000, timer.rested(20_000, setOf("a")))
        assertEquals(4_000, timer.rested(21_000, emptySet()))
    }

    @Test fun aTouchStartsTheTimeAgain() {
        timer.rested(1_000, setOf("a"))
        assertEquals(4_000, timer.rested(5_000, setOf("a")))
        timer.restart()
        assertEquals(0, timer.rested(6_000, setOf("a")))
        assertEquals(1_000, timer.rested(7_000, setOf("a")))
    }
}
