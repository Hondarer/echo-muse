package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import jp.nuits.echomuse.service.NoticeApp
import jp.nuits.echomuse.service.NoticeApps
import jp.nuits.echomuse.service.NoticeChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], application = Application::class, qualifiers = "ja")
class NoticeAppsPanelTest {
    private val chosen = mutableListOf<Pair<String, NoticeChoice>>()
    private var cleared = 0
    private val panel = NoticeAppsPanel(RuntimeEnvironment.getApplication(), { id, choice -> chosen += id to choice }, { cleared++ })
    private val apps = listOf(
        NoticeApp("line", "LINE", NoticeChoice.READ),
        NoticeApp("mail", "メール", NoticeChoice.SHOW),
        NoticeApp("calendar", "カレンダー", NoticeChoice.READ),
        NoticeApp("news", "ニュース", NoticeChoice.IGNORE),
        NoticeApp(NoticeApps.MUSE, "Muse", NoticeChoice.IGNORE),
    )

    private fun texts(view: View = panel): List<TextView> = when (view) {
        is TextView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun names() = texts().map { it.text.toString() }.filter { name -> apps.any { it.name == name } }

    @Test fun choosesForEachApp() {
        panel.open()
        panel.render(apps, true)
        assertEquals(apps.map { it.name }, names())
        assertEquals(listOf("LINE: 読み上げる", "メール: 表示する", "カレンダー: 読み上げる", "ニュース: 対象外", "Muse: 対象外"),
            texts().filter { it.isSelected }.map { it.contentDescription })
        texts().first { it.contentDescription == "メール: 対象外" }.performClick()
        assertEquals(listOf("mail" to NoticeChoice.IGNORE), chosen)
        texts().first { it.text == "一覧を消す" }.performClick()
        assertEquals(1, cleared)
        System.getenv("CARD_OUT")?.let(::draw)
    }

    @Test fun countsTheChoicesForTheSettings() {
        fun summary(reads: Boolean, apps: List<NoticeApp> = this.apps) = NoticeAppsPanel.summary(RuntimeEnvironment.getApplication(), apps, reads)
        assertEquals("読み上げる 2 / 表示する 1 / 対象外 2", summary(true))
        assertEquals("表示する 3 / 対象外 2", summary(false))
        assertEquals("対象外 1", summary(true, apps.takeLast(1)))
    }

    @Test fun keepsTheOrderWhileItIsOpen() {
        panel.open()
        panel.render(apps, true)
        panel.render(apps.reversed(), false)
        assertEquals(apps.map { it.name }, names())
        assertTrue(texts().any { "オフなので" in it.text })
        panel.open()
        panel.render(apps.reversed(), false)
        assertEquals(apps.reversed().map { it.name }, names())
    }

    private fun draw(path: String) {
        panel.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        panel.layout(0, 0, 960, 480)
        val picture = Bitmap.createBitmap(960, 480, Bitmap.Config.ARGB_8888)
        panel.draw(Canvas(picture))
        File(path).outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
