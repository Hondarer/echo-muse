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
import org.junit.Assert.assertTrue
import org.junit.Test

class MusePicturesTest {
    internal class Picture : Drawable() {
        override fun draw(canvas: Canvas) = Unit
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.OPAQUE
    }

    private val picture = Picture()
    private var now = 10_000L
    private var removals = 0
    private var loading = false
    private val state = MutableStateFlow(EchoMuseUiState(callPhase = CallPhase.LISTENING))
    private val events = CallCoordinator(state, { true }, CallSilence(CallSilenceTimer {}), { now }, { removals++ }, { loading }) {}

    private fun show(next: Drawable = picture) {
        state.value = state.value.copy(callPicture = next)
        events.onVoice(VoiceCallEvent.AudioLevel(20, false))
    }
    @Test fun aRecommendedCropFillsThePictureArea() {
        val (width, height) = MusePictures.fit(MusePictures.CROP_WIDTH * 1_000, MusePictures.CROP_HEIGHT * 1_000)
        assertTrue("${width}x$height", width * height >= 0.98 * MusePictures.WIDTH * MusePictures.HEIGHT)
    }

    @Test fun theShapeOfAPictureIsRecorded() {
        for ((width, shape) in listOf(740 to "landscape", 273 to "portrait", 364 to "square")) {
            assertEquals(shape, MusePictures.shape(width, 364))
            for (operation in listOf(ChatPictures.OPERATION, MusePictures.COMMAND)) {
                assertEquals("$operation $shape", CallDiagnostics.message(operation, shape))
            }
        }
    }

    @Test fun aPictureOfTheChatThatLoadsAfterItsReplyLeavesWithTheNextOne() {
        working(true)
        reply("answer")
        working(false)
        state.value = state.value.copy(callPictureFromChat = true)
        show()
        working(true)
        assertSame(picture, state.value.callPicture)
        reply("next")
        assertNull(state.value.callPicture)
    }

    private fun working(on: Boolean) = events.onVoice(VoiceCallEvent.WorkingChanged(on))
    private fun reply(id: String) = events.onVoice(VoiceCallEvent.TranscriptDelta(id, "words"))
    private fun videoReply(afterMs: Long) {
        now += afterMs
        repeat(3) {
            now += 40
            events.onVideo(VideoCallEvent.AudioLevel(0, true))
        }
        events.onVideo(VideoCallEvent.AudioLevel(0, false))
    }

    @Test fun explanationKeepsThePictureAndTheNextTurnRemovesIt() {
        working(true)
        reply("before")
        show()
        reply("before")
        reply("explanation")
        reply("more")
        working(false)
        events.onVoice(VoiceCallEvent.AudioLevel(4000, false))
        working(true)
        assertSame(picture, state.value.callPicture)
        assertEquals(0, removals)
        reply("next")
        assertNull(state.value.callPicture)
        reply("next")
        assertEquals("the sound is played once", 1, removals)
    }

    @Test fun aPictureStaysBehindTheCardForCalling() {
        working(true)
        state.value = state.value.copy(dial = jp.nuits.echomuse.phone.Dial.Keypad)
        show()
        repeat(2) {
            working(false)
            working(true)
            reply("next $it")
        }
        assertSame(picture, state.value.callPicture)
        state.value = state.value.copy(dial = null)
        working(false)
        working(true)
        reply("after")
        assertNull(state.value.callPicture)
    }

    @Test fun nextTurnRemovesAPictureThatWasNotExplained() {
        working(true)
        show()
        working(false)
        working(true)
        reply("next")
        assertNull(state.value.callPicture)
    }

    @Test fun resultOfBackgroundWorkKeepsItsPicture() {
        working(true)
        working(false)
        show()
        working(true)
        reply("result")
        assertSame(picture, state.value.callPicture)
        working(false)
        working(true)
        reply("next")
        assertNull(state.value.callPicture)
    }

    @Test fun newPictureSurvivesItsOwnTurn() {
        working(true)
        show()
        working(false)
        working(true)
        val next = Picture()
        show(next)
        reply("next")
        assertSame(next, state.value.callPicture)
    }

    @Test fun videoCallsSeparateRepliesByALongSilence() {
        videoReply(0)
        state.value = state.value.copy(callPicture = picture)
        videoReply(8_000)
        videoReply(1_500)
        assertSame(picture, state.value.callPicture)
        videoReply(3_000)
        assertNull(state.value.callPicture)
    }

    @Test fun videoSpeechInProgressCountsAsTheExplanation() {
        videoReply(0)
        state.value = state.value.copy(callPicture = picture)
        videoReply(0)
        assertSame(picture, state.value.callPicture)
        videoReply(5_000)
        assertNull(state.value.callPicture)
    }

    @Test fun aPictureStaysWhileTheNextOneLoads() {
        videoReply(0)
        state.value = state.value.copy(callPicture = picture)
        videoReply(0)
        loading = true
        videoReply(5_000)
        assertSame(picture, state.value.callPicture)
        assertEquals(0, removals)
        loading = false
        val next = Picture()
        state.value = state.value.copy(callPicture = next)
        videoReply(0)
        assertSame(next, state.value.callPicture)
        videoReply(5_000)
        assertNull(state.value.callPicture)
    }

    @Test fun videoTurnsChangeWithEachReply() {
        videoReply(0)
        val first = events.turn
        now += 1_000
        assertEquals(first, events.turn)
        now += 5_000
        val upcoming = events.turn
        assertEquals("what arrives in the silence belongs to the next reply", first.number + 1, upcoming.number)
        videoReply(0)
        assertEquals(upcoming, events.turn)
    }

    @Test fun theNextReplyRemovesWhicheverPictureOfTheReplyIsShown() {
        working(true)
        state.value = state.value.copy(callPictureFromChat = true)
        show()
        reply("explanation")
        working(false)
        working(true)
        val next = Picture()
        assertEquals(true, events.nextPicture(picture, next))
        assertEquals("another picture is shown", false, events.nextPicture(picture, Picture()))
        reply("next")
        assertNull(state.value.callPicture)
        assertEquals(1, removals)
    }

    @Test fun diagnosticsShowWhetherMuseUsedTheCommand() {
        assertEquals("echo_muse.display.draw_file received", CallDiagnostics.message("echo_muse.display.draw_file", "received"))
        assertEquals("echo_muse.display.draw_file no_call", CallDiagnostics.message("echo_muse.display.draw_file", "no_call"))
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
        assertEquals(728 to 364, MusePictures.fit(2000, 1000))
        assertEquals(182 to 364, MusePictures.fit(1000, 2000))
        assertEquals(100 to 50, MusePictures.fit(100, 50))
        assertEquals(740 to 1, MusePictures.fit(5000, 1))
    }
}
