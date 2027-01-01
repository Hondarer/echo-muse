package jp.nuits.echomuse.service

import jp.nuits.echomuse.phone.CallerCheck
import jp.nuits.echomuse.phone.NumberFinding
import jp.nuits.echomuse.phone.NumberRecords
import jp.nuits.echomuse.phone.NumberTexts
import jp.nuits.echomuse.phone.Sealer
import jp.nuits.muse.protocol.CommandFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/** The number of the police of Aichi, as its page has it, is the example. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-rJP", application = android.app.Application::class)
class NumberCheckTest {
    private class Sent(val id: String, val number: String)

    private val number = "052-951-1611"
    private val scope = CoroutineScope(Job() + Dispatchers.IO)
    private val sent = CopyOnWriteArrayList<Sent>()
    private val records = NumberRecords({ null }, object : Sealer {
        override fun seal(data: ByteArray) = data
        override fun open(sealed: ByteArray) = sealed
    })
    private var enabled = true
    private var familiar = false
    private var connected = true
    private var time = 1_000_000L
    private var html = "<h1>愛知県警察本部</h1><p>電話 052-951-1611(代表)</p>"
    private val check = NumberCheck(
        scope, { enabled }, records, { NumberTexts(RuntimeEnvironment.getApplication()) }, { familiar }, { "me" },
        send = { _, id, number, _ -> if (connected) sent += Sent(id, number); connected },
        page = { it.toHttpUrl() to html }, now = { time },
    )

    @After fun end() { runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() } }

    private fun answer(vararg facts: Pair<String, String>, id: String = sent.last().id, owner: String = "me") =
        runBlocking { check.receive(owner, JSONObject(facts.toMap()).put("request_id", id)) }

    /** What the card shows one after the other, when Muse answers with [facts]. */
    private fun shown(vararg facts: Pair<String, String>, raw: String = number, outgoing: Boolean = false): List<CallerCheck> = runBlocking {
        withTimeout(10_000) {
            val before = sent.size
            val all = async(Dispatchers.IO) { check.about(raw, outgoing).toList() }
            while (sent.size == before && all.isActive) delay(5)
            if (sent.size > before) check.receive("me", JSONObject(facts.toMap()).put("request_id", sent.last().id))
            all.await()
        }
    }

    @Test fun anOrganizationThatPublishesTheNumber() {
        val all = shown("owner" to "愛知県警察本部", "official_url" to "https://www.pref.aichi.jp/police/")
        assertEquals(listOf("名古屋周辺の固定電話", "調べています…", "愛知県警察本部の番号として公表"), all.map { it.verdict })
        assertEquals("0529511611", sent.single().number)
        val again = shown()
        assertEquals("Nothing is sent again", 1, sent.size)
        assertEquals("愛知県警察本部の番号として公表", again.last().verdict)
        assertEquals("愛知県警察本部", check.brief("+81529511611"))
    }

    @Test fun whatMuseSaysIsNotEnough() {
        html = "<h1>愛知県警察本部</h1><p>電話 052-951-1612</p>"
        assertEquals("愛知県警察本部の可能性", shown("owner" to "愛知県警察本部", "official_url" to "https://www.pref.aichi.jp/police/").last().verdict)
        records.clear()
        html = "愛知県警察本部 052-951-1611"
        sent.clear()
        check.clear()
        assertEquals("A directory is not the owner", "愛知県警察本部の可能性", shown("owner" to "愛知県警察本部", "official_url" to "https://www.jpnumber.com/numberinfo_052_951_1611.html").last().verdict)
    }

    @Test fun reportsCountOncePerSiteAndOnlyForThisNumber() {
        val result = shown("about" to "自動音声の勧誘\nという報告", "report_urls" to
            "https://www.jpnumber.com/numberinfo_0529511611.html https://jpnumber.com/x/0529511611, https://www.telnavi.jp/phone/0529511611 https://news.example.com/keiho?id=10529511611 https://www.google.com/search?q=052-951-1611")
        assertEquals("迷惑電話の報告あり (2 サイト)", result.last().verdict)
        assertEquals("自動音声の勧誘 という報告", result.last().detail)
        assertEquals(CallerCheck.Tone.WARNING, result.last().tone)
    }

    @Test fun underscoresInAnAddress() {
        assertEquals("不明 ・ 1 サイトに迷惑電話の報告", shown("report_urls" to "https://www.jpnumber.com/numberinfo_052_951_1611.html").last().verdict)
    }

    @Test fun nothingLeavesTheDeviceForAKnownNumberOrWhileItIsOff() {
        familiar = true
        assertEquals(listOf("名古屋周辺の固定電話"), shown().map { it.verdict })
        familiar = false
        enabled = false
        shown()
        enabled = true
        shown(raw = "")
        shown(raw = "117")
        runBlocking { check.about(number, outgoing = true, ask = false).toList() }
        assertTrue(sent.isEmpty())
        assertTrue(NumberCheck.familiar("0529511611", null, "", emptyList()))
        assertTrue(NumberCheck.familiar("0529511611", 0, "", emptyList()))
        assertTrue(NumberCheck.familiar("0529511611", 3, "", listOf("+81529511611")))
        assertTrue(NumberCheck.familiar("0529511611", 3, "山田", emptyList()))
        assertFalse(NumberCheck.familiar("0529511611", 3, "", listOf("0312345678")))
    }

    @Test fun withoutAConnectionNothingIsKept() {
        connected = false
        assertEquals("不明 ・ 調べられませんでした", shown().last().verdict)
        assertEquals(0, check.count())
        connected = true
        assertEquals("The next call tries again", "不明 ・ 手がかりが見つかりません", shown().last().verdict)
    }

    @Test fun anOldFindingShowsUntilTheNewOneIsThere() {
        records.add("0529511611", NumberFinding(time, "前の会社", published = true), time)
        time += 91 * NumberFinding.DAY_MS
        assertEquals(listOf("名古屋周辺の固定電話", "前の会社の番号として公表", "愛知県警察本部の番号として公表"),
            shown("owner" to "愛知県警察本部", "official_url" to "https://www.pref.aichi.jp/police/").map { it.verdict })
        assertEquals("前の会社", records.get("0529511611")!!.past.single().organization)
    }

    @Test fun theSearchGoesOnWithoutTheCard() = runBlocking {
        val card = async(Dispatchers.IO) { check.about(number, outgoing = false).onEach { }.toList() }
        withTimeout(5_000) { while (sent.isEmpty()) delay(5) }
        card.cancelAndJoin()
        check.receive("me", JSONObject().put("request_id", sent.single().id).put("owner", "見本株式会社"))
        assertEquals("見本株式会社", check.known(number)!!.organization)
    }

    @Test fun onlyAnswersToARequestCount() {
        runBlocking { withTimeout(5_000) { val card = async(Dispatchers.IO) { check.about(number, outgoing = false).toList() }; while (sent.isEmpty()) delay(5); card.cancelAndJoin() } }
        for (wrong in listOf({ answer(id = "other") }, { answer(owner = "somebody") }, { answer(); answer() }, { time += NumberCheck.KEEP_MS; answer() })) try {
            wrong()
            fail()
        } catch (e: CommandFailure) {
            assertEquals("not_requested", e.code)
        }
        check.clear()
        assertNull(check.known(number))
    }

    @Test fun findsANumberInAPage() {
        fun has(html: String, key: String = "0529511611") = PageText(html).hasNumber(key)
        for (html in listOf("052-951-1611", "０５２（９５１）１６１１", "(052) 951&nbsp;1611", "<b>052</b>-<span>951</span>-1611", "+81-52-951-1611", "+81 (0)52 951 1611",
            "<a href=\"tel:0529511611\">電話</a>", "052&ndash;951&#8211;1611", "TEL052‐951‐1611")) assertTrue(html, has(html))
        for (html in listOf("052-951-16110", "1052-951-1611", "052-951-1612")) assertFalse(html, has(html))
        assertTrue(has("+44 20 7946 0000", "+442079460000"))
        val page = PageText("<title>日本証券業協会</title>")
        assertEquals("日本証券業協会", page.known("日本証券業協会 被害防止コールセンター"))
        assertEquals("", page.known("愛知県警察"))
        assertEquals("", page.known("日本"))
    }

    @Test fun readsPagesThatAreNotInUtf8() {
        val page = "<meta charset=\"Shift_JIS\"><p>愛知県警察本部</p>".toByteArray(charset("Shift_JIS"))
        assertTrue("愛知県警察本部" in page.toString(PageText.charset(page)))
        assertEquals(Charsets.UTF_8, PageText.charset("<meta charset=nonsense>".toByteArray()))
    }
}
