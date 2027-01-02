package jp.nuits.echomuse.ui

import android.app.Application
import android.view.View
import android.widget.SeekBar
import android.widget.TextView
import jp.nuits.echomuse.service.EchoMuseUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The row of the notification volume, a share of the volume of Echo Muse. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "ja-w960dp-h480dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoticeVolumeRowTest {
    private val activity = Robolectric.buildActivity(MainActivity::class.java).get().also {
        MainActivity::class.java.getDeclaredMethod("buildLayout").apply { isAccessible = true }.invoke(it)
    }

    private fun <T> field(name: String): T {
        @Suppress("UNCHECKED_CAST")
        return MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity) as T
    }

    /** The line below the name at [ratio]. It fits on one line. */
    private fun shows(ratio: Int): String {
        val settings = field<View>("settingsOverlay")
        settings.visibility = View.VISIBLE
        val st = EchoMuseUiState(hasSdkToken = true, isPaired = true, noticeRatio = ratio)
        MainActivity::class.java.getDeclaredMethod("renderState", EchoMuseUiState::class.java).apply { isAccessible = true }.invoke(activity, st)
        settings.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        settings.layout(0, 0, 960, 480)
        val bar = field<SeekBar>("noticeVolumeBar")
        assertEquals(20, bar.max)
        assertEquals(ratio / 10, bar.progress)
        assertEquals("$ratio%", field<TextView>("noticeVolumeValue").text.toString())
        val note = field<TextView>("noticeVolumeNote")
        val text = note.text.toString()
        val room = note.width - note.totalPaddingLeft - note.totalPaddingRight
        assertTrue("$text: ${note.paint.measureText(text)} of $room", room > 0 && note.paint.measureText(text) <= room)
        return text
    }

    @Test fun inJapanese() {
        assertEquals("もふことの会話と同じ大きさ", shows(100))
        assertEquals("読み上げない", shows(0))
        assertEquals("もふことの会話の 150% の大きさ", shows(150))
        assertEquals("もふことの会話の 10% の大きさ", shows(10))
        assertEquals("もふことの会話の 200% の大きさ", shows(200))
    }

    @Test @Config(qualifiers = "en-w960dp-h480dp-land-mdpi")
    fun inEnglish() {
        assertEquals("As loud as a conversation with Muse", shows(100))
        assertEquals("Not read aloud", shows(0))
        assertEquals("150% of a conversation with Muse", shows(150))
        assertEquals("200% of a conversation with Muse", shows(200))
    }
}
