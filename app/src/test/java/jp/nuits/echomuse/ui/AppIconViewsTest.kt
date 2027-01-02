package jp.nuits.echomuse.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import jp.nuits.echomuse.R
import jp.nuits.echomuse.phone.PastNotice
import jp.nuits.echomuse.phone.PhoneNotice
import jp.nuits.echomuse.service.AppIconSet
import jp.nuits.echomuse.service.ContinuedTalk
import jp.nuits.echomuse.service.IphoneContent
import jp.nuits.echomuse.service.IphoneList
import jp.nuits.echomuse.service.IphoneView
import jp.nuits.echomuse.service.MuseNotice
import jp.nuits.echomuse.service.NoticeApp
import jp.nuits.echomuse.service.NoticeChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** Where the icons of the apps of the iPhone are. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-rJP-w960dp-h480dp-land-mdpi", application = android.app.Application::class)
class AppIconViewsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val long = "明日の打ち合わせは 10 時からに変わりました。場所は 3 階の会議室です。資料は先に送ってありますので、目を通しておいてください。遅れるときは連絡をください。"

    /** Real ones from a folder for looking at the pictures, otherwise one color. */
    private fun icon(id: String) = System.getenv("ICONS")?.let { BitmapFactory.decodeFile(File(it, "$id.img").path) }
        ?.let { Bitmap.createScaledBitmap(it, 100, 100, true) } ?: Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
    private val icons = AppIconSet(listOf("jp.naver.line", "com.apple.mobilemail", "com.apple.reminders", "com.apple.mobilecal").associateWith(::icon))
    private val line = PhoneNotice(1, "LINE", "山田 花子", "6 時ごろに着きます。", app = "jp.naver.line")
    private val mail = PhoneNotice(2, "メール", "見本ストア", long, app = "com.apple.mobilemail")
    private val own = PhoneNotice(4, "社内アプリ", "見本の部署", "アイコンを取れないアプリの例です。", app = "com.example.own")

    private fun Bitmap.save(name: String) = apply { System.getenv("DEVICE_OUT")?.let { out -> File(out, "icons_$name.png").outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) } } }

    private fun View.shot(width: Int, height: Int, name: String): Bitmap {
        measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        layout(0, 0, width, height)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { draw(Canvas(it).apply { drawColor(0xFF1A2340.toInt()) }) }.save(name)
    }

    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()

    @Test fun aNoticeHasTheIconBesideTheTexts() {
        for (compact in listOf(false, true)) {
            val (width, height) = if (compact) StandbyDeckView.WIDTH to 76 else WeatherCard.WIDE to 104
            val card = IphoneCard(context, {}, compact)
            fun icon() = views(card).filterIsInstance<ImageView>().first()
            for ((name, notice) in listOf("line" to line, "mail" to mail, "own" to own)) {
                card.show(notice, icons)
                card.shot(width, height, "notice_${name}_$compact")
                assertEquals(View.VISIBLE, icon().visibility)
                val body = views(card).filterIsInstance<TextView>().first { it.text.toString() == notice.message }
                assertTrue(body.lineCount <= 2)
                assertTrue(views(card).filterIsInstance<TextView>().any { it.text.toString() == "/ ${notice.title}" })
                assertEquals(Color.WHITE, views(card).filterIsInstance<TextView>().first { it.text.toString() == notice.appName }.currentTextColor)
                if (name != "mail") assertEquals("it fits", 1, body.lineCount)
            }
            card.show(line, AppIconSet())
            val bell = icon().drawable
            card.show(line, icons)
            assertNotEquals("the icon arrives later", bell, icon().drawable)
            card.show(PhoneNotice(0, "", "山田 花子", "", ringing = true), icons)
            assertEquals(View.GONE, icon().visibility)
        }
    }

    @Test fun theHeadingsOfTheLowerCardsAreWhite() {
        val time = LocalDateTime.of(2027, 1, 2, 16, 16)
        for (compact in listOf(false, true)) {
            val (width, height) = if (compact) StandbyDeckView.WIDTH to 76 else WeatherCard.WIDE to 104
            fun check(card: View, name: String, vararg white: String) {
                card.shot(width, height, "${name}_$compact")
                for (text in white) assertEquals(text, Color.WHITE, views(card).filterIsInstance<TextView>().first { it.text.toString() == text }.currentTextColor)
            }
            check(NoticeCard(context, {}, {}, compact).apply { show("もふこ", MuseNotice("1", "見本のお知らせです。", time), 1) },
                "muse", "もふこ からのお知らせ", context.getString(R.string.notice_more, 1))
            check(TalkCard(context, {}, {}, compact).apply { show("もふこ", ContinuedTalk("週末の旅行の計画", "", "宿の候補を選ぶ", time), 2, false) },
                "talk", context.getString(R.string.talk_title, "もふこ", "16:16"), context.getString(R.string.talk_notices, 2))
            check(IphoneCard(context, {}, compact).apply { show(PhoneNotice(0, "", "山田 花子", "", ringing = true), icons) },
                "ringing", context.getString(R.string.phone_ringing))
        }
    }

    @Test fun theCardsShowTheIcons() {
        val now = Instant.parse("2026-12-30T13:00:00Z")
        val notices = listOf(line, mail, PhoneNotice(3, "リマインダー", "牛乳を買う", "", app = "com.apple.reminders"), own).mapIndexed { i, it -> PastNotice(it, now.minusSeconds(1200L + 2500 * i)) }
        fun shot(view: IphoneView, icons: AppIconSet, name: String) = Bitmap.createBitmap(740, 364, Bitmap.Config.ARGB_8888).also { shot ->
            val card = IphoneCardPanel(context, ZoneId.of("Asia/Tokyo")).draw(view, IphoneContent(true, notices, emptyList(), emptyList(), now, icons = icons))
            card.setBounds(0, 0, 740, 364)
            card.draw(Canvas(shot).apply { drawColor(0xFF20242A.toInt()) })
        }.save(name)
        for ((name, view) in listOf("summary" to IphoneView.Summary, "list" to IphoneView.Page(IphoneList.NOTICES, 0), "item" to IphoneView.Item(IphoneList.NOTICES, 0, notices[1].time.toEpochMilli()))) {
            assertTrue(name, !shot(view, icons, name).sameAs(shot(view, AppIconSet(), "${name}_without")))
        }
    }

    @Test fun theSettingsShowAnIconThatArrivesWhileTheyAreOpen() {
        val panel = NoticeAppsPanel(context, { _, _ -> }, {})
        val apps = listOf(NoticeApp("jp.naver.line", "LINE", NoticeChoice.READ), NoticeApp("com.apple.mobilemail", "メール", NoticeChoice.SHOW),
            NoticeApp("com.apple.mobilecal", "カレンダー", NoticeChoice.READ), NoticeApp("com.example.own", "社内アプリ", NoticeChoice.IGNORE))
        panel.open()
        panel.render(apps, true)
        val before = panel.shot(960, 480, "settings_without")
        panel.render(apps, true, icons)
        assertTrue(!before.sameAs(panel.shot(960, 480, "settings")))
    }
}
