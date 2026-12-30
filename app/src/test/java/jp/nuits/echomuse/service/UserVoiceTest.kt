package jp.nuits.echomuse.service

import org.junit.Assert.*
import org.junit.Test

class UserVoiceTest {
    private val voice = UserVoice()
    private var now = 0L

    /** Returns after how many ms the user was heard, or null. */
    private fun hear(rms: Int, ms: Int, music: Boolean = false): Int? {
        var heard: Int? = null
        for (at in 40..ms step 40) {
            now += 40
            if (voice.hear(rms, now, music) && heard == null) heard = at
        }
        return heard
    }

    @Test fun quietSpeechIsHeardSoon() {
        assertNull(hear(50, 3_000))
        assertEquals(280, hear(160, 1_000))
        assertNull("only once", hear(160, 1_000))
    }

    @Test fun theWakeWordAtTheStartIsNotSpeech() {
        voice.opens()
        assertNull(hear(900, 800))
        assertNull(hear(40, 1_000))
        assertEquals(280, hear(200, 1_000))
    }

    @Test fun whoGoesOnAfterTheWakeWordIsHeard() {
        voice.opens()
        assertEquals(1_280, hear(300, 2_000))
    }

    @Test fun aKnockIsNotSpeech() {
        repeat(5) {
            assertNull(hear(2_000, 200))
            assertNull(hear(40, 400))
        }
    }

    @Test fun textThatDoesNotComeIsGivenUp() {
        hear(200, 1_000)
        hear(40, 3_960)
        assertFalse(voice.overdue(now, works = false))
        hear(40, 40)
        assertTrue(voice.overdue(now, works = false))
        assertFalse(voice.overdue(now, works = true))
        now += 4_000
        assertTrue("also without levels", voice.overdue(now, works = true))
        voice.giveUp()
        assertFalse(voice.overdue(now, works = true))
        assertNotNull("the user can try again", hear(200, 1_000))
    }

    @Test fun aLongSentenceIsNotGivenUp() {
        repeat(15) {
            hear(200, 1_200)
            hear(60, 500)
            assertFalse(voice.overdue(now, works = false))
        }
    }

    @Test fun lastingNoiseIsNotShownAgain() {
        assertNotNull(hear(300, 31_000))
        assertTrue(voice.overdue(now, works = false))
        voice.giveUp()
        assertNull(hear(300, 20_000))
        assertNotNull("a voice above it is", hear(900, 1_000))
    }

    @Test fun musicIsNotSpeech() {
        assertNull(hear(300, 20_000, music = true))
        assertNotNull(hear(900, 1_000, music = true))
    }

    @Test fun suppressedNoiseNeedsAPause() {
        hear(300, 1_000)
        voice.giveUp()
        assertNull(hear(300, 3_000))
        hear(40, 400)
        assertNotNull(hear(300, 1_000))
    }

    @Test fun afterTheTextTheUserCanGoOn() {
        hear(200, 1_000)
        voice.understood()
        assertEquals(280, hear(200, 1_000))
    }
}
