package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper
import java.time.Duration
import java.util.concurrent.TimeUnit

/** The time goes on frame by frame here, so that a change also comes to its own end. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
class StandbyChangeTest {
    private lateinit var panel: FrameLayout
    private lateinit var ghost: ImageView
    private lateinit var muse: FrameLayout
    private lateinit var talk: TextView
    private lateinit var clock: View
    private lateinit var card: ImageView
    private lateinit var plain: View
    private lateinit var change: StandbyChange
    private var cards = false

    @Before fun build() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME))
        val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        panel = FrameLayout(activity)
        activity.setContentView(panel)
        ghost = ImageView(activity).apply { visibility = View.GONE }
        muse = FrameLayout(activity)
        talk = TextView(activity).apply { text = "Talk" }
        clock = View(activity)
        card = ImageView(activity).apply { setImageDrawable(BitmapDrawable(resources, Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888))) }
        plain = View(activity)
        for (view in listOf(card, plain, ghost, clock, muse)) panel.addView(view, FrameLayout.LayoutParams(300, 300))
        muse.addView(talk)
        change = StandbyChange(panel, ghost, muse, talk, listOf(StandbyChange.Part(clock, clock) { it.width.toFloat() }), listOf(card), listOf(plain))
        arrange()
        pass(100)
    }

    private fun arrange() {
        clock.layoutParams = if (cards) FrameLayout.LayoutParams(100, 50) else FrameLayout.LayoutParams(200, 100).apply { leftMargin = 40 }
        talk.layoutParams = if (cards) FrameLayout.LayoutParams(178, 54) else FrameLayout.LayoutParams(272, 60)
        talk.textSize = if (cards) 18f else 24f
        if (cards) talk.setPadding(10, 0, 14, 0) else talk.setPadding(20, 0, 26, 0)
        card.visibility = if (cards) View.VISIBLE else View.GONE
        plain.visibility = if (cards) View.GONE else View.VISIBLE
    }

    private fun turn(night: Boolean = false, quick: Boolean = false) {
        change.picture(cards)
        cards = !cards
        arrange()
        change.start(cards, night, quick)
    }

    private fun pass(ms: Long) = repeat((ms / FRAME).toInt()) { ShadowLooper.idleMainLooper(FRAME, TimeUnit.MILLISECONDS) }

    /** Everything is where it belongs, and nothing of the old screen is left. */
    private fun assertDone() {
        assertFalse(change.running)
        assertEquals(View.GONE, ghost.visibility)
        val shown = if (cards) card else plain
        assertEquals(View.VISIBLE, shown.visibility)
        assertEquals(1f, shown.alpha)
        // Adding 0 turns -0 into 0.
        for (view in listOf(clock, talk, muse)) assertEquals(listOf(1f, 0f, 0f, 0f), listOf(view.scaleX, view.translationX, view.translationY, view.rotation).map { it + 0f })
        assertEquals(if (cards) 178 to 54 else 272 to 60, talk.layoutParams.width to talk.layoutParams.height)
        assertEquals(if (cards) 10 to 14 else 20 to 26, talk.paddingLeft to talk.paddingRight)
    }

    @Test fun comesToItsEnd() {
        for ((night, quick, ms) in listOf(Triple(false, false, 2100L), Triple(true, false, 2600L), Triple(false, true, 700L), Triple(true, true, 700L))) {
            repeat(2) {
                turn(night, quick)
                pass(ms - 100)
                assertTrue(change.running)
                pass(200)
                assertDone()
            }
        }
    }

    @Test fun canTurnBackAtAnyTime() {
        for (ms in listOf(0L, 16L, 320L, 1000L, 1584L, 1616L, 2080L)) {
            repeat(3) {
                turn()
                pass(ms)
            }
            pass(2200)
            assertDone()
        }
    }

    /** As when a call or the settings open. */
    @Test fun canBeSettledAtOnce() {
        for (ms in listOf(0L, 320L, 1800L, 2200L)) {
            turn()
            pass(ms)
            change.settle()
            assertDone()
            change.settle()
            pass(2200)
            assertDone()
        }
    }

    private val frame = Rect(10, 0, 250, 300)
    private val ends = mutableListOf<Boolean?>()

    /** From the screen without a card. What [then] does with a change that did not arrive is what MainActivity does: the old screen comes back. */
    private fun bring(side: Int) {
        ends.clear()
        change.picture(cards)
        cards = true
        arrange()
        change.hold(frame, side) { arrived ->
            ends += arrived
            if (arrived != true) {
                cards = false
                arrange()
            }
        }
    }

    /** 1 when the card is a whole frame away, 0 when it is at its place. */
    private fun away(side: Int) = card.translationX * side / frame.width()

    /** The card is seen in the frame only, and comes from the [side]. */
    private fun assertClipped(side: Int) {
        assertTrue(card.translationX * side >= 0f)
        assertEquals(frame, Rect(card.clipBounds!!).apply { offset(card.translationX.toInt(), 0) })
    }

    /** Lets time pass, and looks at every frame. */
    private fun passClipped(side: Int, ms: Long) = repeat((ms / FRAME).toInt()) {
        pass(FRAME)
        if (change.running) assertClipped(side)
    }

    private fun assertEnded() {
        assertDone()
        assertEquals(0f, card.translationX + 0f)
        assertNull(card.clipBounds)
    }

    @Test fun cardComesFromItsSide() {
        for (side in listOf(1, -1)) {
            bring(side)
            assertTrue(change.running)
            assertEquals(View.VISIBLE, ghost.visibility)
            assertEquals(View.VISIBLE, card.visibility)
            assertEquals(1f, away(side))
            assertClipped(side)
            change.drag(.5f)
            passClipped(side, 200)
            assertEquals(.5f, away(side))
            change.drag(.25f)
            passClipped(side, 100)
            assertEquals(.75f, away(side))
            change.drag(1f)
            passClipped(side, 100)
            assertEquals(0f, away(side) + 0f)
            assertTrue(change.running)
            assertClipped(side)
            change.settle()
            assertEnded()
        }
    }

    /** Muse beside the card, left or right of the middle of the [frame]. */
    private fun museOn(right: Boolean) {
        muse.layoutParams = FrameLayout.LayoutParams(300, 300).apply { leftMargin = if (right) 150 else -150 }
    }

    /** The alpha of the card at the shares of the way. */
    private fun fading(side: Int): List<Float> {
        bring(side)
        return listOf(.25f, .5f, .75f, 1f).map { share ->
            change.drag(share)
            passClipped(side, 200)
            assertEquals(share, 1 - away(side), .001f)
            assertEquals(View.VISIBLE, card.visibility)
            card.alpha
        }
    }

    @Test fun fromTheSideOfMuseTheCardAppearsLate() {
        for (right in listOf(true, false)) {
            museOn(right)
            for (side in listOf(1, -1)) {
                val alpha = fading(side)
                if ((side == 1) == right) {
                    assertTrue("$right $side: $alpha", alpha.take(3).all { it in .05f..0.3f })
                    assertEquals(alpha.take(3), alpha.take(3).sorted())
                    assertTrue("$right $side: $alpha", alpha[2] > alpha[0])
                    assertEquals(1f, alpha[3])
                } else assertEquals(listOf(1f, 1f, 1f, 1f), alpha)
                change.release(true)
                passClipped(side, 500)
                assertEquals(listOf<Boolean?>(true), ends)
                assertEnded()
                assertEquals(1f, card.alpha)
                turn(quick = true)
                pass(800)

                fading(side)
                change.drag(.75f)
                passClipped(side, 200)
                change.release(false)
                passClipped(side, 500)
                assertEquals(listOf<Boolean?>(false), ends)
                assertEnded()
                assertEquals(1f, card.alpha)

                for (settles in listOf<() -> Unit>(change::settle, { change.picture(true) })) {
                    bring(side)
                    change.drag(.75f)
                    pass(200)
                    settles()
                    assertEquals(listOf<Boolean?>(null), ends)
                    assertEnded()
                    assertEquals(1f, card.alpha)
                }
            }
        }
    }

    @Test fun arrives() {
        for (side in listOf(1, -1)) {
            bring(side)
            change.drag(1f)
            passClipped(side, 200)
            change.release(true)
            passClipped(side, 500)
            assertEquals(listOf<Boolean?>(true), ends)
            assertTrue(cards)
            assertEnded()
            turn(quick = true)
            pass(800)
            assertDone()
        }
    }

    @Test fun goesBackHalfway() {
        for (side in listOf(1, -1)) {
            bring(side)
            change.drag(.5f)
            passClipped(side, 200)
            change.release(false)
            passClipped(side, 500)
            assertEquals(listOf<Boolean?>(false), ends)
            assertFalse(cards)
            assertEnded()
        }
    }

    @Test fun settlesInTheMiddleOnce() {
        // Before a finger, with a finger, and on the way after it.
        val steps = listOf<() -> Unit>({}, { change.drag(.5f); pass(48) }, { change.drag(.5f); pass(200); change.release(true); pass(48) })
        for (side in listOf(1, -1)) {
            for (step in steps) {
                bring(side)
                step()
                assertTrue(change.running)
                change.settle()
                assertEquals(listOf<Boolean?>(null), ends)
                assertFalse(cards)
                assertEnded()
                change.settle()
                change.drag(1f)
                change.release(true)
                pass(800)
                assertEquals(listOf<Boolean?>(null), ends)
                assertEnded()
            }
        }
    }

    @Test fun releaseBeforeTheCatchUpDoesNotJump() {
        for (arrives in listOf(false, true)) {
            val side = -1
            bring(side)
            change.drag(1f)
            passClipped(side, 48)
            val before = card.translationX
            assertTrue(away(side) in 0.01f..0.99f)
            change.release(arrives)
            assertEquals(before, card.translationX)
            assertClipped(side)
            val way = mutableListOf(away(side))
            repeat(40) {
                pass(FRAME)
                if (change.running) way.add(away(side))
            }
            // A catch-up that went on would pull the other way.
            assertEquals(way.sorted().let { if (arrives) it.reversed() else it }, way)
            assertEquals(listOf<Boolean?>(arrives), ends)
            assertEnded()
        }
    }

    /** As when the night begins while a finger holds the card: MainActivity lets the card arrive, and takes a picture of the screen on its way. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun aPictureOnTheWayHasTheCardInItsFrameOnly() {
        card.setBackgroundColor(Color.RED)
        for (side in listOf(1, -1)) {
            bring(side)
            change.drag(.3f)
            pass(200)
            change.release(true)
            change.picture(true)
            val image = (ghost.drawable as BitmapDrawable).bitmap
            val seen = (0 until image.width).filter { x -> (0 until image.height).any { y -> Color.alpha(image.getPixel(x, y)) > 0 } }
            assertTrue("the card can be seen", seen.isNotEmpty())
            assertTrue("seen in ${seen.first()}..${seen.last()}, outside of $frame", seen.all { it in frame.left until frame.right })
        }
    }

    private companion object {
        const val FRAME = 16L
    }
}
