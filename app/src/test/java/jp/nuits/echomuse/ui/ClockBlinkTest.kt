package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.Color
import android.text.Layout
import android.text.Spanned
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], application = Application::class)
class ClockBlinkTest {
    private fun paint() = TextPaint().apply {
        color = Color.WHITE
        textSize = 144f
        setShadowLayer(3f, 0f, 1f, Color.BLACK)
    }

    @Test fun isOnForTheFirstHalfOfEachSecond() {
        val second = 1_767_225_600_000L
        assertEquals(ClockBlink.Phase(true, 500), ClockBlink.at(second))
        assertEquals(ClockBlink.Phase(true, 1), ClockBlink.at(second + 499))
        assertEquals(ClockBlink.Phase(false, 500), ClockBlink.at(second + 500))
        assertEquals(ClockBlink.Phase(false, 1), ClockBlink.at(second + 999))
        assertEquals(ClockBlink.Phase(true, 500), ClockBlink.at(second + 1000))
    }

    @Test fun changesAlsoAfterAWaitThatEndsALittleEarly() {
        val second = 1_767_225_600_000L
        assertEquals(ClockBlink.Phase(false, 500), ClockBlink.after(true, second + 500))
        assertEquals(ClockBlink.Phase(false, 501), ClockBlink.after(true, second + 499))
        assertEquals(ClockBlink.Phase(true, 502), ClockBlink.after(false, second + 998))
        // After the time has been set, the wall clock counts again.
        assertEquals(ClockBlink.Phase(true, 300), ClockBlink.after(true, second + 200))
        assertEquals(ClockBlink.Phase(true, 300), ClockBlink.after(false, second + 200))
    }

    @Test fun hidesTheColonWithItsShadow() {
        val span = ColonSpan()
        span.on = false
        val paint = paint()
        span.updateDrawState(paint)
        assertEquals(Color.TRANSPARENT, paint.color)
        assertEquals(0f, paint.shadowLayerRadius)
    }

    @Test fun leavesTheColonAsItIsWhenOn() {
        val paint = paint()
        ColonSpan().updateDrawState(paint)
        assertEquals(Color.WHITE, paint.color)
        assertEquals(listOf(3f, 0f, 1f), listOf(paint.shadowLayerRadius, paint.shadowLayerDx, paint.shadowLayerDy))
        assertEquals(Color.BLACK, paint.shadowLayerColor)
    }

    @Test fun keepsTheWidthOfTheClock() {
        val span = ColonSpan()
        assertFalse(MetricAffectingSpan::class.java.isInstance(span))
        val time = span.mark("12:34")
        assertEquals(2 to 3, (time as Spanned).run { getSpanStart(span) to getSpanEnd(span) })
        val plain = Layout.getDesiredWidth("12:34", paint())
        val on = Layout.getDesiredWidth(time, paint())
        span.on = false
        val off = Layout.getDesiredWidth(time, paint())
        assertEquals(listOf(plain, plain), listOf(on, off))
    }
}
