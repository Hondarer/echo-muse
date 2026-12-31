package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View.MeasureSpec
import android.widget.TextView
import jp.nuits.echomuse.phone.PhoneCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], application = Application::class, qualifiers = "ja")
class PhonePanelTest {
    private val panel = PhonePanel(RuntimeEnvironment.getApplication()) { null }
    private val call = PhoneCall(PhoneCall.Stage.ACTIVE, "03-0000-0000", "見本 太郎", soundHere = true)

    private fun draw(call: PhoneCall = this.call): Bitmap {
        panel.show(call)
        panel.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
        panel.layout(0, 0, 960, 480)
        return Bitmap.createBitmap(960, 480, Bitmap.Config.ARGB_8888).also { panel.draw(Canvas(it)) }
    }

    private fun contrast(text: Int, background: Int) = (Color.luminance(text) + .05) / (Color.luminance(background) + .05)

    @Test fun everyStateOfACallHasTheSameBlueAndTextsThatCanBeRead() {
        val backgrounds = PhoneCall.Stage.entries.map { stage ->
            val background = draw(call.copy(stage = stage)).getPixel(5, 5)
            val texts = (0 until panel.childCount).map(panel::getChildAt).filterIsInstance<TextView>().filter { it.background == null }
            assertEquals(3, texts.size)
            texts.forEach { assertTrue("$stage ${it.text}", contrast(it.currentTextColor, background) >= 4.5) }
            background
        }
        assertEquals("that of the cards", setOf(DisasterPanel.BACKGROUND), backgrounds.toSet())
    }
}
