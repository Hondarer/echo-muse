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
import jp.nuits.echomuse.phone.CallerCheck
import jp.nuits.echomuse.phone.Dial
import jp.nuits.echomuse.phone.DialActions
import jp.nuits.echomuse.phone.PhoneCall
import jp.nuits.echomuse.phone.PhoneContact
import jp.nuits.echomuse.service.CardKind
import jp.nuits.echomuse.service.CardSettings
import jp.nuits.echomuse.service.DisasterPicture
import jp.nuits.echomuse.service.DisasterView
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.MusePictures
import jp.nuits.echomuse.service.Outlook
import jp.nuits.echomuse.service.PagePicture
import jp.nuits.echomuse.service.Region
import jp.nuits.echomuse.service.RegionWarnings
import jp.nuits.echomuse.service.StandbyCard
import jp.nuits.echomuse.service.StandbyDeck
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        override fun photo(number: String, then: (Bitmap?) -> Unit) = then(null)
        override fun contacts(then: (List<PhoneContact>) -> Unit) = then(emptyList())
        override fun check(number: String, then: (CallerCheck) -> Unit) = {}
    }
    private var loads = true
    private var late = {}
    private var gone = false
    private val went = mutableListOf<Drawable>()
    private var following: Drawable? = null
    private val passed = mutableListOf<Drawable>()
    private val asked = mutableListOf<Pair<Drawable?, Boolean>>()
    private val origins = mutableListOf<Drawable?>()
    /** There is no card beside the standby screen without a card. */
    private var noCard = false
    private val beside = object : CardsBeside {
        private var onward = false
        override fun load(from: Drawable?, onward: Boolean, show: (Drawable?) -> Unit) {
            this.onward = onward
            asked += from to onward
            // The summary is the first card.
            val card = if (from == null && noCard) null else if (onward) following else summary.takeIf { it !== from }
            if (loads) show(card) else late = { show(card) }
        }
        override fun go(from: Drawable?, to: Drawable) = !gone.also { origins += from; (if (onward) passed else went) += to }
    }
    private val deck = StandbyDeckView(
        activity, { touched += it }, {}, {}, NoticeDetail(activity, {}, {}, {}, {}), dial = { actions }, closeDial = { closed++ }, cards = beside,
    )
    private val summary by lazy { Card(Color.RED, 0) }
    private val page by lazy { Card(Color.BLUE, 1) }

    private var plainReady = true
    private var bringing = true
    private var holding = true
    private var plainPressed = 0
    private val brought = mutableListOf<Pair<Drawable, Int>>()
    private val dragged = mutableListOf<Float>()
    private val released = mutableListOf<Boolean>()
    /** The standby screen without a card, in front of the cards. */
    private val plain by lazy {
        PlainStandby(activity, beside, { plainReady }, { card, side -> brought += card to side; bringing }, { dragged += it }, { holding }, { released += it }).also {
            // A button in it, such as those of the music.
            it.addView(View(activity).apply { setOnClickListener { plainPressed++ } }, FrameLayout.LayoutParams(200, 100).apply { leftMargin = 500; topMargin = 360 })
            (deck.parent as FrameLayout).addView(it, FrameLayout.LayoutParams(960, 480))
            // [StandbyMotion] moves it a little all the time.
            it.translationX = 4f
            arrange()
        }
    }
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
        density = Bitmap.DENSITY_NONE
    }, if (depth == 0) emptyList() else listOf(RectF(0f, 0f, 88f, 72f) to "up")) {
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

    @Test fun theBackgroundAndTheShadowStandStillWhileTheContentMoves() {
        fun Bitmap.edges() = listOf(LEFT + 5, LEFT + 370, LEFT + MusePictures.WIDTH - 5, LEFT + MusePictures.WIDTH + 12).map { getPixel(it, 200) }
        val first = Card(Color.TRANSPARENT, 0)
        // Two that look the same would not move.
        val second = Card(Color.TRANSPARENT, 1).apply { bitmap.setPixel(300, 300, Color.BLUE) }
        deck.show(first)
        val still = screen().edges()
        assertEquals(List(3) { DisasterPanel.BACKGROUND }, still.take(3))
        open(second, first)
        idle(MIDDLE)
        assertEquals(View.VISIBLE, find<CardFrame>().visibility)
        assertEquals(still, screen().edges())
        idle(CardSlide.SLIDE_MS)
        assertEquals(View.GONE, find<CardFrame>().visibility)
        assertEquals(still, screen().edges())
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

    /** Moves a finger over [view] by [right] and [down] in ten steps of [step] ms, and lifts it if it is [up]. */
    private fun swipe(view: View, right: Float, down: Float = 0f, step: Long = 20, x: Float = 100f, y: Float = 200f, up: Boolean = true, rest: Long = 200) {
        val start = SystemClock.uptimeMillis()
        val at = IntArray(2).also(view::getLocationInWindow)
        fun send(action: Int, share: Float) = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, at[0] + x + right * share, at[1] + y + down * share, 0).let {
            it.offsetLocation(-at[0].toFloat(), -at[1].toFloat())
            view.dispatchTouchEvent(it)
            it.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 0f)
        for (i in 1..10) { idle(step); send(MotionEvent.ACTION_MOVE, i / 10f) }
        idle(rest)
        if (up) send(MotionEvent.ACTION_UP, 1f)
    }

    @Test fun aSwipeToTheRightLeadsToTheCardBefore() {
        deck.show(page)
        val still = screen()
        swipe(deck, 300f, up = false)
        assertEquals("both follow the finger", Color.RED to Color.BLUE, ends("swipe"))
        assertTrue("nothing is decided yet", went.isEmpty())
        MotionEvent.obtain(0, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, 0f, 0f, 0).let(deck::dispatchTouchEvent)
        idle(400)
        assertTrue(still.sameAs(screen()))
        // Not far enough, or back again.
        swipe(deck, 130f)
        idle(400)
        assertTrue(went.isEmpty())
        assertTrue(still.sameAs(screen()))
        assertTrue("a swipe presses nothing", touched.all { it == null })

        swipe(deck, 400f)
        assertEquals(listOf<Drawable>(summary), went)
        // The state of the app follows.
        deck.show(summary)
        assertEquals("it goes on from the finger", Color.RED to Color.BLUE, ends())
        idle(400)
        assertEquals(Color.RED to Color.RED, ends())
        swipe(deck, 400f)
        idle(400)
        assertEquals("nothing is before it", 1, went.size)
    }

    @Test fun aSwipeToTheLeftLeadsToTheNextCard() {
        val other = Card(Color.GREEN, 0)
        following = other
        // Also from a card with nothing above it.
        for (card in listOf(summary, page)) {
            val color = if (card === summary) Color.RED else Color.BLUE
            deck.show(null)
            deck.show(card)
            passed.clear()
            val still = screen()
            swipe(deck, -300f, x = 600f, up = false)
            assertEquals("both follow the finger", color to Color.GREEN, ends("swipe-next"))
            MotionEvent.obtain(0, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, 0f, 0f, 0).let(deck::dispatchTouchEvent)
            idle(400)
            swipe(deck, -130f, x = 600f)
            idle(400)
            assertTrue(passed.isEmpty())
            assertTrue(still.sameAs(screen()))
            swipe(deck, -400f, x = 600f)
            assertEquals(listOf<Drawable>(other), passed)
            deck.show(other)
            assertEquals("it goes on from the finger", color to Color.GREEN, ends())
            idle(400)
            assertEquals(Color.GREEN to Color.GREEN, ends())
        }
        assertTrue(went.isEmpty())
        assertTrue("a swipe presses nothing", touched.all { it == null })
        // A quick finger has gone before the card is drawn.
        loads = false
        following = page
        passed.clear()
        swipe(deck, -60f, step = 5, x = 600f, rest = 0)
        assertTrue(passed.isEmpty())
        late()
        idle(500)
        assertEquals(listOf<Drawable>(page), passed)
        assertEquals(Color.BLUE to Color.BLUE, ends())
    }

    @Test fun withoutANextCardThePresentOneGivesWayALittle() {
        deck.show(summary)
        val still = screen()
        swipe(deck, -400f, x = 600f, up = false)
        val x = deck.all().filterIsInstance<CallPictureView>().minOf { it.translationX }
        assertTrue("$x", x < -40f && x > -65f)
        screen("swipe-none")
        MotionEvent.obtain(0, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, 200f, 200f, 0).let(deck::dispatchTouchEvent)
        idle(400)
        assertTrue(passed.isEmpty())
        assertTrue(still.sameAs(screen()))
    }

    @Test fun aSwipeToTheLeftBeginsOnTheCard() {
        following = Card(Color.GREEN, 0)
        deck.show(summary)
        // From the row below the card, and where Android has its own gesture.
        swipe(deck, -400f, x = 600f, y = 430f)
        swipe(deck, -400f, x = 960f - LEFT - 20)
        deck.showDial(Dial.Keypad, watched = false)
        swipe(deck, -400f, x = 600f, y = 60f)
        idle(400)
        assertTrue(passed.isEmpty())
        // The next card is gone.
        deck.showDial(null, watched = false)
        gone = true
        swipe(deck, -400f, x = 600f)
        idle(400)
        assertEquals(Color.RED to Color.RED, ends())
    }

    @Test fun aSwipeLeadsOnFromAnOpenedPage() = runBlocking {
        val colors = mapOf(CardKind.SUMMARY to Color.RED, CardKind.WEATHER to Color.BLUE, CardKind.WARNINGS to Color.GREEN, CardKind.NEWS to Color.YELLOW)
        fun draw(kind: CardKind) = Card(colors.getValue(kind), kind.level)
        var kinds = colors.keys.toList()
        val state = MutableStateFlow(EchoMuseUiState(hasSdkToken = true, isPaired = true, standbyInFront = true, cards = CardSettings(enabled = true, seconds = 10)))
        val deck = StandbyDeck(state, { kinds.map { StandbyCard(it) { draw(it) } } }, { 0L })
        fun shown() = state.value.standbyCard!!
        fun open(card: Drawable) = deck.open(card, shown())
        suspend fun go(onward: Boolean): Int? = deck.beside(shown(), onward)?.let { assertTrue(deck.goBeside(shown(), it)); (it as PagePicture).bitmap.getPixel(0, 0) }
        suspend fun next() = go(true)
        suspend fun back() = go(false)
        // A card that stayed after a call has no turn.
        state.update { deck.keep(it, Card(Color.GRAY, 0)) }
        assertEquals(Color.RED, next())
        // The page whose turn is next is there already, so the one after it comes.
        open(draw(CardKind.WEATHER))
        assertEquals(Color.GREEN, next())
        // A page behind the one that took its turn, and the portal above it.
        open(Card(Color.GRAY, 2))
        assertEquals(Color.YELLOW, next())
        assertEquals(Color.RED, next())
        assertEquals(Color.BLUE, next())
        open(draw(CardKind.SUMMARY))
        open(Card(Color.GRAY, 1))
        assertEquals(Color.GREEN, next())
        // Back in the same order, also over its beginning.
        assertEquals(listOf(Color.BLUE, Color.RED, Color.YELLOW, Color.GREEN), List(4) { back() })
        // From a page, to the one before the card that led to it, and not to what the arrow leads to.
        open(Card(Color.GRAY, 2))
        assertEquals(Color.BLUE, back())
        open(draw(CardKind.SUMMARY))
        assertEquals("it looks the same", Color.YELLOW, back())
        // From a card without a turn, to the last one that had its turn.
        deck.arrive(Card(Color.GRAY, 0))
        assertEquals(Color.YELLOW, back())
        // With only one card, it does not lead on from there, nor from its pages.
        kinds = listOf(CardKind.SUMMARY)
        assertEquals(Color.RED, next())
        open(Card(Color.GRAY, 1))
        assertNull(next())
        assertNull(back())
        open(Card(Color.MAGENTA, 0))
        assertNull("only its hours have changed", next())
        open(Card(Color.GRAY, 1))
        open(draw(CardKind.SUMMARY))
        assertNull(next())
        // It leads to that card from any other one, also from a page behind that.
        deck.arrive(Card(Color.GRAY, 0))
        assertEquals(Color.RED, next())
        state.update { deck.keep(it, Card(Color.GRAY, 0)) }
        open(Card(Color.CYAN, 1))
        assertEquals(Color.RED, back())
        kinds = emptyList()
        deck.arrive(Card(Color.GRAY, 0))
        assertNull(next())
        assertNull(back())
    }

    @Test fun aSwipeDoesNotChangeTheCardInACallOfTheIphone() {
        following = Card(Color.GREEN, 0)
        // On the iPhone, whose card covers the one of the standby screen.
        deck.show(summary)
        for (stage in listOf(PhoneCall.Stage.RINGING, PhoneCall.Stage.ACTIVE)) {
            deck.showPhone(PhoneCall(stage, "050-0000-0000"), null, null)
            arrange()
            swipe(deck, 400f, y = 60f)
            swipe(deck, -400f, x = 600f, y = 60f, up = false)
            assertTrue(deck.all().filterIsInstance<CallPictureView>().all { it.translationX == 0f })
            swipe(deck, -400f, x = 600f, y = 60f)
            idle(400)
        }
        deck.showPhone(null, null, null)
        assertTrue(passed.isEmpty() && went.isEmpty())
    }

    @Test fun inACallWithMuseBothDirectionsMove() {
        val pressed = mutableListOf<String>()
        val cards = CallCards(activity, { pressed += it }, beside, { actions }) {}
        val room = CallPictureView.ROOM
        (deck.parent as FrameLayout).addView(cards, FrameLayout.LayoutParams(MusePictures.WIDTH + 2 * room, MusePictures.HEIGHT + 2 * room).apply { leftMargin = LEFT - room; topMargin = 16 - room })
        // From the button at the upper left, where a slide has its pin. It presses nothing.
        cards.show(page, hidden = false)
        arrange()
        swipe(cards, 400f, x = room + 40f, y = room + 40f)
        cards.show(summary, hidden = false)
        idle(400)
        assertEquals(listOf<Drawable>(summary), went)
        assertTrue(pressed.isEmpty())
        // Nothing is before the first one, nor after the last one.
        val still = screen()
        for (right in listOf(400f, -400f)) {
            swipe(cards, right, x = 450f, up = false)
            assertFalse(still.sameAs(screen()))
            MotionEvent.obtain(0, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, 450f + right, 200f, 0).let(cards::dispatchTouchEvent)
            idle(400)
            assertTrue(still.sameAs(screen()))
        }
        following = page
        swipe(cards, -400f, x = 600f)
        assertEquals(listOf<Drawable>(page), passed)
        cards.show(page, hidden = false)
        idle(400)
        assertEquals(Color.BLUE to Color.BLUE, ends())
        // A touch on the same button still presses it.
        swipe(cards, 0f, x = room + 40f, y = room + 40f, step = 2, rest = 0)
        idle(400)
        assertEquals(listOf("up"), pressed)
    }

    private fun lift(view: View, x: Float, y: Float) = MotionEvent.obtain(0, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0).let(view::dispatchTouchEvent)

    @Test fun aFingerToTheLeftBringsTheNextCardFromTheRight() {
        following = page
        // Over the button, which is not pressed.
        swipe(plain, -400f, x = 600f, y = 400f, up = false)
        assertEquals(listOf(null to true), asked)
        assertEquals(listOf(page to 1), brought)
        assertEquals("the screen itself stays", 4f, plain.translationX, 0f)
        assertEquals(0f, dragged.first(), 0f)
        assertTrue("$dragged", dragged.zipWithNext().all { (before, after) -> before <= after })
        // It began with the first 40 pixels.
        assertEquals(360f / MusePictures.WIDTH, dragged.last(), .01f)
        assertTrue(released.isEmpty())
        lift(plain, 200f, 400f)
        assertEquals(listOf(true), released)
        assertEquals(listOf<Drawable>(page), passed)
        assertEquals(listOf<Drawable?>(null), origins)
        idle(300)
        assertEquals(4f, plain.translationX, 0f)
        assertEquals(0, plainPressed)
    }

    @Test fun aFingerToTheRightBringsTheCardBeforeFromTheLeft() {
        swipe(plain, 300f, x = 600f, up = false)
        assertEquals(listOf(null to false), asked)
        assertEquals(listOf(summary to -1), brought)
        assertEquals("the screen itself stays", 4f, plain.translationX, 0f)
        assertEquals(270f / MusePictures.WIDTH, dragged.last(), .01f)
        lift(plain, 900f, 200f)
        assertEquals(listOf(true), released)
        assertEquals(listOf<Drawable>(summary), went)
        assertEquals(listOf<Drawable?>(null), origins)
    }

    @Test fun theCardGoesBackIfTheFingerDoesNotGoFarOrTheCardIsNotThereAnyMore() {
        following = page
        // Too short, and called off.
        swipe(plain, -100f, x = 600f)
        assertEquals(listOf(false), released)
        swipe(plain, -400f, x = 600f, up = false)
        MotionEvent.obtain(0, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, 200f, 200f, 0).let(plain::dispatchTouchEvent)
        assertEquals(listOf(false, false), released)
        assertTrue("nothing was decided", passed.isEmpty() && origins.isEmpty())
        // Another card has come in the last moment.
        gone = true
        swipe(plain, -400f, x = 600f)
        assertEquals(listOf(false, false, false), released)
        assertEquals(listOf<Drawable?>(null), origins)
        idle(300)
        assertEquals(4f, plain.translationX, 0f)
    }

    @Test fun aCardThatCannotBeShownIsDropped() {
        following = page
        bringing = false
        swipe(plain, -400f, x = 600f)
        assertEquals(1, brought.size)
        assertTrue(dragged.isEmpty() && released.isEmpty() && passed.isEmpty())
        assertEquals(4f, plain.translationX, 0f)
    }

    @Test fun aCardThatSomethingElseHasTakenBackDoesNotCome() {
        following = page
        swipe(plain, -400f, x = 600f, up = false)
        assertEquals(listOf(page to 1), brought)
        // As when the microphone is switched off meanwhile: the plain screen is back by itself.
        holding = false
        lift(plain, 200f, 400f)
        assertEquals(listOf(false), released)
        assertTrue("nothing was decided", passed.isEmpty() && origins.isEmpty())
    }

    @Test fun withoutACardThePlainScreenGivesWayALittleAndComesBack() {
        noCard = true
        for ((right, y) in listOf(-400f to 200f, -400f to 400f, 300f to 400f)) {
            swipe(plain, right, x = 600f, y = y, up = false)
            val moved = plain.translationX - 4
            assertTrue("$moved", if (right < 0) moved in -60f..-40f else moved in 30f..60f)
            lift(plain, 600f + right, y)
            idle(300)
            assertEquals(4f, plain.translationX, 0f)
        }
        assertEquals(listOf(null to true, null to true, null to false), asked)
        assertTrue(brought.isEmpty() && dragged.isEmpty() && released.isEmpty() && passed.isEmpty() && went.isEmpty())
        assertEquals(0, plainPressed)
    }

    @Test fun aQuickSwipeGoesOnWhenTheCardComesLate() {
        loads = false
        following = page
        swipe(plain, -60f, step = 5, x = 600f, rest = 0)
        assertTrue(brought.isEmpty() && released.isEmpty())
        late()
        idle(100)
        assertEquals(listOf(page to 1), brought)
        assertEquals(listOf(true), released)
        assertEquals(listOf<Drawable>(page), passed)
        assertEquals(listOf<Drawable?>(null), origins)
        assertEquals(4f, plain.translationX, 0f)
    }

    @Test fun aQuickSwipeWithoutACardGivesWayAndComesBackWhenItIsKnown() {
        loads = false
        noCard = true
        swipe(plain, -60f, step = 5, x = 600f, rest = 0)
        assertEquals("nothing is known yet", 4f, plain.translationX, 0f)
        late()
        var peak = 0f
        repeat(30) {
            idle(10)
            peak = minOf(peak, plain.translationX - 4)
        }
        assertTrue("$peak", peak < -10f && peak > -30f)
        assertEquals(4f, plain.translationX, 0f)
        assertTrue(brought.isEmpty() && released.isEmpty() && passed.isEmpty())
    }

    @Test fun aLateCardIsForgottenAfterTheTimeOrAnotherTouch() {
        loads = false
        following = page
        for (stop in listOf({ idle(2_000) }, { swipe(plain, 0f, x = 600f) })) {
            swipe(plain, -60f, step = 5, x = 600f, rest = 0)
            stop()
            late()
            idle(1_000)
            assertTrue(brought.isEmpty() && dragged.isEmpty() && released.isEmpty() && passed.isEmpty())
            assertEquals(4f, plain.translationX, 0f)
        }
    }

    @Test fun thePlainScreenStillGetsItsTouches() {
        // A touch presses the button, and a finger that goes up or down, or the screen when it is not ready, leads nowhere.
        swipe(plain, 0f, x = 600f, y = 400f, step = 2, rest = 0)
        idle(100)
        assertEquals(1, plainPressed)
        swipe(plain, 0f, -150f, x = 600f)
        assertTrue(asked.isEmpty())
        plainReady = false
        swipe(plain, -400f, x = 600f)
        idle(300)
        assertTrue(asked.isEmpty() && brought.isEmpty() && released.isEmpty())
        assertEquals(4f, plain.translationX, 0f)
        swipe(plain, 0f, x = 600f, y = 400f, step = 2, rest = 0)
        idle(100)
        assertEquals(2, plainPressed)
    }

    @Test fun afterASwipeToTheLeftOneToTheRightLeadsBack() {
        // From an opened page to the next one, which has an arrow of its own.
        val first = Card(Color.YELLOW, 1)
        following = page
        deck.show(summary)
        open(first, summary)
        idle(400)
        swipe(deck, -400f, x = 600f)
        deck.show(page)
        idle(400)
        assertEquals(Color.BLUE to Color.BLUE, ends())
        swipe(deck, 400f)
        deck.show(summary)
        assertEquals("the card before comes from the left", Color.RED to Color.BLUE, ends())
        idle(400)
        assertEquals(listOf<Drawable>(summary), went)
        assertEquals(Color.RED to Color.RED, ends())
    }

    @Test fun aFifthOfTheWidthOrAFastSwipeIsEnough() {
        fun leads(right: Float, down: Float = 0f, step: Long = 20, rest: Long = 200): Boolean {
            deck.show(null)
            deck.show(page)
            went.clear()
            swipe(deck, right, down, step, rest = rest)
            idle(400)
            return went.isNotEmpty()
        }
        assertTrue(leads(160f))
        assertFalse(leads(140f))
        // 800 and 200 pixels in a second.
        assertTrue(leads(80f, step = 10, rest = 0))
        assertFalse(leads(80f, step = 40, rest = 0))
        assertTrue(leads(30f, step = 5, rest = 0))
        // Fast, but the finger rests before it goes up.
        assertFalse(leads(80f, step = 10))
        // A touch that slips.
        assertFalse(leads(20f, step = 1, rest = 0))
        // A little aslant is fine, but what goes as much up or down is not, however fast.
        assertTrue(leads(200f, 100f))
        for (down in listOf(150f, 200f, 300f, -150f, -300f)) assertFalse("$down", leads(200f, down, step = 10, rest = 0))
    }

    @Test fun aFlickLeadsBackWithoutAnyMovementBeforeTheEnd() {
        deck.show(page)
        val start = SystemClock.uptimeMillis()
        for ((action, x, ms) in listOf(Triple(MotionEvent.ACTION_DOWN, 100f, 0L), Triple(MotionEvent.ACTION_UP, 150f, 60L)))
            MotionEvent.obtain(start, start + ms, action, x, 200f, 0).let { deck.dispatchTouchEvent(it); it.recycle() }
        idle(400)
        assertEquals(1, went.size)
        assertTrue("it presses nothing", touched.all { it == null })
        assertEquals(Color.RED to Color.RED, ends())
    }

    @Test fun aFlickWaitsForTheCardBefore() {
        loads = false
        deck.show(page)
        val still = screen()
        swipe(deck, 60f, step = 5, rest = 0)
        idle(200)
        assertTrue(still.sameAs(screen()))
        late()
        idle(100)
        assertEquals("it still moves", Color.RED to Color.BLUE, ends())
        idle(400)
        assertEquals(1, went.size)
        assertEquals(Color.RED to Color.RED, ends())
        // Another touch, another card, or too long a time calls it off.
        for (stop in listOf({ swipe(deck, 0f) }, { deck.show(Card(Color.GREEN, 1)) }, { idle(2_000) })) {
            deck.show(null)
            deck.show(page)
            went.clear()
            swipe(deck, 60f, step = 5, rest = 0)
            stop()
            late()
            idle(1_000)
            assertTrue(went.isEmpty())
        }
    }

    @Test fun theFeelCanBeTriedOut() {
        assertEquals(SwipeFeel(.1f, 300f, 12f, 1f), SwipeFeel.of("0.1, 300,12,1"))
        for (wrong in listOf(null, "", "0.1", "a,b,c,d", "0,300,12,1", "0.1,300,12,1,5")) assertEquals(wrong, null, SwipeFeel.of(wrong))
        android.provider.Settings.Global.putString(activity.contentResolver, SwipeFeel.SETTING, "0.5,5000,24,1.5")
        deck.show(page)
        swipe(deck, 300f)
        assertTrue(went.isEmpty())
        swipe(deck, 400f)
        assertEquals(1, went.size)
    }

    @Test fun aListScrollsAsBefore() {
        val rows = jp.nuits.echomuse.service.ScrolledRows(20, 82f, 6f, 62f, 352f, { _, _ -> null }) {}
        val list = object : jp.nuits.echomuse.service.ScrolledPicture(activity.resources, Card(Color.BLUE, 1).bitmap, listOf(RectF(0f, 0f, 88f, 72f) to "up"), rows) {
            override fun facts(japanese: Boolean) = JSONObject()
        }
        deck.show(list)
        arrange()
        for (right in listOf(0f, 40f, 80f)) {
            list.scrollTo(0f)
            swipe(deck, right, -120f, y = 300f)
            assertTrue("$right ${list.offset}", list.offset > 80f)
        }
        assertTrue(went.isEmpty())
        list.scrollTo(0f)
        swipe(deck, 300f, -40f)
        assertEquals("the list stays while the card moves", 0f, list.offset, 12f)
        assertEquals(1, went.size)
    }

    @Test fun otherMovementsAreNoSwipe() {
        deck.show(page)
        val still = screen()
        for ((right, down) in listOf(0f to 150f, 0f to -150f, 200f to 150f, -200f to 150f)) {
            swipe(deck, right, down, up = false)
            assertTrue("$right $down", still.sameAs(screen()))
            swipe(deck, right, down)
        }
        // From the row below the card.
        swipe(deck, 400f, y = 430f)
        loads = false
        swipe(deck, 400f)
        idle(400)
        assertTrue(went.isEmpty())
        assertTrue(still.sameAs(screen()))
        // Another card has come in the last moment.
        loads = true
        gone = true
        swipe(deck, 400f)
        idle(400)
        assertTrue(still.sameAs(screen()))
        // Or while the finger is there.
        gone = false
        went.clear()
        swipe(deck, 400f, up = false)
        deck.show(Card(Color.GREEN, 1))
        MotionEvent.obtain(0, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, 500f, 200f, 0).let(deck::dispatchTouchEvent)
        idle(1_000)
        assertTrue(went.isEmpty())
        assertEquals(Color.GREEN to Color.GREEN, ends())
    }

    @Test fun aSwipeLeadsBackFromTheCardForCalling() {
        deck.show(summary)
        val still = screen()
        deck.showDial(Dial.Keypad, watched = false)
        arrange()
        val dial = find<DialCard>()
        dial.all().first { (it as? android.widget.TextView)?.text == "連絡先からさがす" }.performClick()
        arrange()
        idle(400)
        // First to the page before it.
        swipe(deck, 400f, y = 300f)
        idle(400)
        assertEquals(0, closed)
        assertTrue(dial.first)
        // Not from the button that calls.
        deck.showDial(Dial.To("", "0900000000"), watched = false)
        arrange()
        idle(1_100)
        swipe(deck, 400f, x = 300f, y = 16 + 289f)
        assertEquals(0, closed)
        swipe(deck, 400f, x = 100f, y = 60f)
        assertEquals(1, closed)
        deck.showDial(null, watched = true)
        ends("swipe-dial").let { (left, right) -> assertEquals(Color.RED, left); assertFalse(right == Color.RED) }
        idle(400)
        assertEquals(View.GONE, dial.visibility)
        assertTrue(still.sameAs(screen()))
    }

    @Test fun inACallOnlyTheSwipeMoves() {
        val pressed = mutableListOf<String>()
        val cards = CallCards(activity, { pressed += it }, beside, { actions }) { closed++ }
        val room = CallPictureView.ROOM
        (deck.parent as FrameLayout).addView(cards, FrameLayout.LayoutParams(MusePictures.WIDTH + 2 * room, MusePictures.HEIGHT + 2 * room).apply { leftMargin = LEFT - room; topMargin = 16 - room })
        cards.show(page, hidden = false)
        val still = screen()
        swipe(cards, 130f)
        idle(400)
        assertTrue(still.sameAs(screen()))
        swipe(cards, 400f)
        assertEquals(Color.RED to Color.BLUE, ends("swipe-call"))
        cards.show(summary, hidden = false)
        idle(400)
        assertEquals(Color.RED to Color.RED, ends())
        assertEquals(listOf<Drawable>(summary), went)
        // Pressing changes it at once.
        page.openedFrom(summary)
        cards.show(page, hidden = false)
        assertEquals(Color.BLUE to Color.BLUE, ends())
        assertTrue(pressed.isEmpty())
        cards.show(page, hidden = true)
        assertEquals(Color.WHITE to Color.WHITE, ends())
        // The card for calling somebody comes with the one above it.
        cards.show(summary, hidden = false)
        cards.showDial(Dial.To("", "0900000000"))
        arrange()
        idle(400)
        swipe(cards, 400f, x = 100f, y = 100f)
        idle(400)
        assertEquals(1, closed)
        cards.showDial(null)
        assertEquals(Color.RED to Color.RED, ends())
    }

    @Test fun whatTheUserChangesWithinACardIsThereAtOnce() {
        // The hours of a graph, the next earthquake, a cleared list: all stay on the same level.
        for (depth in listOf(0, 1, 2)) {
            val first = Card(Color.GREEN, depth)
            deck.show(first)
            open(Card(Color.YELLOW, depth), first)
            assertEquals(Color.YELLOW to Color.YELLOW, ends())
            // One that comes by itself fades.
            deck.show(Card(Color.BLUE, depth))
            idle(100)
            assertFalse(ends().first == Color.BLUE)
            idle(1_000)
        }
    }

    private companion object {
        const val LEFT = 206
        const val MIDDLE = CardSlide.SLIDE_MS / 2
    }
}
