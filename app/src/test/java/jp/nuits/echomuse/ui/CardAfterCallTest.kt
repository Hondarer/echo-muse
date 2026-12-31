package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import jp.nuits.echomuse.service.CallPhase
import jp.nuits.echomuse.service.EchoMuseUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "ja-w960dp-h480dp-land-mdpi")
class CardAfterCallTest {
    /** Only its views, because Robolectric cannot unlock the screen as [MainActivity.onCreate] does. */
    private val activity = Robolectric.buildActivity(MainActivity::class.java).get().also {
        MainActivity::class.java.getDeclaredMethod("buildLayout").apply { isAccessible = true }.invoke(it)
    }
    private val render = MainActivity::class.java.getDeclaredMethod("renderState", EchoMuseUiState::class.java).apply { isAccessible = true }
    private val ready = EchoMuseUiState(hasSdkToken = true, isPaired = true, museName = "もふこ")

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
}
