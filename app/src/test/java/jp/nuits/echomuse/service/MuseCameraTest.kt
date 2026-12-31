package jp.nuits.echomuse.service

import android.graphics.drawable.BitmapDrawable
import jp.nuits.muse.protocol.CommandFailure
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MuseCameraTest {
    /** When the cue comes, in ms after the camera has started. Muse speaks during [speech]. */
    private fun cueMs(vararg speech: LongRange): Long {
        val cue = ShutterCue(startMs = 5_000L)
        for (ms in 0L..60_000L step 50) if (cue.due(speech.any { ms in it }, 5_000L + ms)) return ms
        error("no cue")
    }

    @Test fun theCountdownStartsWhenMuseStopsSpeaking() {
        assertEquals(3_000L + ShutterCue.PAUSE_MS + 50, cueMs(500L..3_000L))
    }

    @Test fun aPauseBetweenTwoSentencesIsNotTheEnd() {
        assertEquals(4_000L + ShutterCue.PAUSE_MS + 50, cueMs(0L..2_000L, 2_400L..4_000L))
    }

    @Test fun withoutAnyWordsAShortWaitIsEnough() {
        assertEquals(ShutterCue.SILENT_MS, cueMs())
    }

    @Test fun wordsThatStartLateAreWaitedFor() {
        assertEquals(5_000L + ShutterCue.PAUSE_MS + 50, cueMs(2_500L..5_000L))
    }

    @Test fun aLongTalkDoesNotKeepTheCameraWaiting() {
        assertEquals(ShutterCue.MAX_MS, cueMs(0L..60_000L))
    }

    @Test fun theClipOfTheAvatarReachesTheShotTogetherWithTheCamera() {
        val waiting = CameraAct(1, Motion(java.io.File("a.mp4"), 0, Motion.Kind.PHOTO))
        assertNull(waiting.position(20_000))
        val act = waiting.copy(startsAtMs = 25_000)
        assertEquals(listOf(0L, 0L, 1_200L, 5_000L), listOf(19_000L, 20_000L, 21_200L, 25_000L).map(act::position))
    }

    @Test fun theCountdownEndsWithOne() {
        assertEquals(listOf(5, 5, 4, 1, 1), listOf(5_000L, 4_001L, 4_000L, 1_000L, 1L).map(MuseCamera::secondsLeft))
    }

    /** 40 ms of sound at 24 kHz are 1920 bytes. */
    @Test fun theSoundBeginsWithTheClip() {
        val clock = SoundClock(24_000, startNs = 1_000_000_000L)
        assertEquals(1_920, clock.skip(1_920, 1_000_000_000L))
        assertEquals(1_440, clock.skip(1_920, 1_010_000_000L))
        assertEquals(0L, clock.take(480))
        // Late or early parts still follow without a gap.
        assertEquals(0, clock.skip(1_920, 1_090_000_000L))
        assertEquals(10_000L, clock.take(1_920))
        assertEquals(50_000L, clock.take(0))
    }

    @Test fun soundThatStartsLateKeepsItsPlace() {
        val clock = SoundClock(24_000, startNs = 0L)
        assertEquals(0, clock.skip(1_920, 100_000_000L))
        assertEquals(60_000L, clock.take(1_920))
        assertEquals(100_000L, clock.take(1_920))
    }

    @Test fun theLengthOfAClipIsLimited() {
        assertEquals(MuseCamera.DEFAULT_SECONDS, MuseCamera.clipSeconds(JSONObject()))
        assertEquals(10, MuseCamera.clipSeconds(JSONObject().put("seconds", 10)))
        for (bad in listOf(1L, 11L, 4_294_967_300L)) {
            assertThrows(CommandFailure::class.java) { MuseCamera.clipSeconds(JSONObject().put("seconds", bad)) }
        }
    }

    @Test fun photosHaveTheShapeOfTheLivePicture() {
        // What the Echo Show 5 (2nd generation) reports.
        val sizes = listOf(1600 to 1200, 1600 to 896, 1280 to 960, 1280 to 720, 640 to 480, 176 to 144)
        assertEquals(1600 to 1200, Lens.photoSize(sizes))
        assertEquals(1280 to 960, Lens.photoSize(listOf(4000 to 3000, 1920 to 1080, 1280 to 960)))
        assertEquals(1280 to 720, Lens.photoSize(listOf(640 to 360, 1280 to 720)))
        assertEquals(4000 to 3000, Lens.photoSize(listOf(4000 to 3000)))
    }

    @Test fun theUploadHasTheFormOfTheOfficialSdk() {
        val body = MuseFiles.body("b", "workspace/devices/camera/a.jpg", "image/jpeg", byteArrayOf(1, 2)).toString(Charsets.ISO_8859_1)
        assertEquals(
            "--b\r\nContent-Disposition: form-data; name=\"path\"\r\n\r\nworkspace/devices/camera/a.jpg\r\n" +
                "--b\r\nContent-Disposition: form-data; name=\"overwrite\"\r\n\r\ntrue\r\n" +
                "--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n" +
                "\u0001\u0002\r\n--b--\r\n",
            body,
        )
    }

    @Test fun theVmCanNameAnotherPath() {
        assertEquals("x/a.jpg", MuseFiles.savedPath("""{"path":"x/a.jpg"}""".toByteArray()))
        assertEquals("x/a.jpg", MuseFiles.savedPath("""{"ok":true,"result":{"path":"x/a.jpg"}}""".toByteArray()))
        assertNull(MuseFiles.savedPath("""{"ok":true}""".toByteArray()))
        assertNull(MuseFiles.savedPath(ByteArray(0)))
    }

    @Test fun aBlackPictureInALitRoomMeansAClosedCover() {
        assertTrue(MuseCamera.coverClosed(3, 43f, 60f))
        assertFalse(MuseCamera.coverClosed(80, 43f, 60f))
        // Dark before the screen lit the room.
        assertFalse(MuseCamera.coverClosed(3, 0f, 60f))
        assertFalse(MuseCamera.coverClosed(3, null, 60f))
        assertFalse(MuseCamera.coverClosed(null, 43f, 60f))
    }

    @Test fun museLearnsWhyNothingWasTaken(): Unit = runBlocking {
        val refused = MuseCamera.answer(MuseCamera.CAPTURE) { throw CommandFailure("remote_off", "Turned off") }
        assertFalse(refused.getBoolean("taken"))
        assertEquals("remote_off", refused.getString("reason"))
        assertEquals("Turned off", refused.getString("message"))
        assertTrue(MuseCamera.answer(MuseCamera.CAPTURE) { JSONObject().put("path", "a.jpg") }.getBoolean("taken"))
    }

    @Test fun onlyARequestWithoutACallOpensTheScreen() {
        val standby = EchoMuseUiState(hasSdkToken = true, isPaired = true)
        assertEquals(ScreenStage.STANDBY, standby.copy(callCamera = CameraShot(video = false)).effectiveStage)
        assertEquals(ScreenStage.CALL, standby.copy(callCamera = CameraShot(video = false, remote = true)).effectiveStage)
    }

    @Test fun theScreenOfARemoteRequestIsNotACall() {
        val picture = BitmapDrawable()
        val remote = EchoMuseUiState(callCamera = CameraShot(video = true, remote = true))
        assertTrue(remote.remoteCamera)
        assertTrue(EchoMuseUiState(alertPanel = picture, remotePicture = picture).remoteCamera)
        // A report on a disaster, and a call that began meanwhile.
        assertFalse(EchoMuseUiState(alertPanel = BitmapDrawable(), remotePicture = picture).remoteCamera)
        assertFalse(EchoMuseUiState().remoteCamera)
        assertFalse(remote.copy(callPhase = CallPhase.CONNECTING).remoteCamera)
    }

    @Test fun aNoticeDoesNotInterruptTheCamera() {
        val using = EchoMuseUiState(hasSdkToken = true, isPaired = true, callCamera = CameraShot(video = true, remote = true))
        assertFalse(using.mayCallForNotice())
        assertEquals(listOf("camera_in_use"), AutoCalls.noticeBlocks(using, quiet = true))
    }

    @Test fun takingPicturesWithoutACallIsOffAtFirst() = assertFalse(EchoMuseUiState().remoteCameraEnabled)
}
