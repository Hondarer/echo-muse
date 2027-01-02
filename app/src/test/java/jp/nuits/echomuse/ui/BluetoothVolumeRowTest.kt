package jp.nuits.echomuse.ui

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import jp.nuits.echomuse.service.CallVolume
import jp.nuits.echomuse.service.EchoMuseUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The rows of the Bluetooth volume: its level beside Muse, and its share during a call. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "ja-w960dp-h480dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BluetoothVolumeRowTest {
    private val activity = Robolectric.buildActivity(MainActivity::class.java).get().also {
        MainActivity::class.java.getDeclaredMethod("buildLayout").apply { isAccessible = true }.invoke(it)
    }

    private fun <T> field(name: String): T {
        @Suppress("UNCHECKED_CAST")
        return MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity) as T
    }

    private fun render(level: Int) {
        val settings = field<View>("settingsOverlay")
        settings.visibility = View.VISIBLE
        val st = EchoMuseUiState(hasSdkToken = true, isPaired = true, musicLevel = level)
        MainActivity::class.java.getDeclaredMethod("renderState", EchoMuseUiState::class.java).apply { isAccessible = true }.invoke(activity, st)
        settings.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        settings.layout(0, 0, 960, 480)
    }

    /** The text of [view], which fits on one line at [size] px. */
    private fun oneLine(view: TextView, size: Float): String {
        val text = view.text.toString()
        val room = view.width - view.totalPaddingLeft - view.totalPaddingRight
        assertEquals(text, size, view.textSize, 0f)
        assertTrue("$text: ${view.paint.measureText(text)} of $room", room > 0 && view.paint.measureText(text) <= room)
        assertEquals(text, 1, view.layout.lineCount)
        return text
    }

    /** The name and the line below it of the row of the level, and the name of the row during calls. */
    private fun names(): List<String> {
        render(CallVolume.DEFAULT_MUSIC_LEVEL)
        val level = (field<SeekBar>("musicLevelBar").parent as ViewGroup).getChildAt(0) as ViewGroup
        val call = (field<SeekBar>("callMusicBar").parent as ViewGroup).getChildAt(0) as TextView
        return listOf(oneLine(level.getChildAt(0) as TextView, 22f), oneLine(level.getChildAt(1) as TextView, 15f), oneLine(call, 22f))
    }

    @Test fun hasOnePositionForEachLevel() {
        assertEquals(listOf(10, 15, 20, 25, 30, 35, 40, 45, 50, 60, 70, 80, 90, 100), CallVolume.MUSIC_LEVELS)
        val bar = field<SeekBar>("musicLevelBar")
        assertEquals(13, bar.max)
        CallVolume.MUSIC_LEVELS.forEachIndexed { index, level ->
            render(level)
            assertEquals(index, bar.progress)
            assertEquals("$level%", field<TextView>("musicLevelValue").text.toString())
        }
        // 100 is at the right end.
        render(100)
        assertEquals(bar.max, bar.progress)
    }

    @Test fun inJapanese() {
        assertEquals(listOf("Bluetooth の音量", "Muse を 100% として (iPhone 通話は別)", "通話中の Bluetooth の音量"), names())
    }

    @Test @Config(qualifiers = "en-w960dp-h480dp-land-mdpi")
    fun inEnglish() {
        assertEquals(listOf("Bluetooth volume", "Muse is 100% (not iPhone calls)", "Bluetooth volume in calls"), names())
    }
}
