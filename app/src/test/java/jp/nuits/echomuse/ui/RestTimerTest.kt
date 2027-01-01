package jp.nuits.echomuse.ui

import jp.nuits.echomuse.phone.PhoneNotice
import jp.nuits.echomuse.service.ContinuedTalk
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.MuseNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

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

    @Test fun aNoticeInNightModeDoesNotWakeEvenWhenItEnds() {
        fun rested(now: Long, st: EchoMuseUiState) = timer.rested(now, st.stirringNotices, quiet = st.quietNotices)
        fun notice(id: String) = MuseNotice(id, "Hi", LocalDateTime.of(2027, 1, 1, 23, 0))
        val night = EchoMuseUiState(nightDimEnabled = true)
        assertEquals(0, rested(1_000, night))
        val one = night.copy(notices = listOf(notice("a")))
        assertEquals("It arrives at night", 9_000, rested(10_000, one))
        assertEquals("The night ends", 19_000, rested(20_000, one.copy(nightDimEnabled = false)))
        val two = one.copy(nightDimEnabled = false, notices = listOf(notice("a"), notice("b")))
        assertEquals("One arrives by day", 0, rested(21_000, two))
        assertEquals("The night begins", 4_000, rested(25_000, two.copy(nightDimEnabled = true)))
        val held = one.copy(notices = two.notices + notice("c"), heldNotices = setOf("c"))
        assertEquals("One is held at night", 9_000, rested(30_000, held))
        assertEquals("It shows by day", 10_000, rested(31_000, held.copy(nightDimEnabled = false, heldNotices = emptySet())))
    }

    @Test fun aTalkThatGoesOnHereWakesAtNightToo() {
        val night = EchoMuseUiState(nightDimEnabled = true)
        timer.rested(1_000, night.stirringNotices, quiet = night.quietNotices)
        val talk = night.copy(talk = ContinuedTalk("Trip", "Plans", "", LocalDateTime.of(2027, 1, 1, 23, 0)))
        assertEquals(0, timer.rested(5_000, talk.stirringNotices, quiet = talk.quietNotices))
    }

    @Test fun aTouchStartsTheTimeAgain() {
        timer.rested(1_000, setOf("a"))
        assertEquals(4_000, timer.rested(5_000, setOf("a")))
        timer.restart()
        assertEquals(0, timer.rested(6_000, setOf("a")))
        assertEquals(1_000, timer.rested(7_000, setOf("a")))
    }
}
