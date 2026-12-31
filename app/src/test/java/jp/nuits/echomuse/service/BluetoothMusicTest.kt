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

    /** Times in milliseconds are from a recording on the device. */
    @Test fun knowsWhetherThePhonePlaysHere() {
        val place = SoundPlace()
        // Connected during a pause: the last track of the phone can be very old.
        assertFalse(place.update(playing = false, sound = false, now = 0))
        // Plays here. The sound follows a moment later.
        assertFalse(place.update(playing = true, sound = false, now = 9_000))
        assertFalse(place.update(playing = true, sound = true, now = 9_250))
        assertTrue(place.update(playing = true, sound = true, now = 10_250))
        // A pause here keeps the card, however long the sound takes to end.
        assertTrue(place.update(playing = false, sound = true, now = 19_000))
        assertTrue(place.update(playing = false, sound = false, now = 90_000))
        // Plays on here at once, then moves to the phone.
        assertTrue(place.update(playing = true, sound = false, now = 100_000))
        assertTrue(place.update(playing = true, sound = true, now = 100_400))
        assertTrue(place.update(playing = true, sound = false, now = 110_000))
        assertTrue(place.update(playing = true, sound = false, now = 112_900))
        assertFalse(place.update(playing = true, sound = false, now = 113_000))
        // A pause on the phone does not bring the card back, but playing here does.
        assertFalse(place.update(playing = false, sound = false, now = 120_000))
        assertFalse(place.update(playing = true, sound = true, now = 130_000))
        assertTrue(place.update(playing = true, sound = true, now = 131_000))
        place.forget()
        assertFalse(place.update(playing = false, sound = false, now = 132_000))
    }

    @Test fun looksOftenOnlyWhileTheAnswerCanChangeSoon() {
        val place = SoundPlace()
        place.update(playing = true, sound = false, now = 0)
        assertEquals(SoundPlace.STEP_MS, place.nextMs(0))
        place.update(playing = true, sound = false, now = 5_000)
        assertEquals(SoundPlace.CALM_MS, place.nextMs(5_000))
        place.update(playing = true, sound = true, now = 6_000)
        assertEquals(SoundPlace.STEP_MS, place.nextMs(6_000))
    }

    @Test fun aPhoneThatIsHereForItsCallsAloneHasNoMusic() {
        val link = MusicLink()
        // Before the connection is known, the player alone counts.
        assertEquals(MusicLink.State.ON, link.state(player = true, now = 0))
        link.follow(null)
        assertEquals(MusicLink.State.ON, link.state(player = true, now = 100))
        link.follow(true)
        assertEquals(MusicLink.State.ON, link.state(player = true, now = 200))
        // The music ends, but the phone still answers as a player.
        link.follow(false)
        assertEquals(MusicLink.State.BREAK, link.state(player = true, now = 1_000))
        assertEquals(MusicLink.State.OFF, link.state(player = true, now = 3_000))
        assertEquals(MusicLink.State.OFF, link.state(player = true, now = 90_000))
        link.follow(true)
        assertEquals(MusicLink.State.ON, link.state(player = true, now = 91_000))
        // The phone goes away.
        link.follow(null)
        assertEquals(MusicLink.State.BREAK, link.state(player = true, now = 92_000))
        assertEquals(MusicLink.State.OFF, link.state(player = true, now = 94_000))
    }

    @Test fun aShortBreakOfTheConnectionStartsOverEachTime() {
        val link = MusicLink()
        link.follow(true)
        link.state(player = true, now = 0)
        assertEquals(MusicLink.State.BREAK, link.state(player = false, now = 1_000))
        assertEquals(MusicLink.State.BREAK, link.state(player = false, now = 2_900))
        assertEquals(MusicLink.State.ON, link.state(player = true, now = 2_950))
        assertEquals(MusicLink.State.BREAK, link.state(player = false, now = 3_500))
        assertEquals(MusicLink.State.OFF, link.state(player = false, now = 5_500))
    }

    @Test fun shortSoundsAndGapsDoNotMoveTheMusic() {
        val place = SoundPlace()
        assertFalse(place.update(playing = true, sound = true, now = 0))
        assertFalse(place.update(playing = true, sound = false, now = 500))
        assertFalse(place.update(playing = true, sound = true, now = 1_100))
        assertTrue(place.update(playing = true, sound = true, now = 2_100))
        assertTrue(place.update(playing = true, sound = false, now = 5_000))
        assertTrue(place.update(playing = true, sound = true, now = 7_000))
        assertTrue(place.update(playing = true, sound = false, now = 9_000))
        // A pause between two silent moments starts the wait over.
        assertTrue(place.update(playing = false, sound = false, now = 11_000))
        assertTrue(place.update(playing = true, sound = false, now = 13_000))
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
