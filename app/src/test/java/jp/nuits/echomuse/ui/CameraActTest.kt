package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Looper
import android.os.SystemClock
import android.view.TextureView
import android.view.View
import android.widget.TextView
import jp.nuits.echomuse.phone.PhoneCall
import jp.nuits.echomuse.service.CallPhase
import jp.nuits.echomuse.service.CameraAct
import jp.nuits.echomuse.service.CameraShot
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.Motion
import jp.nuits.echomuse.service.MotionPause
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
        callPhase = CallPhase.LISTENING, specialMotions = clips.values.toList()) }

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

    private fun button(row: Any, name: String) = row.javaClass.getDeclaredMethod("get$name").invoke(row) as TextView

    @Test fun theSettingsTellHowEachClipStands() {
        view("settingsOverlay").visibility = View.VISIBLE
        fun rows(st: EchoMuseUiState): List<Any> {
            render.invoke(activity, st)
            return (field("specialRows").get(activity) as Map<*, *>).values.map { it!! }
        }
        fun texts(st: EchoMuseUiState) = rows(st).map { button(it, "Make").text.toString() to button(it, "Delete").isEnabled }
        val on = call.copy(callPhase = CallPhase.IDLE, motionsEnabled = true, cameraEnabled = true, phoneReach = true)
        assertEquals(listOf("作り直す" to true, "作り直す" to true, "作る" to false, "作る" to false), texts(on))
        val busy = on.copy(specialMaking = Motion.Kind.PHOTO, specialWaiting = setOf(Motion.Kind.RINGING), specialRemoved = setOf(Motion.Kind.ON_PHONE))
        assertEquals(listOf("作成中…" to true, "作り直す" to true, "順番待ち" to false, "作る" to false), texts(busy))
        assertEquals(listOf(false, true, false, true), rows(busy).map { button(it, "Make").isEnabled })
        assertEquals("削除しました。いつもの動きを使います", button(rows(busy)[3], "Note").text.toString())
        val off = on.copy(cameraEnabled = false, phoneReach = null)
        assertEquals(List(4) { false }, rows(off).map { button(it, "Make").isEnabled })
        assertEquals("What is there can still be deleted", listOf(true, true, false, false), rows(off).map { button(it, "Delete").isEnabled })
    }

    @Test fun theSettingsTellWhyNoClipsAreAskedFor() {
        view("settingsOverlay").visibility = View.VISIBLE
        val until = java.time.LocalDate.of(2027, 1, 7).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        fun note(pause: MotionPause?): String? {
            render.invoke(activity, call.copy(callPhase = CallPhase.IDLE, motionsEnabled = true, motionPause = pause))
            return (view("motionsNote") as TextView).takeIf { it.visibility == View.VISIBLE }?.text?.toString()
        }
        assertNull(note(null))
        assertEquals("動画が届かないため、1/7 まで自動では頼みません", note(MotionPause(until, limited = false)))
        assertEquals("動画生成の上限のため、1/7 まで自動では頼みません", note(MotionPause(until, limited = true)))
    }

    @Test fun theAvatarFollowsACallOfTheIphone() {
        val phone = listOf(Motion.Kind.RINGING, Motion.Kind.ON_PHONE).associateWith { Motion(folder.newFile("$it.mp4"), 0, it) }
        val picked = MainActivity::class.java.getDeclaredMethod("phoneMotion", EchoMuseUiState::class.java).apply { isAccessible = true }
        fun kind(st: EchoMuseUiState) = (picked.invoke(activity, st) as Motion?)?.kind
        val idle = call.copy(callPhase = CallPhase.IDLE, specialMotions = phone.values.toList())
        assertNull(kind(idle))
        val ringing = idle.copy(phone = PhoneCall(PhoneCall.Stage.RINGING))
        assertEquals(Motion.Kind.RINGING, kind(ringing))
        for (stage in listOf(PhoneCall.Stage.DIALING, PhoneCall.Stage.ACTIVE)) assertEquals(Motion.Kind.ON_PHONE, kind(idle.copy(phone = PhoneCall(stage))))
        assertNull("Deleted", kind(ringing.copy(specialMotions = emptyList())))
        field("failedPhone").set(activity, phone.getValue(Motion.Kind.RINGING).file)
        assertNull("It did not play", kind(ringing))
        assertNull(kind(idle))
        assertEquals("The next call tries again", Motion.Kind.RINGING, kind(ringing))
    }

    @Test fun withoutAWorkingClipTheAvatarGoesOnAsUsual() {
        val counting = countDown(begin(call.copy(videoCallEnabled = true, liveVideoActive = true), Motion.Kind.PHOTO))
        shadowOf(player()).invokeErrorListener(MediaPlayer.MEDIA_ERROR_UNKNOWN, 0)
        render.invoke(activity, counting)
        assertNull("Not tried again", clip())
        assertEquals(1f, view("callLiveVideoView").alpha)
    }
}
