package jp.nuits.echomuse.ui

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import jp.nuits.echomuse.phone.CallerCheck
import jp.nuits.echomuse.phone.Dial
import jp.nuits.echomuse.phone.DialActions
import jp.nuits.echomuse.phone.KanaIndex
import jp.nuits.echomuse.phone.NumberOrigin
import jp.nuits.echomuse.phone.NumberTexts
import jp.nuits.echomuse.phone.PastCall
import jp.nuits.echomuse.phone.PhoneContact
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
class DialCardTest {
    private val dialed = mutableListOf<String>()
    private var closed = 0
    private val checked = mutableListOf<String>()
    private var tell: (CallerCheck) -> Unit = {}
    private var stopped = 0
    private val photographed = mutableListOf<String>()
    private var give: (Bitmap?) -> Unit = {}
    private val people = List(3) { listOf(
        PhoneContact("見本 太郎", "090-0000-0000", "携帯", "みほん たろう"), PhoneContact("見本 太郎", "03-0000-0000", "自宅", "みほん たろう"), PhoneContact("和田見本", "03-0000-0001", "勤務先", "わだ"),
        PhoneContact("Sample", "03-0000-0002", "代表", ""),
    ) }.flatten().let(KanaIndex::sorted)
    private val actions = object : DialActions {
        override var ready = true
        override fun dial(number: String) = true.also { dialed += number }
        override fun name(number: String, then: (String) -> Unit) = then(if (number == "0900000000") "見本 太郎" else "")
        override fun photo(number: String, then: (Bitmap?) -> Unit) { photographed += number; give = then }
        override fun contacts(then: (List<PhoneContact>) -> Unit) = then(people)
        override fun check(number: String, then: (CallerCheck) -> Unit): () -> Unit {
            checked += number
            tell = then
            return { stopped++ }
        }
    }
    private val card = DialCard(Robolectric.buildActivity(Activity::class.java).setup().get(), { actions }) { closed++ }.also {
        (it.context as Activity).setContentView(it, FrameLayout.LayoutParams(WIDTH, HEIGHT))
    }
    private val past = PastCall("見本 太郎", "090-0000-0000", PastCall.Kind.MISSED, Instant.now(), "0900000000")
    private val someone = Dial.To("見本 太郎", "0900000000", past)

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun open(dial: Dial?) {
        card.show(dial)
        arrange()
    }

    private fun arrange() {
        card.measure(MeasureSpec.makeMeasureSpec(WIDTH, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(HEIGHT, MeasureSpec.EXACTLY))
        card.layout(0, 0, WIDTH, HEIGHT)
    }

    /** A point of the card, without the room around it. */
    private fun touch(ms: Long, x: Float, y: Float, toX: Float = x, toY: Float = y) {
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, px: Float, py: Float) = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, px + DialCard.ROOM, py + DialCard.ROOM, 0).let { card.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, x, y)
        idle(ms / 2)
        if (toX != x || toY != y) send(MotionEvent.ACTION_MOVE, toX, toY)
        idle(ms - ms / 2)
        send(MotionEvent.ACTION_UP, toX, toY)
        idle(20)
        arrange()
    }

    private fun View.shown(): List<View> = when {
        visibility != View.VISIBLE -> emptyList()
        this is ViewGroup -> listOf(this) + (0 until childCount).flatMap { getChildAt(it).shown() }
        else -> listOf(this)
    }

    private fun texts() = card.shown().filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotEmpty() }
    private fun type(number: String) = number.forEach { key -> card.shown().last { (it as? TextView)?.text?.toString() == key.toString() }.performClick() }

    private fun save(name: String) {
        val out = System.getenv("DIAL_OUT") ?: return
        val shot = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        card.draw(Canvas(shot))
        File(out, "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun showsWhoseNumberMuseSaysItIs() {
        open(Dial.To("", "0300000000", byMuse = true, said = "みどり歯科"))
        assertTrue(texts().toString(), "Muse の情報: みどり歯科" in texts())
    }

    @Test fun aShortNumberHasItsNameOnce() {
        for ((number, said, name) in listOf(Triple("117", "時報", "時報"), Triple("#9110", "", "警察相談専用電話"), Triple("151", "", "短い番号のため、調べません"))) {
            open(Dial.To("", number, byMuse = said.isNotEmpty(), said = said))
            tell(NumberTexts(card.context).plain(NumberOrigin.of(number)))
            save("short-${number.removePrefix("#")}")
            assertTrue(texts().toString(), name in texts())
            assertFalse(texts().toString(), texts().any { it.startsWith("Muse の情報") })
        }
        open(Dial.To("", "117", byMuse = true, said = "みどり歯科"))
        assertTrue("Muse may be wrong, so the user sees it", "Muse の情報: みどり歯科" in texts())
    }

    @Test fun showsWhenMuseTakesTheNumberForSomebodyElse() {
        open(Dial.To("見本 太郎", "117", byMuse = true, said = "みどり歯科"))
        assertTrue(texts().toString(), texts().containsAll(listOf("見本 太郎", "117  (Muse の情報: みどり歯科)")))
        save("else")
        open(Dial.To("見本 太郎", "117", byMuse = true, said = "見本太郎さん"))
        assertTrue(texts().toString(), "117" in texts())
        assertTrue("a contact is not looked up", checked.isEmpty())
    }

    @Test fun onlyHoldingTheButtonCalls() {
        for (gap in listOf(100L, 300L, 700L, 1200L, 3000L)) {
            open(null)
            open(someone)
            idle(gap)
            touch(80, X, Y)
            assertTrue("$gap", dialed.isEmpty())
        }
        repeat(10) { touch(80, X, Y); idle(300) }
        // Up over the button, and off it.
        touch(1_500, X, Y, X, Y - 150)
        touch(900, X, Y)
        assertTrue(dialed.isEmpty())
        open(null)
        open(someone)
        // The second touch of two fast ones that goes on.
        idle(300)
        touch(3_000, X, Y)
        assertTrue(dialed.isEmpty())
        save("confirm")
        touch(1_100, X, Y)
        assertEquals(listOf("0900000000"), dialed)
        assertTrue(texts().toString(), "iPhone に発信を頼みました…" in texts())
        touch(1_500, X, Y)
        assertEquals("once is enough", 1, dialed.size)
        idle(10_000)
        assertTrue(texts().toString(), "発信できませんでした。iPhone を確かめてください" in texts())
        save("failed")
    }

    @Test fun someNumbersAreNotCalled() {
        open(Dial.Keypad)
        idle(1_100)
        touch(1_500, 175f, 303f)
        type("119")
        save("emergency")
        assertTrue("緊急の番号には、iPhone からかけてください" in texts())
        touch(1_500, 175f, 303f)
        actions.ready = false
        open(someone)
        idle(1_100)
        assertTrue("iPhone とつながっていません" in texts())
        save("away")
        touch(1_500, X, Y)
        assertTrue(dialed.isEmpty())
        // It comes back while the card is there.
        actions.ready = true
        idle(1_100)
        assertFalse("iPhone とつながっていません" in texts())
        open(Dial.To("", "+442079460000"))
        assertTrue(texts().toString(), texts().containsAll(listOf("イギリスの番号", "高い通話料がかかることがあります")))
        save("abroad")
        for ((number, country) in listOf("01012125550100" to "アメリカ・カナダなどの番号", "+9990000000" to "国不明の番号")) {
            open(Dial.To("", number))
            assertTrue(texts().toString(), country in texts())
        }
        open(Dial.To("", "+81300000000"))
        assertFalse(texts().toString(), texts().any { it.endsWith("の番号") })
    }

    @Test fun aNumberThatWasEnteredOrIsInTheContacts() {
        open(Dial.Keypad)
        type("0900000000")
        assertTrue("見本 太郎" in texts())
        save("keypad")
        assertFalse("no call from here", canCall())
        next()
        assertTrue(texts().toString(), "見本 太郎" in texts())
        idle(1_100)
        touch(1_100, X, Y)
        assertEquals(listOf("0900000000"), dialed)
        assertTrue(card.back())
        assertTrue("back where it was entered", "次へ" in texts())
        open(null)
        open(Dial.Keypad)
        assertFalse("nothing is left of it", "0900000000" in texts())
        card.shown().first { (it as? TextView)?.text == "連絡先からさがす" }.performClick()
        arrange()
        save("contacts")
        touch(80, 300f, 100f)
        assertTrue(texts().toString(), texts().containsAll(listOf("電話をかける", "見本 太郎", "長押しで発信").dropLast(1)))
        // わ, then the first in the list.
        assertTrue(card.back())
        arrange()
        touch(80, 180f + 9 * 49.5f + 20, 30f)
        save("contacts-wa")
        touch(80, 300f, 100f)
        assertTrue(texts().toString(), "和田見本" in texts())
        assertTrue(card.back())
        arrange()
        touch(80, 180f + 10 * 49.5f + 20, 30f)
        touch(80, 300f, 330f)
        assertTrue(texts().toString(), "Sample" in texts())
        assertTrue(card.back())
        assertTrue(card.back())
        assertEquals(0, closed)
        assertTrue(card.back())
        assertEquals(1, closed)
    }

    @Test fun looksUpOnlyAWholeNumberThatIsNotInTheContacts() {
        open(Dial.Keypad)
        type("0312345678")
        assertTrue("not while it is entered", checked.isEmpty())
        next()
        assertEquals(listOf("0312345678"), checked)
        tell(CallerCheck(verdict = "調べています…", detail = "東京周辺の固定電話"))
        arrange()
        assertTrue(texts().toString(), texts().containsAll(listOf("調べています…", "東京周辺の固定電話")))
        save("asking")
        tell(CallerCheck(verdict = "迷惑電話の報告あり (2 サイト)", tone = CallerCheck.Tone.WARNING, detail = "自動音声の勧誘という報告"))
        arrange()
        save("warned")
        idle(1_100)
        touch(1_100, X, Y)
        assertEquals("a warning does not stop the call", listOf("0312345678"), dialed)
        val before = stopped
        assertTrue(card.back())
        assertEquals(before + 1, stopped)
        tell(CallerCheck(verdict = "遅れて届いた結果"))
        assertFalse("遅れて届いた結果" in texts())
        open(PastCall("", "03-1234-5678", PastCall.Kind.MISSED, Instant.now(), "0312345678").let { Dial.To("", it.raw, it) })
        assertEquals(2, checked.size)
        tell(CallerCheck(verdict = "見本商店の番号として公表", tone = CallerCheck.Tone.KNOWN, detail = "東京周辺の固定電話"))
        arrange()
        assertTrue(texts().toString(), texts().any { "不在着信" in it })
        save("published")
        open(Dial.To("", "+12025550100", byMuse = true, said = "見本商会"))
        tell(CallerCheck(verdict = "不明 ・ 手がかりが見つかりません"))
        arrange()
        save("abroad-said")
        open(someone)
        assertEquals(3, checked.size)
    }

    /** It lies partly over the button for calling. */
    @Test fun touchingNextAgainAndAgainNeverCalls() {
        for (times in listOf(2, 10)) {
            open(null)
            open(Dial.Keypad)
            type("0900000000")
            repeat(times) { touch(80, 270f, 300f); idle(100) }
            assertTrue(canCall())
            assertTrue("$times", dialed.isEmpty())
        }
        open(null)
        open(Dial.Keypad)
        type("0900000000")
        touch(80, 270f, 300f)
        touch(3_000, 270f, 300f)
        assertTrue(canCall())
        assertTrue("the finger went on", dialed.isEmpty())
    }

    private fun canCall() = card.shown().any { it is HoldButton }

    @Test fun showsThePhotoOfAContactOnly() {
        fun photo() = card.shown().filterIsInstance<ContactPhoto>().singleOrNull()?.photo
        open(Dial.To("", "0312345678"))
        assertTrue(photographed.isEmpty())
        open(someone)
        assertEquals(listOf("0900000000"), photographed)
        assertEquals(null, photo())
        val late = give
        val face = SamplePhoto.of(300, 400)
        give(face)
        arrange()
        assertEquals(face, photo())
        assertTrue(texts().toString(), "見本 太郎" in texts())
        save("photo")
        open(someone.copy(past = null))
        assertEquals("it is not of the next one", null, photo())
        late(face)
        assertEquals(null, photo())
        give(face)
        arrange()
        save("photo-short")
        give(null)
        assertEquals(null, photo())
    }

    private fun next() {
        card.shown().first { (it as? TextView)?.text == "次へ" }.performClick()
        idle(400)
        arrange()
    }

    @Test fun thePagesMoveLikeCards() {
        // Otherwise an animation is at its end at once.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(10))
        fun frames(ms: Int) = repeat(ms / 10) { idle(10) }
        open(Dial.Keypad)
        val pages = { card.shown().filter { it.translationX != 0f }.sortedBy { it.translationX } }
        assertEquals("the card itself is there at once", 0, pages().size)
        val button = card.shown().first { (it as? TextView)?.text == "連絡先からさがす" }
        button.performClick()
        frames(100)
        assertTrue(pages().let { (keypad, contacts) -> keypad.translationX < 0 && contacts is CallPictureView && contacts.translationX > 0 })
        save("contacts-slide")
        frames(300)
        assertEquals(0, pages().size)
        assertFalse(button.isShown)
        assertTrue(card.back())
        frames(100)
        assertTrue(pages().let { (keypad, contacts) -> keypad.translationX < 0 && contacts is CallPictureView && contacts.translationX > 0 })
        // A call begins.
        open(null)
        assertEquals(0, pages().size)
    }

    @Test fun itLeavesWhenNobodyTouchesIt() {
        open(someone)
        idle(50_000)
        touch(80, 100f, 200f)
        idle(50_000)
        assertEquals(0, closed)
        idle(11_000)
        assertEquals(1, closed)
        open(null)
        idle(120_000)
        assertEquals(1, closed)
    }

    private companion object {
        const val WIDTH = 740 + 2 * DialCard.ROOM
        const val HEIGHT = 364 + 2 * DialCard.ROOM
        /** The button for calling. */
        const val X = 370f
        const val Y = 289f
    }
}
