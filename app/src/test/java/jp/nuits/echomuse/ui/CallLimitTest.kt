package jp.nuits.echomuse.ui

import android.app.Application
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import jp.nuits.echomuse.service.CallPhase
import jp.nuits.echomuse.service.EchoMuseRuntime
import jp.nuits.echomuse.service.EchoMuseUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "ja-w960dp-h480dp-land-mdpi")
class CallLimitTest {
    private val activity = Robolectric.buildActivity(MainActivity::class.java).get().also {
        MainActivity::class.java.getDeclaredMethod("buildLayout").apply { isAccessible = true }.invoke(it)
    }

    private fun render(st: EchoMuseUiState) {
        MainActivity::class.java.getDeclaredMethod("renderState", EchoMuseUiState::class.java).apply { isAccessible = true }.invoke(activity, st)
    }

    private fun View.texts(): List<TextView> = if (this is ViewGroup) (0 until childCount).flatMap { getChildAt(it).texts() } else listOfNotNull(this as? TextView)
    private fun texts() = activity.window.decorView.texts()

    @Test fun theChosenLimitIsSelected() {
        (MainActivity::class.java.getDeclaredField("settingsOverlay").apply { isAccessible = true }.get(activity) as View).visibility = View.VISIBLE
        render(EchoMuseUiState(hasSdkToken = true, isPaired = true, callLimitMinutes = 30))
        val choices = listOf(5, 10, 15, 30, 60).map { "$it 分" }
        val buttons = texts().filter { it.text.toString() in choices }
        assertEquals(choices, buttons.map { it.text.toString() })
        assertEquals(listOf("30 分"), buttons.filter { it.isSelected }.map { it.text.toString() })
        buttons.first().performClick()
        assertEquals(5, EchoMuseRuntime.state.value.callLimitMinutes)
        EchoMuseRuntime.setCallLimit(15)
    }

    @Test fun theCallShowsTheLimitItStartedWith() {
        val since = System.nanoTime() / 1_000_000 - 754_300L
        render(EchoMuseUiState(callPhase = CallPhase.LISTENING, callTalkSince = since, callLimitMinutes = 60, thisCallLimitMs = 900_000L))
        assertTrue(texts().any { it.text.toString() == "12:34 / 15:00" })
    }
}
