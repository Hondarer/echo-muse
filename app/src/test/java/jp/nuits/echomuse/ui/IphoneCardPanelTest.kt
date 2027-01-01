package jp.nuits.echomuse.ui

import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import jp.nuits.echomuse.phone.Dial
import jp.nuits.echomuse.phone.PastCall
import jp.nuits.echomuse.phone.PastNotice
import jp.nuits.echomuse.phone.PhoneMessage
import jp.nuits.echomuse.phone.PhoneNotice
import jp.nuits.echomuse.service.CardKind
import jp.nuits.echomuse.service.IphoneCards
import jp.nuits.echomuse.service.IphoneContent
import jp.nuits.echomuse.service.IphoneList
import jp.nuits.echomuse.service.PagePicture
import jp.nuits.echomuse.service.ScrolledPicture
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
    private val asked = mutableListOf<IphoneList?>()
    private val messages = listOf(PhoneMessage("1", "鈴木 次郎", "明日の件、確認しました。", ago(178)))
    private fun cards(content: () -> IphoneContent = { IphoneContent(true, notices, calls, messages, now) }) =
        IphoneCards({ asked += it; content() }, { notices = emptyList() }) { view, shown -> IphoneCardPanel(RuntimeEnvironment.getApplication(), ZoneId.of("Asia/Tokyo")).draw(view, shown) }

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

    @Test fun aCallOfSomebodyUnknownSaysWhatWasFound() {
        val asked = mutableListOf<String>()
        val calls = listOf(
            PastCall("", "052-951-1611", PastCall.Kind.MISSED, ago(5), raw = "0529511611"), PastCall("", "050-0000-0000", PastCall.Kind.INCOMING, ago(50), raw = "05000000000"),
            PastCall("佐藤 一郎", "", PastCall.Kind.OUTGOING, ago(105)), PastCall("", "03-0000-0000", PastCall.Kind.MISSED, ago(3_000)),
        )
        val about = { call: PastCall -> asked += call.raw; mapOf("0529511611" to "愛知県警察本部", "05000000000" to "迷惑電話の報告あり (2 サイト)")[call.raw].orEmpty() }
        val cards = IphoneCards({ IphoneContent(true, notices, calls, messages, now, true, about) }, {}) { view, shown -> IphoneCardPanel(RuntimeEnvironment.getApplication(), ZoneId.of("Asia/Tokyo")).draw(view, shown) }
        val list = cards.open("iphone_calls_0")!! as ScrolledPicture
        assertTrue("0529511611" in asked)
        System.getenv("DEVICE_OUT")?.let { out -> File(out, "calls-found.png").outputStream().use { (list as BitmapDrawable).bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    @Test fun onlyACallWithANumberLeadsToTheCardForCalling() {
        val dials = mutableListOf<Dial>()
        val known = PastCall("山田 花子", "090-0000-0000", PastCall.Kind.MISSED, ago(5), raw = "+819000000000")
        fun cards(calling: Boolean) = IphoneCards(
            { IphoneContent(true, notices, listOf(known, PastCall("", "", PastCall.Kind.MISSED, ago(9))), messages, now, calling) }, {}, { dials += it },
        ) { view, shown -> IphoneCardPanel(RuntimeEnvironment.getApplication(), ZoneId.of("Asia/Tokyo")).draw(view, shown) }
        val cards = cards(true)
        val list = cards.open("iphone_calls_0")!!
        assertNull("withheld", list.at(300f, 180f))
        assertNull("the card stays behind", cards.open(list.at(300f, 100f)!!))
        assertNull(cards.open(cards.open(IphoneCards.SUMMARY)!!.at(640f, 30f)!!))
        assertEquals(listOf(Dial.To("山田 花子", "+819000000000", known), Dial.Keypad), dials)
        assertNull(cards.open("iphone_call_1"))
        assertEquals(2, dials.size)
        val without = cards(false)
        assertNull(without.open(IphoneCards.SUMMARY)!!.at(640f, 30f))
        assertNull(without.open("iphone_calls_0")!!.at(300f, 100f))
    }

    @Test fun aLongTextOpensAndLeadsBackToItsPage() {
        val cards = cards()
        val page = cards.open("iphone_notices_0")!!
        assertNull("a short one is already there", page.at(300f, 100f))
        val item = page.at(300f, 180f)!!
        val whole = cards.open(item)!!
        assertEquals("iphone_notices_0", whole.at(30f, 30f))
        assertNull("only the arrow leads back", whole.at(300f, 200f))
        assertEquals(listOf(0, 1, 2), listOf(cards.open(IphoneCards.SUMMARY)!!, page, whole).map { it.depth })
        notices = notices.drop(2)
        assertEquals("the page is there instead of what has gone", IphoneCards.SUMMARY, cards.open(item)!!.at(30f, 30f))
    }

    @Test fun clearsTheNotifications() {
        val cards = cards()
        assertEquals(IphoneCards.CLEAR, cards.open("iphone_notices_0")!!.at(650f, 30f))
        assertNull("nothing is left to clear", cards.open(IphoneCards.CLEAR)!!.at(650f, 30f))
        assertTrue(notices.isEmpty())
    }

    @Test fun aListOnlyReadsWhatItShows() {
        val cards = cards()
        cards.open("iphone_notices_0")
        cards.open("iphone_calls_0")
        cards.open(IphoneCards.SUMMARY)
        assertEquals(listOf(IphoneList.NOTICES, IphoneList.CALLS, null), asked)
    }

    private fun ScrolledPicture.shot(name: String) = Bitmap.createBitmap(740, 364, Bitmap.Config.ARGB_8888).also { shot ->
        setBounds(0, 0, 740, 364)
        draw(Canvas(shot))
        System.getenv("DEVICE_OUT")?.let { out -> File(out, "iphone_scroll_$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private fun part(shot: Bitmap, y: Int, height: Int) = Bitmap.createBitmap(shot, 0, y, 720, height)

    private val names = listOf("佐藤 一郎", "山田 花子", "鈴木 次郎", "高橋 三郎", "田中 ゆい")

    /** Enough of each to scroll. */
    private fun full() = cards {
        IphoneContent(true, List(14) { PastNotice(PhoneNotice(it, if (it % 3 == 1) "メール" else "LINE", names[it % 5], if (it % 4 == 1) long else "了解です。"), ago(20L + 60 * it)) },
            List(40) { PastCall(names[it % 5], "", PastCall.Kind.entries[it % 3], ago(50L + 97 * it)) },
            List(9) { PhoneMessage("$it", names[it % 5], if (it % 4 == 2) long else "明日の件、確認しました。", ago(30L + 80 * it)) }, now)
    }

    @Test fun allListsScrollInTheSameWay() {
        for ((id, count) in listOf("notices" to 14, "calls" to 40, "messages" to 9)) {
            val list = full().open("iphone_${id}_0") as ScrolledPicture
            assertEquals("the last row ends above the edge of the card", count * 82f - 6 - (352 - 62), list.range)
            val start = list.shot("${id}_start")
            list.scrollTo(82f * 2)
            val moved = list.shot("${id}_moved")
            assertTrue("the heading stays", part(start, 0, 62).sameAs(part(moved, 0, 62)))
            assertTrue("the third is now the first", part(start, 62 + 164, 82).sameAs(part(moved, 62, 82)))
            list.scrollTo(120f)
            val middle = list.shot("${id}_middle")
            list.scrollTo(1e6f)
            val end = list.shot("${id}_end")
            assertEquals(list.range, list.offset)
            for (shot in listOf(start, moved, middle, end)) for (y in 352 until 364) assertEquals("nothing touches the edge", Color.TRANSPARENT, shot.getPixel(300, y))
            assertEquals(IphoneCards.SUMMARY, list.at(30f, 30f))
            list.scrollTo(-5f)
            assertEquals(0f, list.offset)
        }
        assertEquals("few calls fit", 0f, (cards().open("iphone_calls_0") as ScrolledPicture).range)
    }

    @Test fun aRowOpensWhereTheListIsAndTheArrowReturnsThere() {
        val cards = full()
        val list = cards.open("iphone_notices_0") as ScrolledPicture
        assertNull("the row below is short", list.at(300f, 240f))
        list.scrollTo(300f)
        // The sixth row begins at 62 + 5 * 82 - 300 = 172.
        val item = list.at(300f, 200f)!!
        assertEquals("iphone_notices_300_${ago(320).toEpochMilli()}", item)
        assertNull("the space below the list opens nothing", list.at(300f, 356f))
        val back = cards.open(cards.open(item)!!.at(30f, 30f)!!) as ScrolledPicture
        assertEquals(300f, back.offset)
        assertTrue(list.shot("notices_before").sameAs(back.shot("notices_back")))
        back.scrollTo(0f)
        assertTrue(back.shot("notices_top").sameAs((cards.open("iphone_notices_0") as ScrolledPicture).shot("notices_again")))
        assertEquals("fewer are left", 0f, (cards().open("iphone_messages_900") as ScrolledPicture).offset)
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
