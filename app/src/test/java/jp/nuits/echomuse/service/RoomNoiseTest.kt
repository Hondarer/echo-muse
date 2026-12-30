package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomNoiseTest {
    private val room = RoomNoise()
    private var now = 0L

    private fun hear(rms: Int, ms: Int) = repeat(ms / FRAME_MS) {
        now += FRAME_MS
        room.hear(rms, FRAME_MS, now)
    }

    @Test fun isQuietOnlyAfterHalfAMinute() {
        assertFalse(room.quiet(now))
        hear(QUIET, 29_000)
        assertFalse(room.quiet(now))
        hear(QUIET, 1_100)
        assertTrue(room.quiet(now))
        assertEquals("room quiet=true seconds=30 median=10 max=10 loud_ms=0 noises_ms=none limit=120 low=10 ongoing=false ongoing_from=23", room.describe(now))
    }

    @Test fun aVoiceCountsForHalfAMinute() {
        hear(QUIET, 40_000)
        hear(300, 1_200)
        assertFalse(room.quiet(now))
        hear(QUIET, 29_000)
        assertFalse(room.quiet(now))
        hear(QUIET, 1_100)
        assertTrue(room.quiet(now))
    }

    @Test fun shortNoisesDoNotCount() {
        hear(QUIET, 40_000)
        repeat(4) {
            hear(3_000, 480)
            assertTrue(room.quiet(now))
            hear(QUIET, 2_000)
        }
        assertEquals("room quiet=true seconds=30 median=10 max=3000 loud_ms=1920 noises_ms=480,480,480,480 limit=120 low=10 ongoing=false ongoing_from=23", room.describe(now))
        hear(3_000, 160)
        assertFalse("Too many of them do", room.quiet(now))
    }

    @Test fun aNoiseOfASecondIsShort() {
        hear(QUIET, 40_000)
        hear(300, 1_000)
        assertTrue(room.quiet(now))
        hear(300, 40)
        assertFalse(room.quiet(now))
    }

    @Test fun wordsWithShortPausesAreOneNoise() {
        hear(QUIET, 40_000)
        repeat(3) {
            hear(300, 200)
            hear(QUIET, 400)
        }
        assertFalse("Loud for 600 ms, but within 1,400 ms", room.quiet(now))
    }

    @Test fun whatWasNotHeardIsNotQuiet() {
        hear(QUIET, 40_000)
        assertFalse("The microphone has stopped", room.quiet(now + 5_000))
        now += 5_000
        hear(QUIET, 20_000)
        assertFalse(room.quiet(now))
        hear(QUIET, 11_000)
        assertTrue(room.quiet(now))
        room.forget()
        assertFalse("A call, or a muted microphone", room.quiet(now))
        assertEquals("room not_heard", room.describe(now))
    }

    @Test fun aLowSoundThatGoesOnIsNotQuiet() {
        hear(QUIET, 40_000)
        // A video that plays nearby.
        hear(26, 10_000)
        assertTrue(room.quiet(now))
        hear(26, 10_000)
        assertFalse(room.quiet(now))
        assertEquals("room quiet=false seconds=30 median=26 max=26 loud_ms=0 noises_ms=none limit=120 low=10 ongoing=true ongoing_from=23", room.describe(now))
        // Not clearly lower.
        hear(21, 60_000)
        assertFalse(room.quiet(now))
        hear(18, 20_000)
        assertTrue(room.quiet(now))
        hear(21, 60_000)
        assertTrue("Not clearly higher", room.quiet(now))
        hear(26, 20_000)
        assertFalse(room.quiet(now))
        room.forget()
        hear(QUIET, 31_000)
        assertTrue(room.quiet(now))
    }

    @Test fun theUserSetsWhereALowSoundBegins() {
        hear(26, 40_000)
        assertFalse(room.quiet(now))
        room.ongoingFrom = 27
        assertTrue("At once", room.quiet(now))
        hear(28, 20_000)
        assertFalse(room.quiet(now))
        hear(24, 40_000)
        assertFalse(room.quiet(now))
        hear(23, 40_000)
        assertTrue(room.quiet(now))
        room.ongoingFrom = 23
        assertFalse(room.quiet(now))
    }

    private companion object {
        const val FRAME_MS = 40
        const val QUIET = 10
    }
}
