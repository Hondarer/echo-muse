package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "ja-w960dp-h480dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CaptionsBelowCardTest {
    private val activity = Robolectric.buildActivity(MainActivity::class.java).get().also {
        MainActivity::class.java.getDeclaredMethod("buildLayout").apply { isAccessible = true }.invoke(it)
    }
    private val card = object : ColorDrawable(0xFF242424.toInt()) {
        override fun getIntrinsicWidth() = 740
        override fun getIntrinsicHeight() = 364
    }

    private inline fun <reified T> field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity) as T
    private val captions get() = field<ScrollView>("captionScrollView")
    private val bubbles get() = field<CaptionBubbles>("captionBubbles")
    private val state get() = field<TextView>("callHeaderText")
    private val info get() = field<View>("callTimer").parent as LinearLayout

    private fun render(st: EchoMuseUiState) {
        MainActivity::class.java.getDeclaredMethod("renderState", EchoMuseUiState::class.java).apply { isAccessible = true }.invoke(activity, st)
        repeat(2) {
            activity.window.decorView.run {
                measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
                layout(0, 0, 960, 480)
            }
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun call(text: String, user: List<IntRange> = emptyList(), seconds: Int = 0) = EchoMuseUiState(
        hasSdkToken = true, isPaired = true, callPhase = CallPhase.LISTENING, callPicture = card, transcriptText = text, transcriptUserParts = user,
        hangupSeconds = seconds, callTalkSince = System.nanoTime() / 1_000_000 - 754_300L, thisCallLimitMs = 900_000L,
    )

    private fun visible() = (0 until bubbles.childCount).map(bubbles::getChildAt).filter { it.visibility == View.VISIBLE }.map { (it as TextView).text.toString() }

    private fun save(name: String) {
        val dir = System.getenv("SCREENS") ?: return
        val bitmap = Bitmap.createBitmap(1920, 960, Bitmap.Config.ARGB_8888)
        // Without the cover that is there until the start is done.
        (captions.parent as View).draw(Canvas(bitmap).apply { scale(2f, 2f) })
        java.io.File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun theCaptionsAreSmallerAndBelowTheCard() {
        render(call("Hi", listOf(0..1)).copy(callPicture = null))
        assertEquals(1f, captions.scaleX)
        assertEquals(0, captions.top)
        render(call("Hi", listOf(0..1)))
        assertEquals(View.VISIBLE, captions.visibility)
        assertEquals(.8f, captions.scaleX)
        assertTrue(captions.top >= 380)
        assertTrue(captions.top + captions.height * captions.scaleY <= 480)
        assertTrue(captions.left + captions.width * captions.scaleX <= 792)
        // The shadow of the card falls on them.
        val screen = captions.parent as ViewGroup
        assertTrue(screen.indexOfChild(captions) < screen.indexOfChild(field<View>("callCards")))
        save("user")
        render(call("Hi", listOf(0..1)).copy(callPicture = null))
        assertEquals(1f, captions.scaleX)
        assertEquals(0, captions.top)
    }

    @Test fun anEarlierBubbleThatDoesNotFitIsHidden() {
        val question = "沸騰したら、めんはどう入れる？"
        val long = "ほぐしながら、ぱらぱらと入れてね。入れたら、くっつかないように軽くひと混ぜするといいよ。"
        render(call(question + long, listOf(question.indices)))
        assertEquals(listOf(long), visible())
        assertEquals(bubbles.height, bubbles.getChildAt(1).bottom)
        save("reply")
        render(call(question + "はい。", listOf(question.indices)))
        assertEquals(listOf(question, "はい。"), visible())
        save("both")
        val longer = long + "そのあとは袋の時間どおりにゆでて、吹きこぼれそうなら火を弱めてね。差し水はしなくて大丈夫。ゆで上がったら、ざるにあけて冷水でぬめりを取ってね。"
        render(call(question + longer, listOf(question.indices), seconds = 5).copy(callPicture = null))
        render(call(question + longer, listOf(question.indices), seconds = 5))
        assertEquals(listOf(longer), visible())
        assertFalse(captions.canScrollVertically(1))
        save("long")
    }

    @Test fun aLongStateKeepsItsUpperEdgeAndTheKindOfTheCallIsBelow() {
        render(call("Hi"))
        fun upper() = state.top + state.layout.getLineTop(0)
        val before = upper()
        assertEquals(1, state.lineCount)
        render(call("Hi", seconds = 5))
        assertEquals(before, upper())
        assertEquals("あと5秒で終了\n話すと続きます", state.text.toString())
        assertEquals(2, state.lineCount)
        assertTrue(state.top + state.layout.getLineBottom(1) <= info.top)
        fun gap() = captions.left - info.left - field<View>("callTimer").right
        assertTrue(gap() >= 10)
        render(call("Hi").copy(videoCallEnabled = true, liveVideoActive = true))
        assertEquals("映像通話", field<TextView>("callMode").text.toString())
        assertTrue(gap() >= 10)
        save("video")
        render(call("Hi").copy(callPicture = null))
        save("plain")
    }

    @Test @Config(qualifiers = "en-w960dp-h480dp-land-mdpi") fun theKindOfTheCallFitsInEnglish() {
        for (video in listOf(false, true)) {
            render(call("Hi").copy(videoCallEnabled = video))
            assertTrue(info.left + field<View>("callTimer").right < captions.left)
        }
    }

    @Test fun theStateKeepsAwayFromTheCaptions() {
        fun fits() {
            assertTrue(state.lineCount <= 2)
            for (i in 0 until state.lineCount) assertTrue(state.left + state.layout.getLineMax(i) <= captions.left - 12)
        }
        val speaking = call("はい。今日は晴れです。").copy(callPhase = CallPhase.SPEAKING, museName = "もふこ")
        render(speaking)
        assertEquals("もふこ\nが話しています", state.text.toString())
        fits()
        save("speaking")
        val lines = { (0 until state.lineCount).map { state.text.substring(state.layout.getLineStart(it), state.layout.getLineEnd(it)).trim() } }
        for ((work, shown) in mapOf(
            "Creating illustration" to listOf("Creating illustration"),
            "Searching your calendar" to listOf("Searching your", "calendar"),
            "予定を 確認" to listOf("予定を 確認"),
            "来週の予定をまとめて確認中" to listOf("来週の予定をまとめ", "て確認中"),
        )) {
            render(speaking.copy(callPhase = CallPhase.THINKING, workText = work))
            assertEquals(shown, lines())
            fits()
        }
        render(speaking.copy(callPicture = null))
        assertEquals("もふこ が話しています", state.text.toString())
    }

    @Test fun aTouchInTheShadowScrollsTheCaptions() {
        render(call("あ".repeat(400)))
        val cards = field<CallCards>("callCards")
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 300f, cards.height - 20f, 0)
        assertFalse(cards.dispatchTouchEvent(down))
    }
}
