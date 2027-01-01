package jp.nuits.echomuse.phone

import jp.nuits.echomuse.phone.NumberOrigin.Kind
import jp.nuits.echomuse.phone.NumberOrigin.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-rJP", application = android.app.Application::class)
class NumberOriginTest {
    private val context = RuntimeEnvironment.getApplication()
    private fun country(raw: String) = NumberOrigin.of(raw).country(context.resources)
    private fun kind(raw: String) = NumberOrigin.of(raw).describe(context)

    @Test fun theCountryShowsOnlyForOthersThanJapan() {
        for (raw in listOf("052-951-1611", "+81 52-951-1611", "0108152951 1611", "117", "#7119", "090-0000-0000")) assertEquals(raw, "", country(raw))
        assertEquals("イギリスの番号", country("+44 20 7946 0000"))
        assertEquals("イギリスの番号", country("010442079460000"))
        assertEquals("アメリカ・カナダなどの番号", country("+1 202-555-0100"))
        assertEquals("ロシア・カザフスタンの番号", country("+7 495 000-00-00"))
        assertEquals("国不明の番号", country("+999 0000 0000"))
        assertEquals("国不明の番号", country("2079460000"))
        assertEquals("国不明", country(""))
    }

    @Test fun theKindOfANumberInJapan() {
        assertEquals("名古屋周辺の固定電話", kind("052-951-1611"))
        assertEquals("名古屋周辺の固定電話", kind("+81 52-951-1611"))
        assertEquals("東京周辺の固定電話", kind("03-0000-0000"))
        assertEquals("携帯電話", kind("080-1000-0000"))
        assertEquals("IP 電話", kind("050-0000-0000"))
        assertEquals("通話料無料の番号", kind("0120-000-000"))
        assertEquals("通話料無料の番号", kind("0800-000-0000"))
        assertEquals("ナビダイヤル (0570)", kind("0570-000-000"))
        assertEquals("", kind("+44 20 7946 0000"))
    }

    @Test fun onlyWholeNumbersAreLookedUp() {
        for (raw in listOf("", "117", "110", "+81110", "*67", "0529511", "#7119")) assertFalse(raw, NumberOrigin.of(raw).searchable)
        for (raw in listOf("0529511611", "+442079460000")) assertTrue(raw, NumberOrigin.of(raw).searchable)
        assertEquals("0529511611", NumberOrigin.of("184-052-951-1611").key)
        assertEquals(Kind.LANDLINE, NumberOrigin.of("186-052-951-1611").kind)
        assertEquals(Place.JAPAN, NumberOrigin.of("+81-52-951-1611").place)
    }

    @Test fun aShortNumberHasANameWithoutASearch() {
        assertEquals("時報", kind("117"))
        assertEquals("時報", kind("+81117"))
        assertEquals("警察相談専用電話", kind("#9110"))
        // It has ended, and 151 is another service with each network.
        for (raw in listOf("177", "104", "151", "#1234")) assertEquals(raw, "短い番号のため、調べません", kind(raw))
        for (raw in listOf("110", "118", "119")) assertEquals("The card has its own hint", "", kind(raw))
        for (raw in listOf("117", "#9110", "151")) assertFalse(NumberOrigin.of(raw).searchable)
        assertEquals("時報", NumberTexts(context).plain(NumberOrigin.of("117")).verdict)
        assertEquals("", NumberTexts(context).service("151"))
    }

    @Test fun aNumberFromAbroadThatEndsLikeThePolice() {
        assertTrue(NumberOrigin.of("+44 20 0000 0110").likePolice)
        assertFalse(NumberOrigin.of("03-0000-0110").likePolice)
        val check = NumberTexts(context).of(NumberOrigin.of("+44 20 0000 0110"), NumberFinding(0), outgoing = false)
        assertEquals("警察は国際電話を使いません", check.detail)
    }

    @Test fun theWordsNeverClaimThatACallIsSafe() {
        val texts = NumberTexts(context)
        val origin = NumberOrigin.of("052-951-1611")
        val police = NumberFinding(0, "愛知県警察本部", published = true)
        texts.of(origin, police, outgoing = false).let {
            assertEquals("愛知県警察本部の番号として公表", it.verdict)
            assertEquals(CallerCheck.Tone.KNOWN, it.tone)
            assertTrue(it.detail.startsWith("番号は偽装できます"))
        }
        assertEquals("名古屋周辺の固定電話", texts.of(origin, police, outgoing = true).detail)
        texts.of(origin, police.copy(reports = 2), outgoing = false).let {
            assertEquals("愛知県警察本部の番号として公表", it.verdict)
            assertEquals("迷惑電話の報告あり (2 サイト)", it.detail)
            assertEquals(CallerCheck.Tone.WARNING, it.tone)
        }
        assertEquals("愛知県警察本部の可能性", texts.of(origin, police.copy(published = false), outgoing = false).verdict)
        assertEquals("不明 ・ 1 サイトに迷惑電話の報告", texts.of(origin, NumberFinding(0, reports = 1), outgoing = false).verdict)
        assertEquals("不明 ・ 手がかりが見つかりません", texts.of(origin, NumberFinding(0), outgoing = false).verdict)
        texts.plain(origin).let { assertEquals("名古屋周辺の固定電話", it.verdict); assertFalse(it.unusual) }
    }
}
