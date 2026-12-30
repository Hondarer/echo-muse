package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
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

    private companion object {
        const val FRAME = 16L
    }
}
