package jp.nuits.echomuse.ui

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import jp.nuits.echomuse.phone.Dial
import jp.nuits.echomuse.phone.DialActions
import jp.nuits.echomuse.phone.PhoneCall
import jp.nuits.echomuse.phone.PhoneContact
import jp.nuits.echomuse.service.DisasterPicture
import jp.nuits.echomuse.service.DisasterView
import jp.nuits.echomuse.service.MusePictures
import jp.nuits.echomuse.service.Outlook
import jp.nuits.echomuse.service.PagePicture
import jp.nuits.echomuse.service.Region
import jp.nuits.echomuse.service.RegionWarnings
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.io.File
import java.time.Duration
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], application = Application::class, qualifiers = "ja-w960dp-h480dp-land-mdpi")
class CardSlideTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val touched = mutableListOf<String?>()
    private var closed = 0
    private val actions = object : DialActions {
        override val ready = true
        override fun dial(number: String) = true
        override fun name(number: String, then: (String) -> Unit) = then("")
        override fun contacts(then: (List<PhoneContact>) -> Unit) = then(emptyList())
    }
    private val deck = StandbyDeckView(
        activity, { touched += it }, {}, {}, NoticeDetail(activity, {}, {}, {}, {}), dial = { actions }, closeDial = { closed++ },
    )
    private val summary = Card(Color.RED, 0)
    private val page = Card(Color.BLUE, 1)

    init {
        // Otherwise an animation is at its end at once.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(10))
        activity.setContentView(FrameLayout(activity).apply {
            clipChildren = false
            setBackgroundColor(Color.WHITE)
            addView(deck, FrameLayout.LayoutParams(StandbyDeckView.WIDTH, 480).apply { leftMargin = LEFT })
        })
        arrange()
    }

    private inner class Card(color: Int, override val depth: Int) : PagePicture(activity.resources, Bitmap.createBitmap(MusePictures.WIDTH, MusePictures.HEIGHT, Bitmap.Config.ARGB_8888).apply {
        eraseColor(color)
        setHasAlpha(false)
        density = Bitmap.DENSITY_NONE
    }, listOf(RectF(0f, 0f, 88f, 72f) to "up")) {
        override fun facts(japanese: Boolean) = JSONObject()
    }

    private fun arrange() = (deck.parent as View).run {
        measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
        layout(0, 0, 960, 480)
    }

    private fun idle(ms: Long) = repeat((ms / 10).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10)) }

    private fun open(card: PagePicture, from: Drawable) {
        card.openedFrom(from)
        deck.show(card)
    }

    private fun screen(name: String = ""): Bitmap {
        arrange()
        val shot = Bitmap.createBitmap(960, 480, Bitmap.Config.ARGB_8888)
        (deck.parent as View).draw(Canvas(shot))
        System.getenv("SLIDE_OUT")?.takeIf { name.isNotEmpty() }?.let { out -> File(out, "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        return shot
    }

    /** The colors at the left and right end of the card. */
    private fun ends(name: String = "") = screen(name).let { it.getPixel(LEFT + 5, 200) to it.getPixel(LEFT + MusePictures.WIDTH - 5, 200) }

    private fun View.all(): List<View> = listOf(this) + if (this is ViewGroup) (0 until childCount).flatMap { getChildAt(it).all() } else emptyList()
    private inline fun <reified T : View> find() = deck.all().filterIsInstance<T>().first()

    @Test fun aPageComesFromTheRightAndTheSummaryFromTheLeft() {
        deck.show(summary)
        val still = screen()
        open(page, summary)
        idle(MIDDLE)
        assertEquals(Color.RED to Color.BLUE, ends("forward"))
        // Nothing leaves the frame.
        val moving = screen()
        for (x in listOf(LEFT - 20, LEFT + MusePictures.WIDTH + 12)) assertEquals("$x", still.getPixel(x, 200), moving.getPixel(x, 200))
        idle(CardSlide.SLIDE_MS)
        assertEquals(Color.BLUE to Color.BLUE, ends())
        open(summary, page)
        idle(MIDDLE)
        assertEquals(Color.RED to Color.BLUE, ends("back"))
        idle(CardSlide.SLIDE_MS)
        assertTrue(still.sameAs(screen()))
    }

    @Test fun theOutlookIsBehindTheWarnings() {
        val region = Region("1000001", "東京都", "千代田区", "Tokyo", "Chiyoda", 35.694, 139.762)
        fun picture(color: Int, view: DisasterView) = DisasterPicture(activity.resources, Card(color, 0).bitmap, view, listOf(RectF(0f, 0f, 88f, 72f) to "up"))
        val warnings = picture(Color.GREEN, DisasterView.Warnings(region, RegionWarnings("", Instant.EPOCH, emptyList())))
        val outlook = picture(Color.YELLOW, DisasterView.Hours(region, Outlook("", Instant.EPOCH, emptyList(), emptyList())))
        deck.show(summary)
        for ((from, to, colors) in listOf(
            Triple(summary, warnings, Color.RED to Color.GREEN), Triple(warnings, outlook, Color.GREEN to Color.YELLOW),
            Triple(outlook, warnings, Color.GREEN to Color.YELLOW), Triple(warnings, summary, Color.RED to Color.GREEN),
        )) {
            open(to, from)
            idle(MIDDLE)
            assertEquals(colors, ends())
            idle(CardSlide.SLIDE_MS)
        }
    }

    @Test fun allOthersFade() {
        deck.show(summary)
        for (card in listOf(page, Card(Color.GREEN, 1))) {
            // It came by itself, or in the place of the card that was pressed.
            if (card !== page) card.openedFrom(summary)
            deck.show(card)
            idle(MIDDLE)
            ends().let { (left, right) -> assertEquals(left, right) }
            idle(1_000)
        }
        val other = Card(Color.YELLOW, 1)
        val before = Card(Color.CYAN, 1).also(deck::show)
        idle(1_000)
        open(other, before)
        idle(MIDDLE)
        ends().let { (left, right) -> assertEquals(left, right) }
    }

    @Test fun aTouchOrAnotherCardEndsIt() {
        deck.show(summary)
        open(page, summary)
        idle(MIDDLE)
        val start = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(start, start + 20, action, 20f, 40f, 0).let { deck.dispatchTouchEvent(it); it.recycle() }
        assertEquals(Color.BLUE to Color.BLUE, ends())
        assertEquals(listOf(null, "up"), touched)

        open(summary, page)
        idle(MIDDLE)
        deck.show(Card(Color.GREEN, 1))
        idle(1_000)
        assertEquals(Color.GREEN to Color.GREEN, ends())
        deck.show(null)
        assertEquals(Color.WHITE to Color.WHITE, ends())
    }

    @Test fun theCardForCallingMovesToo() {
        deck.show(summary)
        val still = screen()
        val dial = find<DialCard>()
        deck.showDial(Dial.Keypad, watched = true)
        arrange()
        idle(MIDDLE)
        ends("dial").let { (left, right) -> assertEquals(Color.RED, left); assertFalse(right == Color.RED) }
        idle(CardSlide.SLIDE_MS)
        assertFalse(ends().first == Color.RED)
        assertTrue(deck.phoneBack())
        assertEquals(1, closed)
        deck.showDial(null, watched = true)
        idle(MIDDLE)
        ends("dial-back").let { (left, right) -> assertEquals(Color.RED, left); assertFalse(right == Color.RED) }
        idle(CardSlide.SLIDE_MS)
        assertEquals(View.GONE, dial.visibility)
        assertTrue(still.sameAs(screen()))
    }

    @Test fun aCallAndWhatClosesByItselfDoNotMove() {
        deck.show(summary)
        deck.showDial(Dial.Keypad, watched = true)
        idle(MIDDLE)
        deck.showPhone(PhoneCall(PhoneCall.Stage.RINGING, "050-0000-0000"), null, null)
        assertEquals(0f, find<DialCard>().translationX, 0f)
        deck.showPhone(null, null, null)
        deck.showDial(null, watched = true)
        assertEquals(View.GONE, find<DialCard>().visibility)
        assertEquals(Color.RED to Color.RED, ends())
        // After a call with Muse, the card is there at once.
        deck.showDial(Dial.Keypad, watched = false)
        assertEquals(0f, find<DialCard>().translationX, 0f)
    }

    private companion object {
        const val LEFT = 206
        const val MIDDLE = CardSlide.SLIDE_MS / 2
    }
}
