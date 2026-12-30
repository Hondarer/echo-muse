package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.ErrorSeverity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "ja-w960dp-h480dp-land-mdpi")
class TalkButtonTest {
    /** Only its views, because Robolectric cannot unlock the screen as [MainActivity.onCreate] does. */
    private val activity = Robolectric.buildActivity(MainActivity::class.java).get().also {
        MainActivity::class.java.getDeclaredMethod("buildLayout").apply { isAccessible = true }.invoke(it)
    }
    private val render = MainActivity::class.java.getDeclaredMethod("renderState", EchoMuseUiState::class.java).apply { isAccessible = true }
    private val ready = EchoMuseUiState(hasSdkToken = true, isPaired = true, museName = "もふこ")

    private fun View.texts(): List<TextView> = if (this is ViewGroup) (0 until childCount).flatMap { getChildAt(it).texts() } else listOfNotNull(this as? TextView)

    private fun visibility(st: EchoMuseUiState, text: String): Int {
        render.invoke(activity, st)
        return activity.window.decorView.texts().single { it.text.toString() == text && it.background != null }.visibility
    }

    /** The circle, with its place on the screen. */
    private fun middle(st: EchoMuseUiState): Float {
        render.invoke(activity, st)
        val root = activity.window.decorView
        root.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
        root.layout(0, 0, 960, 480)
        val circle = MainActivity::class.java.getDeclaredField("standbyPrimaryCard").apply { isAccessible = true }.get(activity) as View
        return generateSequence(circle) { it.parent as? View }.sumOf { it.top }.toFloat() + circle.height / 2f
    }

    @Test fun withoutTheButtonTheAvatarStandsInTheMiddleOfBoth() {
        for ((st, above, bottom) in listOf(Triple(ready, 124, 334), Triple(ready.copy(standbyCard = ColorDrawable(), cardArrived = true), 83, 467))) {
            val shown = middle(st)
            // The top of the ring and the bottom of the button.
            val center = (shown - above + bottom) / 2
            val hidden = st.copy(talkButton = false)
            assertEquals(center, middle(hidden), 0.5f)
            assertEquals("room for the button", shown, middle(hidden.copy(errorSeverity = ErrorSeverity.AUTH_REQUIRED)))
            assertEquals(center, middle(hidden), 0.5f)
            assertEquals(shown, middle(hidden.copy(hardwareMicMuted = true)))
            assertEquals(shown, middle(st))
        }
    }

    @Test fun theSettingHidesOnlyTheTalk() {
        val talk = activity.getString(R.string.standby_action_talk, "もふこ")
        assertEquals(View.VISIBLE, visibility(ready, talk))
        val hidden = ready.copy(talkButton = false)
        assertEquals(View.INVISIBLE, visibility(hidden, talk))
        assertEquals(View.VISIBLE, visibility(hidden.copy(hardwareMicMuted = true), activity.getString(R.string.standby_action_unmute_top)))
        assertEquals(View.VISIBLE, visibility(hidden.copy(errorSeverity = ErrorSeverity.AUTH_REQUIRED), activity.getString(R.string.standby_action_repair)))
        assertEquals(View.VISIBLE, visibility(hidden.copy(errorSeverity = ErrorSeverity.NETWORK_WARNING), activity.getString(R.string.standby_action_reconnect)))
        assertEquals(View.INVISIBLE, visibility(hidden, talk))
        assertEquals(View.VISIBLE, visibility(ready, talk))
    }
}
