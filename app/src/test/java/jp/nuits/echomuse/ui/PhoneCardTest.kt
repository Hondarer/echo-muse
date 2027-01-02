package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import jp.nuits.echomuse.R
import jp.nuits.echomuse.phone.CallerCheck
import jp.nuits.echomuse.phone.PhoneActions
import jp.nuits.echomuse.phone.PhoneCall
import jp.nuits.echomuse.phone.PhoneEnded
import jp.nuits.echomuse.service.CallPhase
import jp.nuits.echomuse.service.EchoMuseUiState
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
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], application = Application::class, qualifiers = "ja-w960dp-h480dp-land-mdpi")
class PhoneCardTest {
    private val done = mutableListOf<String>()
    private val actions = object : PhoneActions {
        override fun answer() { done += "answer" }
        override fun decline() { done += "decline" }
        override fun hangUp() { done += "hang up" }
        override fun mute(on: Boolean) { done += "mute $on" }
        override fun moveToPhone() { done += "to the phone" }
        override fun moveHere() { done += "here" }
        override fun press(key: Char) { done += "key $key" }
    }
    /** Only its views, because Robolectric cannot unlock the screen as [MainActivity.onCreate] does. */
    private val activity = Robolectric.buildActivity(MainActivity::class.java).get().also {
        MainActivity::class.java.getDeclaredMethod("buildLayout").apply { isAccessible = true }.invoke(it)
        (MainActivity::class.java.getDeclaredField("startCover").apply { isAccessible = true }.get(it) as? View)?.visibility = View.GONE
    }
    private val render = MainActivity::class.java.getDeclaredMethod("renderState", EchoMuseUiState::class.java).apply { isAccessible = true }
    private val ready = EchoMuseUiState(hasSdkToken = true, isPaired = true, museName = "もふこ", starting = false, linkConnected = true)
    private val card = PhoneCard(activity) { actions }
    private val talk = PhoneCall(PhoneCall.Stage.ACTIVE, "03-0000-0000", "見本 太郎", soundHere = true, since = System.nanoTime() / 1_000_000 - 201_000)
    private val ring = PhoneCall(PhoneCall.Stage.RINGING, "050-0000-0000")

    private fun View.shown(): List<View> = when {
        visibility != View.VISIBLE -> emptyList()
        this is ViewGroup -> listOf(this) + (0 until childCount).flatMap { getChildAt(it).shown() }
        else -> listOf(this)
    }

    private fun texts() = card.shown().filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotEmpty() }
    private fun find(name: String) = card.shown().first { (it as? TextView)?.text?.toString() == name || it.contentDescription == name }

    private fun View.sized(w: Int, h: Int): View = apply {
        measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        layout(0, 0, w, h)
    }

    @Test fun theButtonsOfACall() {
        card.show(ring)
        assertEquals(listOf("iPhone に着信", "050-0000-0000"), texts())
        find("拒否").performClick()
        find("応答").performClick()
        card.show(talk)
        assertTrue(texts().toString(), texts().containsAll(listOf("通話中", "3:21", "見本 太郎", "03-0000-0000")))
        find("消音").performClick()
        card.show(talk.copy(muted = true))
        find("消音中").performClick()
        find("iPhone で話す").performClick()
        find("終了").performClick()
        assertEquals(listOf("decline", "answer", "mute true", "mute false", "to the phone", "hang up"), done)
        done.clear()
        card.show(talk.copy(soundHere = false))
        assertFalse(find("消音").isEnabled)
        assertFalse(find("音量を上げる").isEnabled)
        find("Echo で話す").performClick()
        assertEquals(listOf("here"), done)
    }

    @Test fun theKeypadStaysOpenDuringACallAndBeginsAnewWithTheNext() {
        card.show(talk)
        assertFalse(card.back())
        find("番号入力").performClick()
        for (key in "12#") find(key.toString()).performClick()
        assertEquals(listOf("key 1", "key 2", "key #"), done)
        card.show(talk.copy(muted = true))
        assertTrue("1 2 #" in texts())
        assertTrue(card.back())
        assertTrue("1 2 #" !in texts())
        find("番号入力").performClick()
        card.show(null, PhoneEnded("見本 太郎", "", 201_000))
        assertEquals(listOf("通話を終えました", "見本 太郎", "通話時間 3:21"), texts())
        card.show(talk)
        find("番号入力").performClick()
        assertTrue("1 2 #" !in texts())
        card.show(null)
        assertEquals(View.GONE, card.visibility)
    }

    /** From ([x], [y]) on the card to the right. */
    private fun swipe(right: Float, x: Float, y: Float, up: Boolean = true) {
        card.sized(CARD_WIDTH, CARD_HEIGHT)
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, way: Float) = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, PhoneCard.ROOM + x + way, PhoneCard.ROOM + y, 0).let { card.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, 0f)
        for (i in 1..10) { idle(20); send(MotionEvent.ACTION_MOVE, right * i / 10) }
        // A finger that rests is not fast.
        idle(200)
        if (up) { send(MotionEvent.ACTION_UP, right); idle(500) }
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun theKeypadLeadsBackToTheCallButDoesNotEndIt() {
        fun open() = card.shown().any { (it as? TextView)?.text == "5" }
        card.show(talk)
        swipe(300f, 100f, 120f)
        assertTrue("nothing leads back from the call", "終了" in texts())
        find("番号入力").performClick()
        assertTrue(texts().toString(), "終了" !in texts())
        find("1").performClick()
        save("keypad")
        swipe(40f, 100f, 300f)
        assertTrue("too short", open() && "終了" !in texts())
        // Beside the keys, and from one of them.
        for ((x, y) in listOf(100f to 300f, 420f to 60f)) {
            swipe(300f, x, y)
            assertFalse(open())
            assertTrue("終了" in texts())
            find("番号入力").performClick()
        }
        // The call ends under the finger.
        swipe(300f, 100f, 300f, up = false)
        save("keypad-swipe")
        card.show(null, PhoneEnded("見本 太郎", "", 201_000))
        assertEquals(listOf("通話を終えました", "見本 太郎", "通話時間 3:21"), texts())
        assertEquals("a swipe presses nothing", listOf("key 1"), done)
    }

    @Test fun whatIsKnownAboutACallerDoesNotMoveTheButtons() {
        fun answer() = card.sized(CARD_WIDTH, CARD_HEIGHT).let { find("応答").let { it.left to it.top } }
        card.show(ring, check = CallerCheck(verdict = "調べています…"))
        val before = answer()
        card.show(ring, check = CallerCheck("イギリスの番号", unusual = true, verdict = "迷惑電話の報告あり (2 サイト)", tone = CallerCheck.Tone.WARNING, detail = "自動音声の勧誘という報告"))
        assertEquals(before, answer())
        assertEquals(listOf("iPhone に着信", "イギリスの番号", "050-0000-0000", "迷惑電話の報告あり (2 サイト)", "自動音声の勧誘という報告"), texts())
        assertEquals(0xFFFFB454.toInt(), (find("イギリスの番号") as TextView).currentTextColor)
        // Nobody looks up who is in the contacts.
        card.show(ring.copy(name = "見本 太郎"), check = CallerCheck("イギリスの番号", unusual = true, verdict = "不明", detail = "初めての着信"))
        assertEquals(0xFFFFFFFF.toInt(), (find("イギリスの番号") as TextView).currentTextColor)
        assertEquals(listOf("iPhone に着信", "イギリスの番号", "見本 太郎", "050-0000-0000"), texts())
        // Withheld.
        card.show(ring.copy(number = ""))
        assertEquals(listOf("iPhone に着信", activity.getString(R.string.phone_unknown)), texts())
    }

    private fun save(name: String) {
        val out = System.getenv("DIAL_OUT") ?: return
        card.sized(CARD_WIDTH, CARD_HEIGHT)
        val shot = Bitmap.createBitmap(CARD_WIDTH, CARD_HEIGHT, Bitmap.Config.ARGB_8888)
        card.draw(Canvas(shot))
        File(out, "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun thePhotoOfAContactDoesNotMoveTheButtons() {
        val face = SamplePhoto.of(300, 400)
        val known = ring.copy(name = "見本 太郎")
        fun photo() = card.shown().filterIsInstance<ContactPhoto>().singleOrNull()?.photo
        fun place(name: String) = card.sized(CARD_WIDTH, CARD_HEIGHT).let { find(name).let { it.left to it.top } }
        card.show(known)
        assertEquals(null, photo())
        val answer = place("応答")
        val state = place("iPhone に着信")
        save("ring-plain")
        card.show(known, photo = face)
        assertEquals(face, photo())
        assertEquals(answer, place("応答"))
        save("ring-photo")
        card.show(known, check = CallerCheck("イギリスの番号"), photo = face)
        save("ring-photo-abroad")
        card.show(talk)
        val end = place("終了")
        assertEquals("both stand at the top left", state, place("通話中"))
        card.show(talk, photo = face)
        assertEquals(face, photo())
        assertEquals(end, place("終了"))
        save("talk-photo")
        card.show(null, PhoneEnded("見本 太郎", "", 201_000), photo = face)
        assertEquals(face, photo())
        save("over-photo")
        card.show(ring)
        assertEquals(null, photo())
    }

    private fun screen(st: EchoMuseUiState): Bitmap {
        render.invoke(activity, st)
        val root = activity.window.decorView.sized(960, 480)
        return Bitmap.createBitmap(960, 480, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
    }

    /** A place on the card without a text or a button. */
    private fun Bitmap.beside() = getPixel(206 + 10, 16 + 350)

    @Test fun aCallTakesThePlaceOfWhateverIsThereAtOnce() {
        val news = BitmapDrawable(activity.resources, Bitmap.createBitmap(740, 364, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) })
        val before = listOf(
            ready, ready.copy(nightDimEnabled = true), ready.copy(standbyCard = news, cardArrived = true), ready.copy(suspendedVmId = "vm"),
            ready.copy(alertPanel = news), ready.copy(callPhase = CallPhase.SPEAKING), ready.copy(talkButton = false), ready.copy(hardwareMicMuted = true),
        )
        for (st in before) {
            val old = screen(st)
            assertEquals(DisasterPanel.BACKGROUND, screen(st.copy(phone = ring)).beside())
            assertEquals(DisasterPanel.BACKGROUND, screen(st.copy(phone = talk)).beside())
            val quiet = st.copy(callPhase = CallPhase.IDLE)
            if (st.alertPanel == null) assertEquals(DisasterPanel.BACKGROUND, screen(quiet.copy(phoneEnded = PhoneEnded("", "", 1))).beside())
            if (quiet == st) assertEquals(old.beside(), screen(st).beside())
        }
    }

    private companion object {
        const val CARD_WIDTH = StandbyDeckView.WIDTH + 2 * PhoneCard.ROOM
        const val CARD_HEIGHT = 364 + 2 * PhoneCard.ROOM
    }
}
