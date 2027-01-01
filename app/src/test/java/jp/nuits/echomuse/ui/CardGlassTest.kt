package jp.nuits.echomuse.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardGlassTest {
    private fun brightness(color: Int) = .2126 * Color.red(color) + .7152 * Color.green(color) + .0722 * Color.blue(color)

    @Test fun `is about as dark with any scenery`() {
        for (color in listOf(Color.WHITE, 0xFF3070C0.toInt(), Color.YELLOW, 0xFF0A2447.toInt())) {
            val glass = CardGlass.of(ColorDrawable(color)).getPixel(100, 60)
            assertEquals(Integer.toHexString(color), 33.0, brightness(glass), 3.0)
        }
    }

    @Test fun `shows a little of the color behind it`() {
        val glass = CardGlass.of(ColorDrawable(0xFF0000A0.toInt())).getPixel(100, 60)
        assertTrue(Integer.toHexString(glass), Color.blue(glass) - Color.red(glass) in 10..40)
    }

    @Test fun `stays with the scenery when the card moves`() {
        val image = Bitmap.createBitmap(CardGlass.WIDTH, CardGlass.HEIGHT, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.BLUE)
        Canvas(image).drawRect(400f, 0f, 1094f, 548f, DisasterPanel.fill(Color.RED))
        val glass = CardGlass().apply { show(image) }
        fun at(x: Int) = Bitmap.createBitmap(740, 364, Bitmap.Config.ARGB_8888).also { glass.draw(Canvas(it), RectF(0f, 0f, 740f, 364f)) }.getPixel(x, 100)
        glass.move(206f, -12f)
        assertEquals(listOf(Color.BLUE, Color.RED), listOf(at(180), at(184)))
        glass.move(14f, -122f)
        assertEquals(listOf(Color.BLUE, Color.RED), listOf(at(262), at(266)))
    }
}
