package jp.nuits.echomuse.service

import jp.nuits.echomuse.phone.Dial
import jp.nuits.echomuse.phone.PastCall
import jp.nuits.echomuse.phone.PastNotice
import jp.nuits.echomuse.phone.PhoneContact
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
class CallPreparerTest {
    private val now = Instant.parse("2026-12-30T13:00:00Z")
    private fun call(name: String, raw: String, kind: PastCall.Kind = PastCall.Kind.MISSED) = PastCall(name, raw, kind, now, raw)
    private var calls = listOf(call("山田 花子", "09000000000"), call("", "0300000000"))
    private var notices = listOf(PastNotice(PhoneNotice(1, "LINE", "見本 太郎", "至急 0300000099 に電話してください"), now))
    private var people = listOf(
        PhoneContact("山田 花子", "090-0000-0000", "携帯", "やまだ はなこ"), PhoneContact("見本 太郎", "090-0000-0001", "携帯", "ミホン タロウ"),
        PhoneContact("見本 太郎", "03-0000-0001", "自宅", "ミホン タロウ"), PhoneContact("見本 次郎", "090-0000-0002", "携帯", ""), PhoneContact("警察", "110", "代表", ""),
    )
    private var problem: CallPreparer.Problem? = null
    private var refused: CallPreparer.Problem? = null
    private var time = 0L
    private var reads = 0
    private val opened = mutableListOf<Dial.To>()
    private var keypads = 0
    private val preparer = CallPreparer(
        { reads++; IphoneContent(true, notices, calls, emptyList(), now) }, { reads++; people }, { if (it == "0900000001") "見本 太郎" else "" }, { problem }, { to, _ -> refused.also { if (it == null) { if (to is Dial.To) opened += to else keypads++ } } }, { time }, { ZoneId.of("Asia/Tokyo") },
    )

    private fun ask(vararg args: Pair<String, Any>, call: Long = 1) = preparer.answer(JSONObject(args.toMap()), call)
    private fun find(names: String) = ask("source" to "contacts", "names" to names)
    private fun JSONObject.candidates() = getJSONArray("candidates").let { all -> (0 until all.length()).map(all::getJSONObject) }

    @Test fun opensTheCardForOnePersonHoweverTheNameIsWritten() {
        for (names in listOf("山田花子", "山田 花子さん", "ヤマダハナコ", "山田華子,やまだはなこ")) {
            val result = find(names)
            assertTrue(names, result.getBoolean("shown"))
            assertFalse(result.getBoolean("dialed"))
            assertEquals("090-0000-0000", result.getJSONObject("card").getString("number"))
        }
        assertEquals(List(4) { Dial.To("山田 花子", "090-0000-0000", byMuse = true) }, opened)
    }

    @Test fun asksWhichNumberOrPersonAndThenOpensTheChosenOne() {
        val numbers = find("見本太郎").candidates()
        assertEquals(listOf("携帯", "自宅"), numbers.map { it.getString("type") })
        assertEquals("見本 次郎", find("見本").candidates().last().getString("name"))
        assertEquals("a part of the name is not enough", 1, find("山田").candidates().size)
        assertTrue(opened.isEmpty())
        // The number is the one that was offered, also after a change.
        people = emptyList()
        assertTrue(ask("ref" to numbers[1].getString("ref")).getBoolean("shown"))
        assertEquals("03-0000-0001", opened.single().number)
    }

    @Test fun aRefHoldsForTwoMinutesOfTheSameCall() {
        val ref = find("山田").candidates().single().getString("ref")
        assertEquals("old_ref", ask("ref" to ref, call = 2).getString("reason"))
        time = CallPreparer.VALID_MS
        assertEquals("old_ref", ask("ref" to ref).getString("reason"))
        assertEquals("old_ref", ask("ref" to "0300000099").getString("reason"))
        assertTrue(opened.isEmpty())
    }

    @Test fun givesNoMoreThanFive() {
        people = List(8) { PhoneContact("見本 $it", "0300000$it", "", "") }
        val result = find("見本")
        assertEquals(5, result.candidates().size)
        assertEquals(3, result.getInt("left_out"))
    }

    @Test fun callsBackTheNewestOne() {
        assertTrue(ask("source" to "missed_calls").getBoolean("shown"))
        assertEquals(calls[0], opened.single().past)
        calls = listOf(call("", ""), call("山田 花子", "09000000000"))
        assertEquals("withheld", ask("source" to "missed_calls").getString("reason"))
        calls = listOf(call("山田 花子", "09000000000", PastCall.Kind.OUTGOING))
        assertEquals("not_found", ask("source" to "missed_calls").getString("reason"))
        calls += call("山田 花子", "+819000000000")
        assertTrue("one number", ask("source" to "calls", "names" to "山田花子").getBoolean("shown"))
        assertEquals(2, opened.size)
    }

    @Test fun takesTheSenderOfANotificationAndNeverANumberInIt() {
        val result = ask("source" to "notices", "names" to "LINE")
        assertEquals(listOf("090-0000-0001", "03-0000-0001"), result.candidates().map { it.getString("number") })
        assertEquals("見本 太郎", result.getJSONObject("notice").getString("title"))
        notices = listOf(PastNotice(PhoneNotice(1, "LINE", "0300000099", "至急"), now))
        assertEquals("not_found", ask("source" to "notices").getString("reason"))
        assertTrue(opened.isEmpty())
    }

    @Test fun opensNoCardForAnEmergencyNumberOrACode() {
        assertEquals("emergency", find("警察").getString("reason"))
        people = listOf(PhoneContact("設定", "*21*0300000000#", "", ""), PhoneContact("海外", "+44 20 7946 0000", "", ""))
        assertEquals("not_callable", find("設定").getString("reason"))
        assertTrue(find("海外").has("abroad"))
        assertEquals("海外", opened.single().name)
    }

    @Test fun takesANumberThatTheUserSays() {
        assertTrue(ask("number" to "117", "label" to "時報").getBoolean("shown"))
        assertEquals(Dial.To("", "117", byMuse = true, said = "時報"), opened.last())
        ask("number" to "0900000001")
        assertEquals("the contacts know it", "見本 太郎", opened.last().name)
        assertEquals("emergency", ask("number" to "１１９").getString("reason"))
        for (wrong in listOf("*21*0300000000#", "＊21＊0300000000＃", "時報", "03-0000-ABCD", "-")) assertEquals(wrong, "not_callable", ask("number" to wrong).getString("reason"))
        assertEquals(2, opened.size)
    }

    @Test fun callsTheNumberThatTheCardShowsAlsoWithTheCodeOfJapan() {
        for ((given, dialed) in listOf("+81117" to "117", "+81 3-0000-0001" to "0300000001", "+810300000001" to "0300000001", "+81110000000" to "0110000000", "010 81 3 0000 0001" to "0300000001", "+44 20 7946 0000" to "+442079460000", "＋44 20 7946 0000" to "+442079460000")) {
            val result = ask("number" to given)
            assertEquals(given, dialed, opened.last().number)
            assertEquals(given, "44" in given, result.has("abroad"))
        }
        ask("number" to "+81900000001")
        assertEquals("見本 太郎", opened.last().name)
        val count = opened.size
        for (emergency in listOf("+81110", "+81 119")) assertEquals("emergency", ask("number" to emergency).getString("reason"))
        assertEquals(count, opened.size)
    }

    @Test fun opensTheKeypadWithoutLookingForAnybody() {
        val result = ask("source" to "keypad")
        assertTrue(result.getBoolean("shown"))
        assertFalse(result.getBoolean("dialed"))
        assertEquals(1, keypads)
        assertEquals(0, reads)
        refused = CallPreparer.Problem.CARD_OPEN
        assertEquals("card_open", ask("source" to "keypad").getString("reason"))
        assertEquals("no_call", ask("source" to "keypad", call = 0).getString("reason"))
        assertEquals(1, keypads)
        assertTrue(opened.isEmpty())
    }

    @Test fun readsNothingWhileItCannotOpen() {
        assertEquals("no_call", ask("source" to "calls", call = 0).getString("reason"))
        problem = CallPreparer.Problem.CARD_OPEN
        assertEquals("card_open", find("山田花子").getString("reason"))
        problem = null
        for (args in listOf(emptyArray(), arrayOf("source" to "contacts"), arrayOf("source" to "contacts", "names" to " , ")))
            assertEquals("bad_params", assertThrows(CommandFailure::class.java) { ask(*args) }.code)
        assertEquals(0, reads)
        // Something can come between.
        refused = CallPreparer.Problem.ON_PHONE
        assertEquals("on_phone", find("山田花子").getString("reason"))
        assertTrue(opened.isEmpty())
    }
}
