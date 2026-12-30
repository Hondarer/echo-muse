// From https://github.com/muserooms/android (MIT License), see THIRD_PARTY_NOTICES.md.
package jp.nuits.echomuse.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayRoomTest {
    @Test
    fun growsOnlyWhenTheSoundBreaksOffAndNotForever() {
        val room = PlayRoom(step = 768, first = 1_536, most = 3_000, settle = 0)
        assertEquals(1_536, room.frames)
        assertFalse(room.follow(0, 0))
        assertTrue(room.follow(1, 0))
        assertFalse(room.follow(1, 0))
        assertEquals(2_304, room.frames)
        assertTrue(room.follow(4, 0))
        assertEquals(3_000, room.frames)
        assertTrue(room.follow(5, 0))
        assertEquals(3_000, room.frames)
    }

    @Test
    fun anUnevenStartDoesNotCount() {
        val room = PlayRoom(step = 768, first = 1_536, most = 3_000, settle = 2)
        assertTrue(room.follow(1, 0))
        assertFalse(room.follow(1, 0))
        assertEquals(1_536, room.frames)
        assertTrue(room.follow(2, 0))
        assertEquals(2_304, room.frames)
    }

    /** What the Echo Show 5 (2nd generation) did in a call: of 768 frames every 16 ms, half found no room, and it counted no break. */
    private fun lostWhenTakenInBursts(first: Int, blocks: Int): List<Int> {
        val room = PlayRoom(step = 768, first = first, most = 11_520)
        var waiting = 0
        var lost = 0
        return List(blocks) { block ->
            room.follow(0, lost)
            if (waiting + 768 <= room.frames) waiting += 768 else lost += 768
            if (block % 8 == 7) waiting = maxOf(0, waiting - 8 * 768)
            lost
        }
    }

    @Test
    fun makesRoomForASpeakerThatTakesBursts() {
        assertEquals("room for a burst from the start", 0, lostWhenTakenInBursts(9 * 768, 600).last())
        val small = lostWhenTakenInBursts(2 * 768, 600)
        assertTrue(small[59] > 0)
        assertEquals("it has grown enough within 2 seconds", small[59 + 125], small.last())
    }

    @Test
    fun oneLongPauseIsNotWorthMuchDelay() {
        val room = PlayRoom(step = 768, first = 1_536, most = 11_520, settle = 0)
        for (n in 1..32) room.follow(0, n * 768)
        assertEquals(1_536 + 4 * 768, room.frames)
    }
}
