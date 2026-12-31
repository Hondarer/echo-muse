package jp.nuits.echomuse.ui

import jp.nuits.echomuse.phone.PhoneNotice
import jp.nuits.echomuse.service.EchoMuseUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test fun theTimeStartsAtTheEndOfASound() {
        assertEquals(0, timer.rested(1_000, emptySet()))
        assertEquals(9_000, timer.rested(10_000, emptySet()))
        assertEquals(0, timer.rested(11_000, emptySet(), astir = true))
        assertEquals("It goes on", 0, timer.rested(60_000, emptySet(), astir = true))
        assertEquals(1_000, timer.rested(61_000, emptySet()))
        assertEquals(5_000, timer.rested(65_000, emptySet()))
    }

    @Test fun newsCountsOnlyWhereItIsVisible() {
        val news = EchoMuseUiState(cardArrived = true)
        assertTrue(news.showsNews)
        assertFalse(news.copy(nightDimEnabled = true).showsNews)
        assertTrue(news.copy(nightDimEnabled = true, cardAtNight = true).showsNews)
        assertFalse("One of the usual cards", EchoMuseUiState(cardAtNight = true).showsNews)
    }

    @Test fun aNotificationOfTheIphoneWakesOnlyByDay() {
        val shown = EchoMuseUiState(iphoneNotice = PhoneNotice(1, "Chat", "Aoi", "Hi"))
        assertTrue(shown.iphoneStirs)
        assertFalse(shown.copy(nightDimEnabled = true).iphoneStirs)
        assertFalse(EchoMuseUiState().iphoneStirs)
    }

    @Test fun aTouchStartsTheTimeAgain() {
        timer.rested(1_000, setOf("a"))
        assertEquals(4_000, timer.rested(5_000, setOf("a")))
        timer.restart()
        assertEquals(0, timer.rested(6_000, setOf("a")))
        assertEquals(1_000, timer.rested(7_000, setOf("a")))
    }
}
