package jp.nuits.echomuse.ui

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.SoundEffectConstants
import android.view.View
import jp.nuits.echomuse.service.DisasterPicture
import jp.nuits.echomuse.service.DisasterView
import jp.nuits.echomuse.service.NewsFlash
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
class CallPictureViewTest {
    private val events = mutableListOf<String>()

    /** Android plays the sounds of a view through the root of its window. */
    private fun View.listenToSounds() {
        val info = View::class.java.getDeclaredField("mAttachInfo").apply { isAccessible = true }.get(this)!!
        val callbacks = info.javaClass.getDeclaredField("mRootCallbacks").apply { isAccessible = true }
        callbacks.set(info, Proxy.newProxyInstance(javaClass.classLoader, arrayOf(callbacks.type)) { _, method, args ->
            if (method.name == "playSoundEffect") events += "sound ${args[0]}"
            if (method.returnType == Boolean::class.java) false else null
        })
    }

    @Test fun buttonsInAPictureClickLikeOthers() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = CallPictureView(activity).apply {
            open = { events += it }
            touched = { events += "touched" }
            setImageDrawable(DisasterPicture(resources, Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888), DisasterView.News(NewsFlash("", Instant.EPOCH, listOf("a"))), listOf(RectF(0f, 0f, 50f, 50f) to "weather")))
        }
        activity.setContentView(view)
        val room = 2 * CallPictureView.ROOM
        view.measure(View.MeasureSpec.makeMeasureSpec(200 + room, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(100 + room, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 200 + room, 100 + room)
        view.listenToSounds()
        fun tap(x: Float, y: Float): List<String> {
            events.clear()
            val now = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                view.onTouchEvent(MotionEvent.obtain(now, now, action, CallPictureView.ROOM + x, CallPictureView.ROOM + y, 0))
            }
            return events.toList()
        }
        assertEquals(listOf("touched", "sound ${SoundEffectConstants.CLICK}", "weather"), tap(20f, 20f))
        // Nothing is there to press.
        assertEquals(listOf("touched"), tap(150f, 80f))
    }
}
