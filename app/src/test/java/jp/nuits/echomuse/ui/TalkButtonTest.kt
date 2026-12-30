package jp.nuits.echomuse.ui

import android.app.Application
import android.view.View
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
