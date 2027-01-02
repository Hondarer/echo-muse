package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PointF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import jp.nuits.echomuse.phone.PhoneCall
import jp.nuits.echomuse.service.CallPhase
import jp.nuits.echomuse.service.CardKind
import jp.nuits.echomuse.service.CardPlace
import jp.nuits.echomuse.service.CardSettings
import jp.nuits.echomuse.service.DisasterView
import jp.nuits.echomuse.service.EchoMuseRuntime
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.Forecast
import jp.nuits.echomuse.service.HourForecast
import jp.nuits.echomuse.service.MapAreas
import jp.nuits.echomuse.service.MuseNotice
import jp.nuits.echomuse.service.MusePictures
import jp.nuits.echomuse.service.NewsFlash
import jp.nuits.echomuse.service.NowPlaying
import jp.nuits.echomuse.service.RainRadar
import jp.nuits.echomuse.service.Region
import jp.nuits.echomuse.service.Sky
import jp.nuits.echomuse.service.StandbyCard
import jp.nuits.echomuse.service.StandbyDeck
import jp.nuits.echomuse.service.WeatherState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * A finger brings the card beside the standby screen without one, with real touches on the whole screen in a window. Nothing moves by itself here:
 * without [MainActivity.onCreate] the clock and Muse stand still, the music is paused, and the rings are drawn at the start of their wave.
 * The time goes on frame by frame. SCREENS is a folder for pictures of the way.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "ja-w960dp-h480dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlainSwipeTest {
    private val controller = Robolectric.buildActivity(MainActivity::class.java)
    private val activity = controller.get()
    private val context = RuntimeEnvironment.getApplication()
    @Suppress("UNCHECKED_CAST")
    private val state = runtime("_state").get(EchoMuseRuntime) as MutableStateFlow<EchoMuseUiState>
    private val stateBefore = state.value
    private val deckBefore = runtime("standbyDeck").get(EchoMuseRuntime)
    private lateinit var cards: StandbyDeck
    private lateinit var collecting: Job

    private val region = Region("1000001", "東京都", "千代田区", "Tokyo", "Chiyoda", 35.694, 139.762)
    private val panel = DisasterPanel(context, areas) { areas }
    private val rain = panel.draw(DisasterView.Rainfall(region, RainRadar.sample(region, REPORTED), 0))
    private val news = panel.draw(DisasterView.News(NewsFlash("NHKニュース速報", REPORTED, listOf("関東で線状降水帯が発生", "東京都内でも夕方にかけて", "激しい雨のおそれ")), CardPlace(1, 1, null, null)))
    private val photo = PhotoPicture.of(context, BitmapDrawable(context.resources, SamplePhoto.of(546, 364)), "夕暮れの湖")
    private val notice = MuseNotice("1", "明日は朝から雨だよ。傘を忘れないでね。", LocalDateTime.of(2026, 7, 14, 8, 30))
    private val ready = EchoMuseUiState(
        hasSdkToken = true, isPaired = true, starting = false, museName = "もふこ", linkConnected = true, standbyInFront = true,
        cards = CardSettings(enabled = true), pinnedNotice = "15時 歯医者さん",
        weather = WeatherState(region = region, forecast = forecast()),
        music = NowPlaying("湖のほとり", "もふこバンド", playing = false, cover = SamplePhoto.of(80, 80)),
    )

    private fun forecast(): Forecast {
        val hour = LocalDateTime.now().truncatedTo(ChronoUnit.HOURS)
        val hours = List(48) { HourForecast(hour.plusHours(it.toLong()), listOf(Sky.PARTLY, Sky.CLOUDY, Sky.RAIN)[it / 3 % 3], 21 + it % 5) }
        return Forecast(Sky.PARTLY, 24, 27, 19, 60, hours)
    }

    private fun runtime(name: String) = EchoMuseRuntime::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun field(name: String): Any = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)!!
    private val container get() = field("standbyContainer") as View
    private val change get() = field("standbyChange") as StandbyChange
    private val deckView get() = field("standbyDeck") as StandbyDeckView
    private val muse get() = field("standbyPrimaryCard") as View
    private val clock get() = field("clockTextView") as View

    @Before fun build() {
        // Otherwise an animation is at its end at once.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME))
        state.value = ready
        cards = StandbyDeck(state, { kinds -> listOf(StandbyCard(CardKind.RAIN) { rain }, StandbyCard(CardKind.NEWS) { news }).filter { it.kind in kinds } }, SystemClock::elapsedRealtime)
        runtime("standbyDeck").set(EchoMuseRuntime, cards)
        // As in onStart, so that the layout tells the runtime that the standby screen is in front.
        MainActivity::class.java.getDeclaredField("started").apply { isAccessible = true }.setBoolean(activity, true)
        MainActivity::class.java.getDeclaredMethod("buildLayout").apply { isAccessible = true }.invoke(activity)
        MainActivity::class.java.getDeclaredField("resumed").apply { isAccessible = true }.setBoolean(activity, true)
        collect()
        // The screen has to be shown for a change.
        controller.visible()
        // The glass of the cards is blurred on another thread.
        val glass = field("glassJob") as Job
        repeat(500) { if (glass.isActive) { Thread.sleep(10); shadowOf(Looper.getMainLooper()).idle() } }
        assertTrue("the glass is there", glass.isCompleted)
        pass(200)
        assertEquals(960 to 480, container.width to container.height)
    }

    @After fun restore() {
        collecting.cancel()
        runtime("standbyDeck").set(EchoMuseRuntime, deckBefore)
        state.value = stateBefore
    }

    /** As in onCreate, so that the screen follows the state also when the swipe changes it. */
    private fun collect() {
        val render = MainActivity::class.java.getDeclaredMethod("renderState", EchoMuseUiState::class.java).apply { isAccessible = true }
        collecting = (field("uiScope") as CoroutineScope).launch { EchoMuseRuntime.state.collect { render.invoke(activity, it) } }
    }

    private fun pass(ms: Long) = repeat((ms / FRAME).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAME)) }

    /** What the next frame does before it draws. */
    private fun arrange() = activity.window.decorView.run {
        measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        layout(left, top, right, bottom)
    }

    private fun screen(): Bitmap {
        arrange()
        // They wave as time goes by.
        for (ring in listOf("standbyRing", "noticeRing")) MuseRingView::class.java.getDeclaredField("phaseStart").apply { isAccessible = true }.setLong(field(ring), SystemClock.uptimeMillis())
        return Bitmap.createBitmap(960, 480, Bitmap.Config.ARGB_8888).also { container.draw(Canvas(it)) }
    }

    private fun save(name: String) {
        val dir = System.getenv("SCREENS") ?: return
        arrange()
        val image = Bitmap.createBitmap(1920, 960, Bitmap.Config.ARGB_8888)
        container.draw(Canvas(image).apply { scale(2f, 2f) })
        File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun Bitmap.pixels() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

    private fun assertScreen(what: String, expected: Bitmap, actual: Bitmap) {
        val (a, b) = expected.pixels() to actual.pixels()
        val wrong = a.indices.filter { a[it] != b[it] }
        if (wrong.isEmpty()) return
        val xs = wrong.map { it % 960 }
        val ys = wrong.map { it / 960 }
        fail("$what: ${wrong.size} pixels differ in x ${xs.min()}..${xs.max()}, y ${ys.min()}..${ys.max()}")
    }

    /** Where the screens differ. */
    private fun columns(a: Bitmap, b: Bitmap): List<Int> {
        val (p, q) = a.pixels() to b.pixels()
        return (0 until 960).filter { x -> (0 until 480).any { y -> p[y * 960 + x] != q[y * 960 + x] } }
    }

    /** The place of the card with the room for its shadow. */
    private fun frame(): IntRange {
        val left = (deckView.left + deckView.translationX).roundToInt()
        return left - CallPictureView.ROOM until left + StandbyDeckView.WIDTH + CallPictureView.ROOM
    }

    private fun View.all(): List<View> = listOf(this) + if (this is ViewGroup) (0 until childCount).flatMap { getChildAt(it).all() } else emptyList()
    private fun picture() = deckView.all().filterIsInstance<CallPictureView>().single { it.isShown && it.drawable != null }

    /** Where a point of the view is on the screen, with all that moves it. */
    private fun View.at(x: Float, y: Float): PointF {
        arrange()
        val point = floatArrayOf(x, y)
        var view = this
        while (view !== container) {
            view.matrix.mapPoints(point)
            point[0] += view.left - view.scrollX
            point[1] += view.top - view.scrollY
            view = view.parent as View
        }
        return PointF(point[0], point[1])
    }

    private fun museAt() = muse.at(muse.width / 2f, muse.height / 2f)
    private fun clockAt() = clock.at(0f, clock.height / 2f)
    private fun cardAt() = picture().at(0f, 0f).x

    /** At the [share] of the way from [from] to [to]. */
    private fun assertOnTheWay(what: String, from: PointF, to: PointF, at: PointF, share: Float) {
        assertTrue("$what moves", hypot(from.x - to.x, from.y - to.y) > 40f)
        assertEquals("$what x", to.x + (from.x - to.x) * (1 - share), at.x, 1.5f)
        assertEquals("$what y", to.y + (from.y - to.y) * (1 - share), at.y, 1.5f)
    }

    /** Muse walks over to that side now and then. */
    private fun museOn(left: Boolean) {
        val walk = field("walk") as StandbyMotion
        val motion = StandbyMotion::class.java
        motion.getDeclaredField("left").apply { isAccessible = true }.setBoolean(walk, left)
        @Suppress("UNCHECKED_CAST") val icons = motion.getDeclaredField("icons").apply { isAccessible = true }.get(walk) as List<View>
        motion.getDeclaredMethod("step", Float::class.java, Float::class.java, Float::class.java, Float::class.java, List::class.java)
            .apply { isAccessible = true }.invoke(walk, if (left) 1f else 0f, 1f, 0f, 0f, if (left) icons else icons.reversed())
        pass(100)
    }

    private var down = 0L
    private var fingerX = 0f
    /** Where the swipe began, from which the way of the finger counts. */
    private var from = 0f
    private var side = 0

    private fun finger(action: Int, x: Float) {
        fingerX = x
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) down = now
        val place = IntArray(2).also(container::getLocationInWindow)
        MotionEvent.obtain(down, now, action, place[0] + x, place[1] + Y, 0).let { activity.dispatchTouchEvent(it); it.recycle() }
    }

    /** The finger goes down and to the [side], 1 for the right, until the card beside the screen is there. Returns that card. */
    private fun begin(side: Int): Drawable {
        this.side = side
        finger(MotionEvent.ACTION_DOWN, if (side < 0) 900f else 60f)
        pass(FRAME)
        from = fingerX + side * SLIP
        finger(MotionEvent.ACTION_MOVE, from)
        // It is drawn on another thread.
        repeat(500) { if (!change.running) { Thread.sleep(10); shadowOf(Looper.getMainLooper()).idle() } }
        assertTrue("the card has come", change.running)
        return picture().drawable
    }

    /** To the [share] of the width of a card, and the screen catches up. */
    private fun drag(share: Float) {
        val start = fingerX
        val to = from + side * share * MusePictures.WIDTH
        for (i in 1..5) {
            pass(FRAME)
            finger(MotionEvent.ACTION_MOVE, start + (to - start) * i / 5)
        }
        pass(300)
    }

    /** Without a flick, since the finger rests first. */
    private fun lift() = finger(MotionEvent.ACTION_UP, fingerX)

    /** Frame by frame, so that nothing happens after the change. */
    private fun settle() {
        repeat(100) { if (change.running) pass(FRAME) }
        assertFalse(change.running)
    }

    private fun putAway() {
        state.update { it.copy(standbyCard = null, cardArrived = false) }
        pass(CHANGE_MS)
    }

    /** The screen once [card] has come without a finger, in its turn or as news that has [arrived]. */
    private fun entered(card: Drawable, arrived: Boolean = false): Bitmap {
        putAway()
        state.update { it.copy(standbyCard = card, cardArrived = arrived) }
        pass(CHANGE_MS)
        assertFalse(change.running)
        return screen()
    }

    private fun name(side: Int, left: Boolean) = "swipe-${if (side < 0) "left" else "right"}-muse-${if (left) "left" else "right"}"

    @Test fun theCardComesWithTheFingerInItsFrame() {
        for (left in listOf(false, true)) {
            museOn(left)
            for (side in listOf(-1, 1)) {
                val name = name(side, left)
                val plainMuse = museAt()
                val plainClock = clockAt()
                val card = begin(side)
                val way = SHARES.map { share ->
                    drag(share)
                    val frame = frame()
                    val shown = screen()
                    val room = deckView.parent as View
                    // From the side of Muse, the card is still faint.
                    val alpha = room.alpha
                    room.alpha = 0f
                    val without = screen()
                    room.alpha = alpha
                    // A view that was drawn with an alpha under 1 goes through a layer once more, which changes colors by 1.
                    screen()
                    val seen = columns(shown, without)
                    assertTrue("$name $share: the card can be seen", seen.isNotEmpty())
                    assertTrue("$name $share: seen in ${seen.first()}..${seen.last()}, outside of $frame", seen.all { it in frame })
                    save("$name-%03d".format((share * 100).roundToInt()))
                    Triple(cardAt(), museAt(), clockAt())
                }
                lift()
                pass(600)
                assertSame(name, card, state.value.standbyCard)
                assertFalse(state.value.cardArrived)
                val there = cardAt()
                val cardMuse = museAt()
                val cardClock = clockAt()
                SHARES.zip(way) { share, (x, m, c) ->
                    // From the other side, the whole way out of its frame in the share of the finger.
                    assertEquals("$name $share: card", there - side * WAY * (1 - share), x, 1f)
                    assertOnTheWay("$name $share: Muse", plainMuse, cardMuse, m, share)
                    assertOnTheWay("$name $share: clock", plainClock, cardClock, c, share)
                }
                putAway()
                // A vector icon that was drawn larger on the way keeps that picture, so the screen is compared after a swipe without pictures.
                val next = begin(side)
                SHARES.forEach(::drag)
                lift()
                pass(600)
                assertSame(name, next, state.value.standbyCard)
                // After a faint card, as on the way.
                screen()
                val arrived = screen()
                assertScreen("$name: as without a finger", entered(next), arrived)
                putAway()
            }
        }
    }

    @Test fun goingBackLeavesTheScreenAsItWas() {
        for (left in listOf(false, true)) {
            museOn(left)
            for (side in listOf(-1, 1)) {
                val still = screen()
                // Back from far, or not far enough.
                for (share in listOf(.5f, .1f)) {
                    begin(side)
                    drag(share)
                    if (share > .2f) drag(.05f)
                    lift()
                    settle()
                    assertNull(state.value.standbyCard)
                    assertScreen("${name(side, left)} from $share", still, screen())
                }
            }
        }
    }

    @Test fun aCallMeanwhileTakesTheScreen() {
        for (left in listOf(false, true)) {
            museOn(left)
            val still = screen()
            begin(-1)
            drag(.5f)
            state.update { it.copy(callPhase = CallPhase.LISTENING) }
            pass(100)
            assertEquals(View.VISIBLE, (field("callContainer") as View).visibility)
            assertFalse(container.isShown)
            drag(.75f)
            lift()
            pass(600)
            assertNull(state.value.standbyCard)
            state.update { it.copy(callPhase = CallPhase.IDLE) }
            pass(100)
            assertScreen("muse ${if (left) "left" else "right"}: after a call with Muse", still, screen())

            // On the iPhone, whose card takes the place.
            begin(1)
            drag(.5f)
            state.update { it.copy(phone = PhoneCall(PhoneCall.Stage.RINGING, "090-1234-5678")) }
            pass(600)
            assertFalse(change.running)
            assertTrue(deckView.all().filterIsInstance<PhoneCard>().single().isShown)
            assertTrue("the card is gone", deckView.all().filterIsInstance<CallPictureView>().none { it.isShown && it.drawable != null })
            drag(.75f)
            lift()
            pass(600)
            assertNull(state.value.standbyCard)
            state.update { it.copy(phone = null) }
            pass(100)
            assertScreen("muse ${if (left) "left" else "right"}: after a call on the iPhone", still, screen())
        }
    }

    @Test fun aNoticeMeanwhileComesAlong() {
        for (left in listOf(false, true)) {
            val name = name(-1, left)
            museOn(left)
            state.update { it.copy(notices = listOf(notice)) }
            pass(100)
            val still = screen()
            state.update { it.copy(notices = emptyList()) }
            pass(100)
            begin(-1)
            drag(.5f)
            state.update { it.copy(notices = listOf(notice)) }
            pass(100)
            assertTrue("$name: it still follows the finger", change.running)
            drag(.05f)
            lift()
            settle()
            assertScreen("$name: back with the notice", still, screen())

            state.update { it.copy(notices = emptyList()) }
            pass(100)
            val card = begin(-1)
            drag(.5f)
            state.update { it.copy(notices = listOf(notice)) }
            drag(.75f)
            val x = cardAt()
            lift()
            pass(600)
            assertSame(name, card, state.value.standbyCard)
            assertEquals("$name: it went on with the finger", cardAt() + WAY / 4, x, 1f)
            val arrived = screen()
            assertScreen("$name: with the notice", entered(card), arrived)
            putAway()
            state.update { it.copy(notices = emptyList()) }
            pass(100)
        }
    }

    @Test fun anotherCardMeanwhileTakesThePlace() {
        for (left in listOf(false, true)) {
            museOn(left)
            for (side in listOf(-1, 1)) {
                val name = name(side, left)
                begin(side)
                drag(.5f)
                assertTrue(cards.arrive(photo))
                pass(100)
                drag(.75f)
                lift()
                pass(1_000)
                assertSame(name, photo, state.value.standbyCard)
                assertTrue(state.value.cardArrived)
                assertSame(name, photo, picture().drawable)
                val arrived = screen()
                assertScreen("$name: as without a finger", entered(photo, arrived = true), arrived)
                putAway()
            }
        }
    }

    @Test fun whatChangesTheButtonMeanwhileBringsThePlainScreenBackAtOnce() {
        state.update { it.copy(hardwareMicMuted = true) }
        pass(100)
        val still = screen()
        state.update { it.copy(hardwareMicMuted = false) }
        pass(100)
        begin(-1)
        drag(.5f)
        // The microphone is switched off.
        state.update { it.copy(hardwareMicMuted = true) }
        pass(100)
        assertFalse("the plain screen is back at once", change.running)
        // The finger goes on, but the card does not come any more.
        drag(.75f)
        lift()
        pass(600)
        assertNull(state.value.standbyCard)
        assertScreen("with the microphone off", still, screen())
    }

    @Test fun aCardThatCannotFollowTheFingerDoesNotStay() {
        val still = screen()
        // Muse sleeps as soon as the card is drawn, and the screen has not heard of it yet.
        runtime("standbyDeck").set(EchoMuseRuntime, StandbyDeck(state, { kinds ->
            listOf(StandbyCard(CardKind.NEWS) { state.update { it.copy(suspendedVmId = "vm") }; news }).filter { it.kind in kinds }
        }, SystemClock::elapsedRealtime))
        collecting.cancel()
        finger(MotionEvent.ACTION_DOWN, 900f)
        pass(FRAME)
        finger(MotionEvent.ACTION_MOVE, 900f - SLIP)
        repeat(500) { if (container.isShown) { Thread.sleep(10); shadowOf(Looper.getMainLooper()).idle() } }
        assertFalse("Muse sleeps", container.isShown)
        lift()
        collect()
        state.update { it.copy(suspendedVmId = null) }
        pass(CHANGE_MS)
        assertNull(state.value.standbyCard)
        assertTrue("the card is not there", deckView.all().filterIsInstance<CallPictureView>().none { it.isShown && it.drawable != null })
        assertScreen("after Muse slept", still, screen())
    }

    /** A short flick asks for the next card, which takes long, and a swipe to the other side then brings the card before. */
    @Test fun onlyTheLatestFingerGetsItsCard() {
        val gate = CountDownLatch(1)
        runtime("standbyDeck").set(EchoMuseRuntime, StandbyDeck(state, { kinds ->
            listOf(StandbyCard(CardKind.RAIN) { gate.await(); rain }, StandbyCard(CardKind.NEWS) { news }).filter { it.kind in kinds }
        }, SystemClock::elapsedRealtime))
        val older = CountDownLatch(1)
        val newer = CountDownLatch(1)
        var found: Drawable? = null
        EchoMuseRuntime.cardsBeside.load(null, onward = true) { older.countDown() }
        EchoMuseRuntime.cardsBeside.load(null, onward = false) { found = it; newer.countDown() }
        assertTrue(newer.await(5, TimeUnit.SECONDS))
        assertSame(news, found)
        gate.countDown()
        // It would be there by then.
        older.await(1, TimeUnit.SECONDS)
        assertTrue(EchoMuseRuntime.cardsBeside.go(null, news))
        assertSame(news, state.value.standbyCard)
    }

    private companion object {
        const val FRAME = 10L
        /** Between the clock and Muse, on either side. */
        const val Y = 240f
        /** More than the slop, so the swipe begins. */
        const val SLIP = 20f
        /** A change that comes by itself, with a little more. */
        const val CHANGE_MS = 2_400L
        /** Out of its frame, with the room for the shadow on both sides. */
        val WAY = (StandbyDeckView.WIDTH + 2 * CallPictureView.ROOM).toFloat()
        val SHARES = listOf(.25f, .5f, .75f)
        val REPORTED: Instant = Instant.parse("2026-07-14T05:40:00Z")
        val areas by lazy { File("src/main/assets/${MapAreas.ASSET}").useLines { MapAreas(it) } }
    }
}
