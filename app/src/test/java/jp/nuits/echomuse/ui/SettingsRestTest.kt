package jp.nuits.echomuse.ui

import android.app.AlertDialog
import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.WakeTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "ja-w960dp-h480dp-land-mdpi")
class SettingsRestTest {
    private val activity = Robolectric.buildActivity(MainActivity::class.java).get().also {
        it.setTheme(android.R.style.Theme_DeviceDefault)
        it.call("buildLayout")
        it.field("resumed").setBoolean(it, true)
    }
    private val settings = activity.field("settingsOverlay").get(activity) as View

    private fun MainActivity.field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun MainActivity.call(name: String, vararg args: Any) {
        MainActivity::class.java.declaredMethods.single { it.name == name }.apply { isAccessible = true }.invoke(this, *args)
    }

    private fun tick(seconds: Int, st: EchoMuseUiState = EchoMuseUiState()) = activity.call("leaveIdleSettings", st, seconds * 1_000L)
    private val open get() = settings.visibility == View.VISIBLE
    private val dialog get() = activity.field("chatDialog").get(activity) as AlertDialog?
    private fun touch() = SystemClock.uptimeMillis().let { MotionEvent.obtain(it, it, MotionEvent.ACTION_DOWN, 900f, 470f, 0) }

    @Test fun theSettingsCloseTwoMinutesAfterTheLastTouch() {
        tick(0)
        tick(500)
        settings.visibility = View.VISIBLE
        tick(501)
        tick(600)
        activity.dispatchTouchEvent(touch())
        tick(601)
        tick(720)
        assertTrue(open)
        tick(721)
        assertFalse(open)
    }

    @Test fun aScreenOfTheSettingsClosesWithThem() {
        val cards = activity.field("cardPicker").get(activity) as CardPicker
        settings.visibility = View.VISIBLE
        cards.open()
        tick(0)
        tick(120)
        assertFalse(open)
        activity.call("openSettings")
        assertTrue(open)
        assertEquals(View.GONE, cards.visibility)
    }

    @Test fun aTestOfTheWakeWordAndAnotherAppHoldTheTime() {
        settings.visibility = View.VISIBLE
        tick(0)
        tick(130, EchoMuseUiState(wakeTest = WakeTest(50)))
        tick(131)
        activity.field("resumed").setBoolean(activity, false)
        tick(300)
        activity.field("resumed").setBoolean(activity, true)
        tick(301)
        tick(419)
        assertTrue(open)
        tick(420)
        assertFalse(open)
    }

    @Test fun aQuestionClosesWithTheSettingsAndItsTouchesCount() {
        settings.visibility = View.VISIBLE
        activity.call("confirmClearNoticeApps")
        tick(0)
        tick(100)
        dialog!!.window!!.callback.dispatchTouchEvent(touch())
        tick(101)
        tick(220)
        assertTrue(open)
        val shown = dialog!!
        tick(221)
        assertFalse(open)
        assertFalse(shown.isShowing)
    }

    @Test fun theNameOfAChatIsNotLost() {
        settings.visibility = View.VISIBLE
        activity.call("showNewChat", "owner")
        tick(0)
        tick(1_000)
        assertTrue(open)
        assertTrue(dialog!!.isShowing)
        dialog!!.dismiss()
        ShadowLooper.idleMainLooper()
        tick(1_001)
        tick(1_121)
        assertFalse(open)
    }
}
