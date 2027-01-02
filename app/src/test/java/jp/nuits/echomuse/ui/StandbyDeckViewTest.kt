package jp.nuits.echomuse.ui

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.widget.ImageView
import jp.nuits.echomuse.service.DisasterPicture
import jp.nuits.echomuse.service.DisasterView
import jp.nuits.echomuse.service.NewsFlash
import jp.nuits.echomuse.service.Region
import jp.nuits.echomuse.service.SlideContent
import jp.nuits.echomuse.service.SlideEntry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
class StandbyDeckViewTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val chiyoda = Region("1000001", "東京都", "千代田区", "Tokyo", "Chiyoda", 35.694, 139.762)
    private val kanazawa = Region("9200000", "石川県", "金沢市", "Ishikawa", "Kanazawa", 36.561, 136.656)
    private var color = 0

    /** Each has a color of its own, because equal pictures never fade. */
    private fun card(view: DisasterView): Drawable =
        DisasterPicture(activity.resources, Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF000000.toInt() + ++color) }, view, emptyList())

    private fun rain(minutes: Int, region: Region = chiyoda) = card(DisasterView.Rainfall(region, null, minutes))

    @Test fun theTimesOfTheRadarChangeAtOnce() {
        val deck = StandbyDeckView(activity, {}, {}, {}, NoticeDetail(activity, {}, {}, {}, {}))
        activity.setContentView(deck)
        /** Shows it and returns the cards that are there right after that. */
        fun show(card: Drawable): List<Drawable> {
            deck.show(card)
            return (0 until deck.childCount).map(deck::getChildAt).filterIsInstance<CallPictureView>().filter { it.visibility == ImageView.VISIBLE && it.alpha > 0f }.map { it.drawable }
        }
        val news = card(DisasterView.News(NewsFlash("", Instant.EPOCH, listOf("a"))))
        assertEquals(listOf(news), show(news))
        // While another card fades in, the last one is still there.
        val now = rain(0)
        assertEquals(true, news in show(now))
        // Also in the middle of that, and in both directions.
        for (minutes in listOf(30, 60, 0, 30)) rain(minutes).let { assertEquals(listOf(it), show(it)) }
        // Newer data and another place are not another time.
        val newer = rain(30)
        assertEquals(true, show(newer).any { it !== newer })
        for (minutes in listOf(0, 60)) rain(minutes).let { assertEquals(listOf(it), show(it)) }
        val elsewhere = rain(0, kanazawa)
        assertEquals(true, show(elsewhere).any { it !== elsewhere })
    }

    @Test fun aFingerThatRestsTakesAPinnedCardOff() {
        val gone = mutableListOf<String>()
        val deck = StandbyDeckView(activity, {}, {}, {}, NoticeDetail(activity, {}, {}, {}, {}), unpin = { gone += it })
        activity.setContentView(deck)
        val hold = (0 until deck.childCount).map(deck::getChildAt).filterIsInstance<HoldButton>().single()
        assertEquals(android.view.View.GONE, hold.visibility)
        val page = PinPage(activity, Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888), SlideEntry("a", "A", Instant.EPOCH, Instant.EPOCH), SlideContent("{}", null, ByteArray(0)))
        deck.show(page)
        assertEquals(android.view.View.VISIBLE, hold.visibility)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(HoldButton.REST_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        fun touch(action: Int) = hold.onTouchEvent(android.view.MotionEvent.obtain(0, 0, action, 0f, 0f, 0))
        touch(android.view.MotionEvent.ACTION_DOWN)
        touch(android.view.MotionEvent.ACTION_UP)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(HoldButton.HOLD_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(emptyList<String>(), gone)
        touch(android.view.MotionEvent.ACTION_DOWN)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(HoldButton.HOLD_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(listOf("a"), gone)
        deck.show(rain(0))
        assertEquals(android.view.View.GONE, hold.visibility)
    }
}
