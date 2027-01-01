package jp.nuits.echomuse.service

import android.graphics.drawable.ColorDrawable
import jp.nuits.echomuse.phone.NumberFinding
import jp.nuits.echomuse.phone.PastCall
import jp.nuits.echomuse.phone.PastNotice
import jp.nuits.echomuse.phone.PhoneMessage
import jp.nuits.echomuse.phone.PhoneNotice
import jp.nuits.muse.protocol.CommandFailure
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class IphoneHistoryTest {
    private val now = Instant.parse("2026-12-30T13:00:00Z")
    private fun ago(minutes: Long) = now.minusSeconds(minutes * 60)
    private var notices = listOf(
        PastNotice(PhoneNotice(1, "LINE", "山田 花子", "6 時ごろに着きます。"), ago(20)),
        PastNotice(PhoneNotice(2, "メール", "見本ストア", "認証コードは 123456 です。"), ago(62)),
        PastNotice(PhoneNotice(3, "リマインダー", "牛乳を買う", ""), ago(150)),
    )
    private val calls = listOf(
        PastCall("佐藤 一郎", "090-0000-0000", PastCall.Kind.MISSED, ago(105)), PastCall("山田 花子", "", PastCall.Kind.OUTGOING, ago(600)),
        PastCall("", "03-0000-0000", PastCall.Kind.MISSED, ago(3_000)),
    )
    private val messages = listOf(PhoneMessage("1", "鈴木 次郎", "明日の件、確認しました。", ago(178)))
    private var inCall = true
    private var reads = 0
    private val drawn = mutableListOf<IphoneView>()
    private val history = IphoneHistory(
        { reads++; IphoneContent(true, notices, calls, messages, now) }, { view, _ -> drawn += view; ColorDrawable() }, { ZoneId.of("Asia/Tokyo") },
        about = { if (it.number == "03-0000-0000") NumberFinding(now.toEpochMilli(), "見本株式会社", published = true, sources = listOf("https://example.com/")) else null },
    )

    private fun ask(vararg args: Pair<String, Any>) = history.answer(JSONObject(args.toMap()), inCall) { true }

    private fun JSONObject.all(list: String, field: String) = getJSONArray(list).let { all -> (0 until all.length()).map { all.getJSONObject(it).getString(field) } }

    @Test fun readsTheNewestFirstAndOnlyWhatWasAskedFor() {
        val result = ask("kind" to "notices", "limit" to 2)
        assertEquals(listOf("LINE", "メール"), result.all("notices", "app"))
        assertEquals("2026-12-30 21:40", result.all("notices", "time").first())
        assertEquals(1, result.getInt("older_notices_left_out"))
        assertTrue(result.getBoolean("shown"))
        assertFalse(result.has("calls") || result.has("messages"))
        assertEquals(listOf<IphoneView>(IphoneView.Page(IphoneList.NOTICES, 0)), drawn)
    }

    @Test fun findsAPersonHoweverTheNameIsSpaced() {
        val result = ask("kind" to "all", "from" to "山田花子")
        assertEquals(1, result.getJSONArray("notices").length())
        assertEquals(listOf("outgoing"), result.all("calls", "kind"))
        assertEquals(0, result.getJSONArray("messages").length())
        assertEquals(1, ask("kind" to "calls", "from" to "0300000000").getJSONArray("calls").length())
        assertTrue("without from" in ask("kind" to "all", "from" to "ヤマダ").getString("note"))
    }

    @Test fun findsMissedCallsAndTimes() {
        assertEquals(listOf("佐藤 一郎", "03-0000-0000"), ask("kind" to "missed_calls").all("calls", "name"))
        assertEquals(listOf("佐藤 一郎"), ask("kind" to "missed_calls", "minutes" to 120).all("calls", "name"))
    }

    @Test fun tellsWhatWasFoundAboutANumber() {
        val result = ask("kind" to "calls", "from" to "0300000000")
        val about = result.getJSONArray("calls").getJSONObject(0).getJSONObject("about_number")
        assertEquals("見本株式会社", about.getString("owner"))
        assertTrue(about.getBoolean("owner_confirmed_on_its_page"))
        assertTrue("about_number" in result.getString("note"))
        assertFalse("about_number" in ask("kind" to "calls", "from" to "佐藤").getString("note"))
    }

    @Test fun showsTheWholeTextOfASingleOne() {
        ask("kind" to "messages")
        assertEquals(IphoneView.Item(IphoneList.MESSAGES, 0, ago(178).toEpochMilli()), drawn.single())
    }

    @Test fun passesTheTextOnAsItIs() {
        assertEquals("認証コードは 123456 です。", ask("kind" to "notices").all("notices", "text")[1])
    }

    @Test fun givesNothingWithoutACallOrAKind() {
        inCall = false
        assertEquals("no_call", ask("kind" to "all").getString("reason"))
        inCall = true
        assertEquals("bad_params", assertThrows(CommandFailure::class.java) { ask("kind" to "other") }.code)
        assertEquals(0, reads)
    }

    @Test fun cutsLongTexts() {
        notices = listOf(PastNotice(PhoneNotice(1, "メール", "見本", "あ".repeat(900)), ago(1)))
        assertEquals(501, ask("kind" to "notices").all("notices", "text").single().length)
    }
}
