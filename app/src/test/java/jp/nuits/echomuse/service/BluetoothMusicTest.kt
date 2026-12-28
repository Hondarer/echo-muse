package jp.nuits.echomuse.service

import android.media.session.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
