package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import jp.nuits.echomuse.service.CallPhase
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.ScrolledPicture
import jp.nuits.echomuse.service.ScrolledRows
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "ja-w960dp-h480dp-land-mdpi")
class CardAfterCallTest {
    /** Only its views, because Robolectric cannot unlock the screen as [MainActivity.onCreate] does. */
    private val activity = Robolectric.buildActivity(MainActivity::class.java).get().also {
        MainActivity::class.java.getDeclaredMethod("buildLayout").apply { isAccessible = true }.invoke(it)
    }
    private val render = MainActivity::class.java.getDeclaredMethod("renderState", EchoMuseUiState::class.java).apply { isAccessible = true }
    private val ready = EchoMuseUiState(hasSdkToken = true, isPaired = true, museName = "もふこ", starting = false)

    private fun card(color: Int) = BitmapDrawable(activity.resources, Bitmap.createBitmap(740, 364, Bitmap.Config.ARGB_8888).apply { eraseColor(color) })

    private fun View.pictures(): List<CallPictureView> = when (this) {
        is CallPictureView -> listOf(this)
        is ViewGroup -> (0 until childCount).filter { getChildAt(it).visibility == View.VISIBLE }.flatMap { getChildAt(it).pictures() }
        else -> emptyList()
    }

    /** The only picture on the screen, with its place. */
    private fun only(st: EchoMuseUiState): Pair<Drawable?, Pair<Float, Float>> {
        render.invoke(activity, st)
        val root = activity.window.decorView
        root.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
        root.layout(0, 0, 960, 480)
        val view = root.pictures().single()
        assertEquals(1f, view.alpha)
        val chain = generateSequence<View>(view) { it.parent as? View }.toList()
        return view.drawable to (chain.sumOf { it.x.toDouble() }.toFloat() to chain.sumOf { it.y.toDouble() }.toFloat())
    }

    @Test fun theCardOfACallStaysAsItIs() {
        val old = card(0xFF112233.toInt())
        val panel = card(0xFF445566.toInt())
        val walk = MainActivity::class.java.getDeclaredField("walk").apply { isAccessible = true }.get(activity) as StandbyMotion
        for (mirrored in listOf(false, true)) {
            only(ready.copy(standbyCard = old, cardArrived = true))
            // The avatar had changed sides before the call.
            StandbyMotion::class.java.getDeclaredField("left").apply { isAccessible = true }.setBoolean(walk, mirrored)
            StandbyMotion::class.java.getDeclaredMethod("step", Float::class.java, Float::class.java, Float::class.java, Float::class.java, List::class.java)
                .apply { isAccessible = true }.invoke(walk, if (mirrored) 1f else 0f, 1f, 0f, 0f, emptyList<View>())
            val (inCall, there) = only(ready.copy(callPhase = CallPhase.SPEAKING, callPicture = panel))
            assertSame(panel, inCall)
            val (after, here) = only(ready.copy(standbyCard = panel, cardArrived = true))
            assertSame(panel, after)
            assertEquals(there, here)
        }
    }

    /** A list that is 1000 longer than its room. */
    private fun list(): ScrolledPicture {
        val rows = ScrolledRows(16, 80f, 0f, 60f, 340f, Color.BLACK, open = { row, offset -> "row $row at ${offset.toInt()}" }) {}
        return object : ScrolledPicture(activity.resources, Bitmap.createBitmap(740, 364, Bitmap.Config.ARGB_8888).apply { density = Bitmap.DENSITY_NONE }, emptyList(), rows) {
            override fun facts(japanese: Boolean) = JSONObject()
        }
    }

    private val start = SystemClock.uptimeMillis()

    /** A finger on the screen, in the middle of the card. Android passes it on from the root, also when the screen changes below it. */
    private fun finger(action: Int, y: Float, after: Long) = activity.window.decorView.dispatchTouchEvent(MotionEvent.obtain(start, start + after, action, 500f, y, 0))

    private fun drawn() = Canvas(Bitmap.createBitmap(960, 480, Bitmap.Config.ARGB_8888)).also { activity.window.decorView.draw(it) }

    @Test fun aListStaysWhereItWasAndScrollsOn() {
        val list = list()
        val call = ready.copy(callPhase = CallPhase.SPEAKING, callPicture = list)
        val standby = ready.copy(standbyCard = list, cardArrived = true)
        only(call)
        list.scrollTo(300f)
        only(standby)
        assertEquals(300f, list.offset)
        // A new finger.
        finger(MotionEvent.ACTION_DOWN, 300f, 0)
        finger(MotionEvent.ACTION_MOVE, 200f, 100)
        finger(MotionEvent.ACTION_MOVE, 200f, 900)
        finger(MotionEvent.ACTION_UP, 200f, 1_000)
        assertEquals(400f, list.offset, 1f)
    }

    @Test fun aFingerOnTheListScrollsOnThroughTheEndOfTheCall() {
        val list = list()
        only(ready.copy(callPhase = CallPhase.SPEAKING, callPicture = list))
        finger(MotionEvent.ACTION_DOWN, 300f, 0)
        finger(MotionEvent.ACTION_MOVE, 250f, 100)
        assertEquals(50f, list.offset, 1f)
        only(ready.copy(standbyCard = list, cardArrived = true))
        finger(MotionEvent.ACTION_MOVE, 200f, 200)
        assertEquals(100f, list.offset, 1f)
    }

    @Test fun aListThatStillMovesGoesOnMoving() {
        for (endsFirst in listOf(false, true)) {
            val list = list()
            only(ready.copy(callPhase = CallPhase.SPEAKING, callPicture = list))
            finger(MotionEvent.ACTION_DOWN, 300f, 0)
            for (i in 1..5) finger(MotionEvent.ACTION_MOVE, 300f - 20 * i, 10L * i)
            if (endsFirst) only(ready.copy(standbyCard = list, cardArrived = true))
            finger(MotionEvent.ACTION_UP, 180f, 60)
            only(ready.copy(standbyCard = list, cardArrived = true))
            val released = list.offset
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            drawn()
            assertTrue("$endsFirst: $released to ${list.offset}", list.offset > released + 20)
            // A touch stops it.
            finger(MotionEvent.ACTION_DOWN, 300f, 500)
            val held = list.offset
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            drawn()
            assertEquals(held, list.offset)
            finger(MotionEvent.ACTION_CANCEL, 300f, 600)
        }
    }
}
