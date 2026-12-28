package jp.nuits.echomuse.service

import android.media.session.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothMusicTest {
    @Test fun showsTheTrackWhileItPlaysOrPauses() {
        assertEquals(NowPlaying("Song", "Artist", true), NowPlaying.of(" Song ", "Artist", "Album", PlaybackState.STATE_PLAYING))
        assertEquals(NowPlaying("Song", "Album", false), NowPlaying.of("Song", "", "Album", PlaybackState.STATE_PAUSED))
        assertEquals(NowPlaying("Song", "", true), NowPlaying.of("Song", null, null, PlaybackState.STATE_SKIPPING_TO_NEXT))
    }

    @Test fun hidesTheCardWithoutATrack() {
        assertNull(NowPlaying.of(null, "Artist", null, PlaybackState.STATE_PLAYING))
        assertNull(NowPlaying.of(" ", "Artist", null, PlaybackState.STATE_PLAYING))
        assertNull(NowPlaying.of("Song", "Artist", null, PlaybackState.STATE_STOPPED))
        assertNull(NowPlaying.of("Song", "Artist", null, null))
    }

    @Test fun movesOnBetweenTwoReportsOfThePosition() {
        val playing = TrackProgress.of(200_000, 60_000, 5_000, 1f)!!
        assertEquals(60_000, playing.at(5_000))
        assertEquals(63_500, playing.at(8_500))
        assertEquals("stops at the end", 200_000, playing.at(900_000))
        assertEquals(60_000, playing.copy(speed = 0f).at(900_000))
        assertEquals(0, playing.copy(speed = -3f).at(900_000))
    }

    @Test fun hidesTheProgressWithoutALengthOrAPosition() {
        assertNull(TrackProgress.of(null, 0, 0, 1f))
        assertNull(TrackProgress.of(0, 1_000, 0, 1f))
        assertNull(TrackProgress.of(-1, 1_000, 0, 1f))
        assertNull(TrackProgress.of(200_000, -1, 0, 1f))
        assertNull(TrackProgress.of(200_000, null, null, null))
    }

    @Test fun writesTimesLikeAPlayer() {
        assertEquals(listOf("0:00", "1:23", "59:59", "1:00:05"), listOf(999L, 83_900, 3_599_000, 3_605_000).map(TrackProgress::text))
    }

    @Test fun leavesOutATrackFromBeforeTheStartUntilSomethingPlays() {
        for (state in listOf(null, PlaybackState.STATE_NONE, PlaybackState.STATE_STOPPED, PlaybackState.STATE_PAUSED)) {
            assertTrue(BluetoothMusic.isLeftover(state, hasPlayed = false))
            assertFalse(BluetoothMusic.isLeftover(state, hasPlayed = true))
        }
        assertFalse(BluetoothMusic.isLeftover(PlaybackState.STATE_PLAYING, hasPlayed = false))
    }

    @Test fun voiceCommandsGoToThePhoneUnlessOnlyAnAppPlays() {
        val playing = PlaybackState.STATE_PLAYING
        val paused = PlaybackState.STATE_PAUSED
        assertTrue(MediaControls.prefersPhone(playing, null))
        assertTrue(MediaControls.prefersPhone(playing, playing))
        assertTrue(MediaControls.prefersPhone(paused, null))
        assertTrue(MediaControls.prefersPhone(paused, paused))
        assertTrue(MediaControls.prefersPhone(PlaybackState.STATE_NONE, null))
        assertFalse(MediaControls.prefersPhone(paused, playing))
        assertFalse(MediaControls.prefersPhone(null, null))
        assertFalse(MediaControls.prefersPhone(PlaybackState.STATE_ERROR, paused))
    }

    @Test fun keepsThePlaceOfTheCoverBetweenTracks() {
        val slot = CoverSlot<String>()
        assertFalse(slot.follow("A", null, 0))
        assertEquals(0, slot.waitMs(0))
        assertTrue(slot.follow("A", "1", 10))
        assertFalse(slot.follow("A", "1", 20))
        assertTrue(slot.loaded("1", "cover 1"))
        assertEquals("cover 1", slot.cover)

        assertFalse(slot.follow("B", null, 1_000))
        assertNull(slot.cover)
        assertEquals(CoverSlot.WAIT_MS, slot.waitMs(1_000))
        assertEquals(0, slot.waitMs(1_000 + CoverSlot.WAIT_MS))
        assertFalse(slot.loaded("1", "late"))
        assertTrue(slot.follow("B", "2", 2_000))
        assertTrue(slot.loaded("2", null))
        assertNull(slot.cover)
    }

    @Test fun keepsACoverThatTracksShare() {
        val slot = CoverSlot<String>()
        slot.follow("A", "1", 0)
        slot.loaded("1", "cover")
        assertFalse(slot.follow("B", "1", 10))
        assertEquals("cover", slot.cover)
        assertEquals(0, slot.waitMs(10))
    }
}
