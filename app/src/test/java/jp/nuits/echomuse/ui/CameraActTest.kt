package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Looper
import android.os.SystemClock
import android.view.TextureView
import android.view.View
import android.widget.TextView
import jp.nuits.echomuse.service.CallPhase
import jp.nuits.echomuse.service.CameraAct
import jp.nuits.echomuse.service.CameraShot
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.Motion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource
import java.io.File
import java.time.Duration

/** The avatar plays its clip together with the camera. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "ja-w960dp-h480dp-land-mdpi")
class CameraActTest {
    @get:Rule val folder = TemporaryFolder()
    private val activity = Robolectric.buildActivity(MainActivity::class.java).get().also {
        MainActivity::class.java.getDeclaredMethod("buildLayout").apply { isAccessible = true }.invoke(it)
        field("resumed").setBoolean(it, true)
    }
    private val render = MainActivity::class.java.getDeclaredMethod("renderState", EchoMuseUiState::class.java).apply { isAccessible = true }
    private val clips by lazy { mapOf(Motion.Kind.PHOTO to 8_000, Motion.Kind.VIDEO to 10_000).mapValues { (kind, ms) ->
        val file = folder.newFile("$kind.mp4")
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(file.absolutePath), ShadowMediaPlayer.MediaInfo(ms, 20))
        Motion(file, 0, kind)
    } }
    private val call by lazy { EchoMuseUiState(hasSdkToken = true, isPaired = true, avatarTransparency = 0,
        callPhase = CallPhase.LISTENING, cameraMotions = clips.values.toList()) }

    private fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun view(name: String) = field(name).get(activity) as View
    private fun clip(): Any? = field("clip").get(activity)
    private fun player() = clip()!!.let { it.javaClass.getDeclaredMethod("getPlayer").invoke(it) as MediaPlayer }
    private fun file() = clip()?.let { it.javaClass.getDeclaredMethod("getFile").invoke(it) as File }
    private fun draw() {
        val texture = field("callAvatarVideo").get(activity) as TextureView
        repeat(2) { texture.surfaceTextureListener!!.onSurfaceTextureUpdated(texture.surfaceTexture!!) }
        // Views outside a window do not run what they were asked to do later.
        clip()!!.let { MainActivity::class.java.getDeclaredMethod("onClipDrawn", it.javaClass).apply { isAccessible = true }.invoke(activity, it) }
    }
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun begin(st: EchoMuseUiState, kind: Motion.Kind): EchoMuseUiState {
        (field("callAvatarVideo").get(activity) as TextureView).setSurfaceTexture(SurfaceTexture(0))
        val video = kind == Motion.Kind.VIDEO
        val waiting = st.copy(callCamera = CameraShot(video, remote = st.callPhase == CallPhase.IDLE), cameraAct = CameraAct(1, clips.getValue(kind)))
        render.invoke(activity, waiting)
        pass(100)
        assertEquals(clips.getValue(kind).file, file())
        assertFalse("Waits for the countdown", player().isPlaying)
        return waiting
    }

    private fun countDown(st: EchoMuseUiState) = st.copy(
        callCamera = st.callCamera!!.copy(countdown = 5),
        cameraAct = st.cameraAct!!.copy(startsAtMs = SystemClock.elapsedRealtime() + CameraAct.LEAD_MS),
    ).also { render.invoke(activity, it) }

    @Test fun theShutterOfTheAvatarComesWithThePhoto() {
        for (st in listOf(call, call.copy(callPhase = CallPhase.IDLE))) {
            field("clip").set(activity, null)
            countDown(begin(st, Motion.Kind.PHOTO))
            pass(CameraAct.LEAD_MS)
            assertEquals(5_000f, player().currentPosition.toFloat(), 60f)
            assertEquals("The words about the shot stay", View.VISIBLE, view("callCameraView").visibility)
        }
    }

    @Test fun aLateStartSkipsAhead() {
        val waiting = begin(call, Motion.Kind.PHOTO)
        val late = waiting.copy(cameraAct = waiting.cameraAct!!.copy(startsAtMs = SystemClock.elapsedRealtime() + 3_000))
        render.invoke(activity, late)
        pass(3_000)
        assertEquals(5_000f, player().currentPosition.toFloat(), 60f)
    }

    @Test fun aLongVideoRepeatsOnlyTheFilming() {
        countDown(begin(call, Motion.Kind.VIDEO))
        pass(10_500)
        assertTrue(player().isPlaying)
        assertTrue("${player().currentPosition}", player().currentPosition in 6_000..7_000)
    }

    @Test fun inAVideoCallTheClipTakesThePlaceOfTheLiveAvatar() {
        val live = call.copy(videoCallEnabled = true, liveVideoActive = true)
        val waiting = begin(live, Motion.Kind.VIDEO)
        assertEquals("Until the clip is drawn", 1f, view("callLiveVideoView").alpha)
        val counting = countDown(waiting)
        draw()
        render.invoke(activity, counting)
        assertEquals(0f, view("callLiveVideoView").alpha)
        assertEquals(1f, view("callAvatarVideo").alpha)
        render.invoke(activity, live)
        assertNull(clip())
        assertEquals(1f, view("callLiveVideoView").alpha)
    }

    @Test fun theSettingsTellWhichClipIsBeingMade() {
        view("settingsOverlay").visibility = View.VISIBLE
        fun buttons(st: EchoMuseUiState): List<Pair<String, Boolean>> {
            render.invoke(activity, st)
            return (field("remakeButtons").get(activity) as Map<*, *>).values.map { (it as TextView).text.toString() to it.isEnabled }
        }
        val on = call.copy(callPhase = CallPhase.IDLE, motionsEnabled = true, cameraEnabled = true)
        assertEquals(listOf("写真用" to true, "動画用" to true), buttons(on))
        assertEquals(listOf("作成中…" to false, "順番待ち" to false), buttons(on.copy(cameraMaking = Motion.Kind.PHOTO, cameraWaiting = setOf(Motion.Kind.VIDEO))))
        assertEquals(listOf("写真用" to false, "動画用" to false), buttons(on.copy(cameraEnabled = false)))
    }

    @Test fun withoutAWorkingClipTheAvatarGoesOnAsUsual() {
        val counting = countDown(begin(call.copy(videoCallEnabled = true, liveVideoActive = true), Motion.Kind.PHOTO))
        shadowOf(player()).invokeErrorListener(MediaPlayer.MEDIA_ERROR_UNKNOWN, 0)
        render.invoke(activity, counting)
        assertNull("Not tried again", clip())
        assertEquals(1f, view("callLiveVideoView").alpha)
    }
}
