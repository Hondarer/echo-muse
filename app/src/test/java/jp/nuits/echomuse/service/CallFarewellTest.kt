package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallFarewellTest {
    private val farewell = CallFarewell()

    @Test fun goodbyesAreRecognized() {
        for (text in listOf(
            "バイバイ", "ばいばーい!", "バイバ〜イ", "ありがとう、バイバイ。", "ありがとうバイバイ", "バイバイ、もふこ", "バイバイもふ子ちゃん",
            "じゃあね", "じゃーね。", "じゃあ、またね!", "それじゃあ また明日ね", "じゃあまた", "さようなら", "さよなら。",
            "おやすみ", "もふこ、おやすみなさい。", "ありがとう おやすみ", "Bye!", "Thanks, goodbye.", "Good night, Muse", "See you later",
        )) assertTrue(text, CallFarewell.isFarewell(text))
    }

    @Test fun otherLinesAreNot() {
        for (text in listOf(
            "", "。", "もふこ", "バイバイって英語で何て言うの", "バイバイは英語で?", "さよならの歌を歌って", "バイバイ、やっぱり待って",
            "明日はおやすみ", "会議はまた明日", "またあとでって言って", "Nice to see you", "Bye is a short word", "天気を教えて",
        )) assertFalse(text, CallFarewell.isFarewell(text))
    }

    /** Feeds a level every 100 ms and returns how long it took until the call ended, or null. */
    private fun end(from: Long, until: Long, complete: Boolean = false): Long? =
        (from..until step 100).firstOrNull { farewell.ended(false, complete, it) }

    @Test fun theCallEndsAfterTheReply() {
        assertTrue(farewell.heard("バイバイ", 0))
        assertEquals(null, end(0, 900))
        for (now in 1_000L..3_000L step 100) assertFalse(farewell.ended(true, false, now))
        assertEquals(null, end(3_100, 3_900))
        assertFalse(farewell.ended(true, false, 4_000))
        assertEquals(5_500L, end(4_100, 20_000))
        assertEquals(null, end(5_600, 60_000))
    }

    @Test fun aReplyBeforeTheTextOrNoReplyEndsTheCallToo() {
        assertFalse(farewell.ended(true, false, 0))
        farewell.heard("バイバイ", 1_000)
        assertEquals(9_000L, end(1_000, 20_000))
    }

    @Test fun otherWordsBeforeTheEndKeepTheCallOpen() {
        farewell.heard("バイバイ", 100)
        assertFalse(farewell.answered)
        farewell.ended(true, false, 1_000)
        assertTrue(farewell.answered)
        assertEquals(null, end(1_100, 1_900))
        assertFalse(farewell.heard("やっぱり天気を教えて", 1_950))
        assertFalse(farewell.answered)
        assertEquals(null, end(2_000, 60_000))
    }

    @Test fun aRefusalEndsTheCallEvenIfItsTextComesLate() {
        farewell.leave(0)
        assertFalse(farewell.heard("あとで", 500))
        farewell.ended(true, false, 1_000)
        assertEquals(2_500L, end(1_100, 20_000))
        farewell.leave(30_000)
        farewell.heard("やっぱり聞かせて", 34_000)
        assertEquals(null, end(34_100, 60_000))
    }

    @Test fun aCompleteReplyEndsTheCallAfterOneSecond() {
        farewell.heard("バイバイ", 0)
        farewell.ended(true, false, 1_000)
        assertEquals(2_000L, end(1_100, 60_000, complete = true))
    }
}
