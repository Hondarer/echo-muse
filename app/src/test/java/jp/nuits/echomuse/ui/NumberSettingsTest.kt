package jp.nuits.echomuse.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import android.widget.TextView
import jp.nuits.echomuse.service.EchoMuseUiState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "ja-w960dp-h480dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NumberSettingsTest {
    private val activity = Robolectric.buildActivity(MainActivity::class.java).get().also {
        MainActivity::class.java.getDeclaredMethod("buildLayout").apply { isAccessible = true }.invoke(it)
    }

    private fun render(st: EchoMuseUiState) {
        MainActivity::class.java.getDeclaredMethod("renderState", EchoMuseUiState::class.java).apply { isAccessible = true }.invoke(activity, st)
    }

    private fun View.texts(): List<TextView> = if (this is ViewGroup) (0 until childCount).flatMap { getChildAt(it).texts() } else listOfNotNull(this as? TextView)
    private fun texts() = activity.window.decorView.texts()

    private fun row(text: String) = texts().first { it.text.toString() == text }

    @Test fun theUserTurnsTheSearchOn() {
        val settings = MainActivity::class.java.getDeclaredField("settingsOverlay").apply { isAccessible = true }.get(activity) as View
        settings.visibility = View.VISIBLE
        render(EchoMuseUiState(hasSdkToken = true, isPaired = true))
        val switch = activity.window.decorView.all().filterIsInstance<Switch>().single { it.contentDescription == "知らない番号を調べる" }
        assertFalse(switch.isChecked)
        render(EchoMuseUiState(hasSdkToken = true, isPaired = true, checksNumbers = true))
        assertTrue(switch.isChecked)
        System.getenv("DEVICE_OUT")?.let { out ->
            settings.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            settings.layout(0, 0, 960, 480)
            var group = row("番号を調べた結果").parent as View
            while (group.height < 250) group = group.parent as View
            val picture = Bitmap.createBitmap(group.width, group.height, Bitmap.Config.ARGB_8888)
            group.draw(Canvas(picture).apply { drawColor(0xFF10182E.toInt()) })
            File(out, "settings.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun View.all(): List<View> = listOf(this) + if (this is ViewGroup) (0 until childCount).flatMap { getChildAt(it).all() } else emptyList()
}
