package jp.nuits.echomuse.service

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import jp.nuits.muse.protocol.CallSilenceTimer
import jp.nuits.muse.protocol.VoiceCallEvent
import jp.nuits.muse.rtc.VideoCallEvent
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class MusePicturesTest {
    private class Picture : Drawable() {
        override fun draw(canvas: Canvas) = Unit
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.OPAQUE
    }

    private val picture = Picture()
    private val state = MutableStateFlow(EchoMuseUiState(callPhase = CallPhase.LISTENING, callPicture = picture))
    private val events = CallCoordinator(state, { true }, CallSilenceTimer {}) {}

    private fun voice(rms: Int, speaking: Boolean, times: Int = 1) =
        repeat(times) { events.onVoice(VoiceCallEvent.AudioLevel(rms, speaking)) }

    private fun video(rms: Int, speaking: Boolean, times: Int = 1) =
        repeat(times) { events.onVideo(VideoCallEvent.AudioLevel(rms, speaking)) }

    @Test fun pictureStaysWhileMuseTalksAboutIt() {
        voice(0, speaking = true)
        voice(40, speaking = false, times = 20)
        events.onVoice(VoiceCallEvent.TranscriptDelta("next", "And"))
        assertSame(picture, state.value.callPicture)
    }

    @Test fun pictureStaysUntilTheReplyToTheNextRequestStarts() {
        voice(400, speaking = false, times = 10)
        voice(20, speaking = false, times = 10)
        events.onVoice(VoiceCallEvent.WorkingChanged(true))
        assertSame(picture, state.value.callPicture)
        events.onVoice(VoiceCallEvent.TranscriptDelta("reply", "Sure"))
        assertNull(state.value.callPicture)
    }

    @Test fun soundWhileMuseIsWorkingAndShortNoiseAreNotRequests() {
        events.onVoice(VoiceCallEvent.WorkingChanged(true))
        voice(400, speaking = false, times = 10)
        events.onVoice(VoiceCallEvent.WorkingChanged(false))
        voice(400, speaking = false, times = 2)
        voice(20, speaking = false)
        voice(0, speaking = true)
        assertSame(picture, state.value.callPicture)
    }

    @Test fun newPictureForTheRequestSurvivesTheReply() {
        voice(400, speaking = false, times = 10)
        voice(20, speaking = false)
        val next = Picture()
        state.value = state.value.copy(callPicture = next)
        voice(0, speaking = true)
        assertSame(next, state.value.callPicture)
    }

    @Test fun videoCallsFollowTheSameRule() {
        video(0, speaking = true)
        video(0, speaking = false)
        video(0, speaking = true)
        assertSame(picture, state.value.callPicture)
        video(400, speaking = false, times = 10)
        video(0, speaking = true)
        assertNull(state.value.callPicture)
    }

    @Test fun pathsStayInsideTheFileApi() {
        assertEquals("/fs/raw/workspace/a%20%E7%8C%AB.png", MusePictures.rawPath("/workspace/a 猫.png"))
        for (bad in listOf("", "/", "a/../b", "a\\b", "a\nb", "x".repeat(1025))) assertNull(MusePictures.rawPath(bad))
    }

    @Test fun partsMustContinueTheSameFile() {
        assertEquals(1000L, MusePictures.totalBytes("bytes 0-999/1000", 0))
        assertEquals(300_000L, MusePictures.totalBytes("bytes 0-262143/300000", 0))
        assertEquals(300_000L, MusePictures.totalBytes("bytes 262144-299999/300000", 262_144))
        for (bad in listOf(null, "bytes */1000", "bytes 0-998/1000", "bytes 1-999/1000")) {
            assertNull(MusePictures.totalBytes(bad, 0))
        }
    }

    @Test fun picturesFitTheCaptionArea() {
        assertEquals(436 to 218, MusePictures.fit(2000, 1000))
        assertEquals(110 to 220, MusePictures.fit(1000, 2000))
        assertEquals(100 to 50, MusePictures.fit(100, 50))
        assertEquals(436 to 1, MusePictures.fit(5000, 1))
    }
}
