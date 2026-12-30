package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.View.MeasureSpec
import jp.nuits.echomuse.service.BubbleColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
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
class WaitingBubbleTest {
    private val bubbles = CaptionBubbles(RuntimeEnvironment.getApplication())
    private val reply = CaptionMessage("こんにちは。今日は何をしますか?", user = false)
    private val waiting = CaptionMessage("", user = true, waiting = true)

    private fun show(vararg messages: CaptionMessage, thinking: Boolean = false) {
        bubbles.show(messages.toList(), BubbleColor.BROWN.argb, thinking)
        bubbles.measure(MeasureSpec.makeMeasureSpec(622, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        bubbles.layout(0, 0, bubbles.measuredWidth, bubbles.measuredHeight)
        bubbles.draw(Canvas(Bitmap.createBitmap(622, maxOf(1, bubbles.height), Bitmap.Config.ARGB_8888)))
    }

    private fun View.edges() = listOf(top, right, bottom)

    @Test fun theBubbleStaysInItsPlaceWhenTheTextArrives() {
        show(reply)
        val before = bubbles.getChildAt(0).edges()
        show(reply, waiting)
        assertEquals(before, bubbles.getChildAt(0).edges())
        val dots = bubbles.getChildAt(1)
        val edges = dots.edges()
        val width = dots.width
        show(reply, CaptionMessage("近くの公園を教えて", user = true))
        assertSame(dots, bubbles.getChildAt(1))
        assertEquals(edges, dots.edges())
        assertTrue(dots.width > width)
        show(reply)
        assertEquals(1, bubbles.childCount)
        show(reply, waiting, thinking = true)
        assertEquals(3, bubbles.childCount)
        assertEquals("as large as the dots of Muse", dots.height, bubbles.getChildAt(2).height)
    }

    @Test fun anEmojiOfAnEarlierLineStillMoves() {
        val line = CaptionMessage("A", user = true)
        assertEquals(BadgePop.BADGE, badgePop(listOf(line, waiting), listOf(line.copy(reaction = "🎨"), waiting)))
        assertEquals(BadgePop.NONE, badgePop(listOf(line.copy(reaction = "🎨")), listOf(line.copy(reaction = "🎨"), waiting)))
    }
}
