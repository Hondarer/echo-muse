package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.InsetDrawable
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.ErrorSeverity
import jp.nuits.echomuse.service.MuseNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import kotlin.math.hypot

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "ja-w960dp-h480dp-land-mdpi")
class TalkButtonTest {
    /** Only its views, because Robolectric cannot unlock the screen as [MainActivity.onCreate] does. */
    private val activity = Robolectric.buildActivity(MainActivity::class.java).get().also {
        MainActivity::class.java.getDeclaredMethod("buildLayout").apply { isAccessible = true }.invoke(it)
    }
    private val render = MainActivity::class.java.getDeclaredMethod("renderState", EchoMuseUiState::class.java).apply { isAccessible = true }
    private val ready = EchoMuseUiState(hasSdkToken = true, isPaired = true, museName = "もふこ")

    private fun View.texts(): List<TextView> = if (this is ViewGroup) (0 until childCount).flatMap { getChildAt(it).texts() } else listOfNotNull(this as? TextView)

    private fun visibility(st: EchoMuseUiState, text: String): Int {
        render.invoke(activity, st)
        return activity.window.decorView.texts().single { it.text.toString() == text && it.background != null }.visibility
    }

    /** The circle, with its place on the screen. */
    private fun middle(st: EchoMuseUiState): Float {
        render.invoke(activity, st)
        val root = activity.window.decorView
        root.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
        root.layout(0, 0, 960, 480)
        val circle = MainActivity::class.java.getDeclaredField("standbyPrimaryCard").apply { isAccessible = true }.get(activity) as View
        return generateSequence(circle) { it.parent as? View }.sumOf { it.top }.toFloat() + circle.height / 2f
    }

    @Test fun withoutTheButtonTheAvatarStandsInTheMiddleOfBoth() {
        val shown = middle(ready)
        // The top of the ring and the bottom of the button.
        val center = (shown - 124 + 334) / 2
        val hidden = ready.copy(talkButton = false)
        assertEquals(center, middle(hidden), 0.5f)
        assertEquals("room for the button", shown, middle(hidden.copy(errorSeverity = ErrorSeverity.AUTH_REQUIRED)))
        assertEquals(center, middle(hidden), 0.5f)
        assertEquals(shown, middle(hidden.copy(hardwareMicMuted = true)))
        assertEquals(shown, middle(ready))
    }

    @Test fun besideACardTheAvatarAlwaysHasItsPlaceOfACall() {
        val card = ready.copy(standbyCard = ColorDrawable(), cardArrived = true)
        // Also right after the screen without a card, where it stands lower without the button.
        for (st in listOf(card, card.copy(talkButton = false), ready.copy(talkButton = false), card.copy(talkButton = false), card.copy(talkButton = false, hardwareMicMuted = true)))
            if (st.standbyCard == null) middle(st) else assertEquals(291f, middle(st))
    }

    private fun view(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity) as View
    private fun View.onScreen() = generateSequence(this) { it.parent as? View }.let { all -> Rect(0, 0, width, height).apply { offset(all.sumOf { it.left }, all.sumOf { it.top }) } }

    @Test fun besideACardTheButtonForTheCallsTouchesNothing() {
        val card = ready.copy(standbyCard = ColorDrawable(), cardArrived = true)
        val told = listOf(MuseNotice("1", "a", LocalDateTime.of(2027, 1, 1, 7, 34)))
        for (shown in listOf(card, card.copy(hardwareMicMuted = true), card.copy(talkButton = false), card.copy(autoCalls = false))) for (st in listOf(shown, shown.copy(notices = told))) {
            middle(st)
            val button = view("cardAutoCallBtn")
            val place = button.onScreen()
            val circle = Rect().also { (button.background as InsetDrawable).getPadding(it) }.let { Rect(place.left + it.left, place.top + it.top, place.right - it.right, place.bottom - it.bottom) }
            assertEquals(40 to 40, circle.width() to circle.height())
            assertEquals(14, button.paddingLeft)
            fun away(x: Float, y: Float) = hypot(circle.exactCenterX() - x, circle.exactCenterY() - y) - 20
            // The ring of a notice is the widest one.
            val ring = view("noticeRing").onScreen()
            assertTrue(away(ring.exactCenterX(), ring.exactCenterY()) - ring.width() / 2f >= 7f)
            if (view("talk").visibility != View.VISIBLE) continue
            val talk = view("talk").onScreen()
            val end = talk.height() / 2f
            assertTrue(away(talk.right - end, talk.exactCenterY()) - end >= 7f)
            assertFalse(Rect.intersects(place, talk))
        }
    }

    @Test fun theSettingHidesOnlyTheTalk() {
        val talk = activity.getString(R.string.standby_action_talk, "もふこ")
        assertEquals(View.VISIBLE, visibility(ready, talk))
        val hidden = ready.copy(talkButton = false)
        assertEquals(View.INVISIBLE, visibility(hidden, talk))
        assertEquals(View.VISIBLE, visibility(hidden.copy(hardwareMicMuted = true), activity.getString(R.string.standby_action_unmute_top)))
        assertEquals(View.VISIBLE, visibility(hidden.copy(errorSeverity = ErrorSeverity.AUTH_REQUIRED), activity.getString(R.string.standby_action_repair)))
        assertEquals(View.VISIBLE, visibility(hidden.copy(errorSeverity = ErrorSeverity.NETWORK_WARNING), activity.getString(R.string.standby_action_reconnect)))
        assertEquals(View.INVISIBLE, visibility(hidden, talk))
        assertEquals(View.VISIBLE, visibility(ready, talk))
    }
}
