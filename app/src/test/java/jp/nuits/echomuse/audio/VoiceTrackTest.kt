package jp.nuits.echomuse.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class VoiceTrackTest {
    private var time = 0L
    private fun write(vararg taken: Int): Pair<Int, List<Pair<Int, Int>>> {
        val asked = mutableListOf<Pair<Int, Int>>()
        val done = writeAll(1920, { from, size -> asked.add(from to size); taken.getOrElse(asked.size - 1) { 0 } }, now = { time }, sleep = { time += it })
        return done to asked
    }

    @Test fun theRestFollowsWhenTheTrackHasRoomAgain() =
        assertEquals(1920 to listOf(0 to 1920, 960 to 960, 960 to 960), write(960, 0, 960))

    @Test fun aTrackThatStaysFullCostsSoundButNotTheCall() {
        assertEquals(960, write(960).first)
        assertEquals(40L, time)
    }

    @Test fun aBrokenTrackFails() {
        assertThrows(IOException::class.java) { write(-6) }
    }
}
