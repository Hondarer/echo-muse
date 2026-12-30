package jp.nuits.echomuse.ui

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import jp.nuits.echomuse.phone.PastCall
import jp.nuits.echomuse.phone.PastNotice
import jp.nuits.echomuse.phone.PhoneMessage
import jp.nuits.echomuse.phone.PhoneNotice
import jp.nuits.echomuse.service.CardKind
import jp.nuits.echomuse.service.IphoneCards
import jp.nuits.echomuse.service.IphoneContent
import jp.nuits.echomuse.service.PagePicture
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-rJP-w960dp-h480dp-land-mdpi", application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IphoneCardPanelTest {
    private val now = Instant.parse("2026-12-30T13:00:00Z")
    private fun ago(minutes: Long) = now.minusSeconds(minutes * 60)
    private val long = "明日の打ち合わせは 10 時からに変わりました。場所は 3 階の会議室です。資料は先に送ってありますので、目を通しておいてください。遅れるときは連絡をください。"
    private var notices = listOf(
        PastNotice(PhoneNotice(1, "LINE", "山田 花子", "6 時ごろに着きます。"), ago(20)), PastNotice(PhoneNotice(2, "メール", "見本ストア", long), ago(62)),
        PastNotice(PhoneNotice(3, "リマインダー", "牛乳を買う", ""), ago(150)), PastNotice(PhoneNotice(4, "LINE", "鈴木 次郎", "了解です。"), ago(1_100)),
    )
    private val calls = listOf(
        PastCall("佐藤 一郎", "", PastCall.Kind.MISSED, ago(105)), PastCall("山田 花子", "", PastCall.Kind.OUTGOING, ago(600)),
        PastCall("", "03-0000-0000", PastCall.Kind.MISSED, ago(3_000)),
    )
    private val messages = listOf(PhoneMessage("1", "鈴木 次郎", "明日の件、確認しました。", ago(178)))
    private fun cards(content: () -> IphoneContent = { IphoneContent(true, notices, calls, messages, now) }) =
        IphoneCards(content, { notices = emptyList() }) { view, shown -> IphoneCardPanel(RuntimeEnvironment.getApplication(), ZoneId.of("Asia/Tokyo")).draw(view, shown) }

    private fun IphoneCards.open(name: String): PagePicture? {
        var picture: PagePicture? = null
        runBlocking { browse(name) { picture = it as PagePicture; true } }
        System.getenv("DEVICE_OUT")?.let { out ->
            picture?.let { shown -> File(out, "$name.png").takeIf { !it.exists() }?.outputStream()?.use { (shown as BitmapDrawable).bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        }
        return picture
    }

    @Test fun theSummaryLeadsToThePagesAndBack() {
        val cards = cards()
        val summary = cards.open(IphoneCards.SUMMARY)!!
        assertEquals(listOf("iphone_notices_0", "iphone_calls_0", "iphone_messages_0"), listOf(summary.at(300f, 100f), summary.at(100f, 300f), summary.at(500f, 300f)))
        assertNull(summary.at(300f, 20f))
        for (name in listOf("iphone_notices_0", "iphone_calls_0", "iphone_messages_0")) assertEquals(IphoneCards.SUMMARY, cards.open(name)!!.at(30f, 30f))
        for (unknown in listOf("iphone_other_0", "iphone_calls", "iphone_calls_x")) assertNull(cards.open(unknown))
    }

    @Test fun buttonsGoThroughThePages() {
        val first = cards().open("iphone_notices_0")!!
        assertEquals("iphone_notices_1", first.at(690f, 330f))
        assertNull("there is nothing newer", first.at(630f, 330f))
        assertNull("a touch beside the buttons is easily meant for them", first.at(450f, 330f))
        val last = cards().open("iphone_notices_9")!!
        assertEquals("iphone_notices_0", last.at(630f, 330f))
        assertNull(last.at(690f, 330f))
    }

    @Test fun aLongTextOpensAndLeadsBackToItsPage() {
        val cards = cards()
        val page = cards.open("iphone_notices_0")!!
        assertNull("a short one is already there", page.at(300f, 100f))
        val item = page.at(300f, 180f)!!
        val whole = cards.open(item)!!
        assertEquals("iphone_notices_0", whole.at(30f, 30f))
        assertNull("only the arrow leads back", whole.at(300f, 200f))
        notices = notices.drop(2)
        assertEquals("the page is there instead of what has gone", IphoneCards.SUMMARY, cards.open(item)!!.at(30f, 30f))
    }

    @Test fun clearsTheNotifications() {
        val cards = cards()
        assertEquals(IphoneCards.CLEAR, cards.open("iphone_notices_0")!!.at(90f, 330f))
        assertNull("nothing is left to clear", cards.open(IphoneCards.CLEAR)!!.at(90f, 330f))
        assertTrue(notices.isEmpty())
    }

    @Test fun museGetsNothingPrivate() {
        val facts = cards().open(IphoneCards.SUMMARY)!!.facts(true)
        assertEquals(setOf("type", "note"), facts.keys().asSequence().toSet())
        for (text in listOf("山田", "LINE", "佐藤")) assertFalse(text in JSONObject(facts.toString()).toString())
    }

    @Test fun takesATurnOnlyWithSomethingToShow() {
        val all = CardKind.entries.toSet()
        val kinds = listOf(CardKind.IPHONE, CardKind.IPHONE_NOTICES, CardKind.IPHONE_CALLS, CardKind.IPHONE_MESSAGES)
        assertEquals(kinds, cards().cards(all).map { it.kind })
        assertEquals(kinds.take(1), cards().cards(setOf(CardKind.IPHONE, CardKind.NEWS)).map { it.kind })
        assertEquals(kinds.take(2), cards { IphoneContent(false, notices, emptyList(), emptyList(), now) }.cards(all).map { it.kind })
        val page = cards().cards(setOf(CardKind.IPHONE_CALLS)).single().draw() as PagePicture
        assertEquals("the arrow leads to the summary here too", IphoneCards.SUMMARY, page.at(30f, 30f))
        val empty = cards { IphoneContent(false, emptyList(), emptyList(), emptyList(), now) }
        assertTrue(empty.cards(all).isEmpty())
        assertEquals(IphoneCards.SUMMARY, empty.open("iphone_messages_7")!!.at(30f, 30f))
    }
}
