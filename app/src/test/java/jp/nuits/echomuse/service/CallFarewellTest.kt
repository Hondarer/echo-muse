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
    private fun end(from: Long, until: Long): Long? =
        (from..until step 100).firstOrNull { farewell.ended(false, it) }

    @Test fun theCallEndsAfterTheReply() {
        assertTrue(farewell.heard("バイバイ", 0))
        assertEquals(null, end(0, 900))
        for (now in 1_000L..3_000L step 100) assertFalse(farewell.ended(true, now))
        assertEquals(null, end(3_100, 3_900))
        assertFalse(farewell.ended(true, 4_000))
        assertEquals(5_500L, end(4_100, 20_000))
        assertEquals(null, end(5_600, 60_000))
    }

    @Test fun aReplyBeforeTheTextOrNoReplyEndsTheCallToo() {
        assertFalse(farewell.ended(true, 0))
        farewell.heard("バイバイ", 1_000)
        assertEquals(9_000L, end(1_000, 20_000))
    }

    @Test fun otherWordsBeforeTheEndKeepTheCallOpen() {
        farewell.heard("バイバイ", 100)
        assertFalse(farewell.answered)
        farewell.ended(true, 1_000)
        assertTrue(farewell.answered)
        assertEquals(null, end(1_100, 1_900))
        assertFalse(farewell.heard("やっぱり天気を教えて", 1_950))
        assertFalse(farewell.answered)
        assertEquals(null, end(2_000, 60_000))
    }

    @Test fun aRefusalEndsTheCallEvenIfItsTextComesLate() {
        farewell.leave(0)
        assertFalse(farewell.heard("あとで", 500))
        farewell.ended(true, 1_000)
        assertEquals(2_500L, end(1_100, 20_000))
        farewell.leave(30_000)
        farewell.heard("やっぱり聞かせて", 34_000)
        assertEquals(null, end(34_100, 60_000))
    }

    @Test fun museEndsTheCallAfterItsLastWords() {
        farewell.leave(100, byMuse = true)
        assertTrue(farewell.pending)
        assertFalse(farewell.answered)
        for (now in 500L..2_000 step 100) assertFalse(farewell.ended(true, now))
        assertTrue(farewell.answered)
        assertEquals(3_500L, end(2_100, 20_000))
        assertTrue(farewell.byMuse)
        assertEquals("Without words, as after a refusal", 8_100L, CallFarewell().run {
            leave(100, byMuse = true)
            (0..20_000L step 100).firstOrNull { ended(false, it) }
        })
    }

    @Test fun museEndsTheCallOnlyWhenItsWorkIsDone() {
        farewell.leave(0, byMuse = true)
        for (now in 0L..6_000 step 100) assertFalse(farewell.ended(now in 1_000..2_000, now, busy = true))
        assertEquals("the words were long over", 6_100L, (6_100L..20_000 step 100).firstOrNull { farewell.ended(false, it) })
        // Work before the words does not count as the words.
        farewell.leave(30_000, byMuse = true)
        for (now in 30_000L..40_000 step 100) assertFalse(farewell.ended(false, now, busy = true))
        assertFalse(farewell.ended(true, 40_500))
        assertEquals(42_000L, end(40_600, 60_000))
    }

    @Test fun museWaitsForItsWorkOnlyForAWhile() {
        farewell.leave(0, byMuse = true)
        farewell.ended(true, 500)
        assertEquals(CallFarewell.HOLD_MS, (600L..60_000 step 100).firstOrNull { farewell.ended(false, it, busy = true) })
        // A goodbye of the user does not wait for the work.
        farewell.heard("バイバイ", 100_000)
        assertFalse(farewell.byMuse)
        farewell.ended(true, 100_500)
        assertEquals(102_000L, (100_600L..160_000 step 100).firstOrNull { farewell.ended(false, it, busy = true) })
    }

    @Test fun whatTheUserBeginsAfterTheEndKeepsTheCallOpen() {
        farewell.leave(100, byMuse = true)
        farewell.began("new")
        // Muse answers before the text arrives.
        farewell.ended(true, 1_000)
        assertEquals(null, end(1_100, 5_000))
        // The text of what the user said before the command.
        farewell.said("old", "じゃあお願い")
        assertEquals(null, end(5_100, 6_000))
        farewell.said("new", "あ、もう一つ")
        assertFalse(farewell.pending)
        assertEquals(null, end(6_100, 60_000))
    }

    @Test fun aGoodbyeOrNothingThatTheUserBeginsStillEndsTheCall() {
        for (text in listOf("バイバイ", "")) {
            val goodbye = CallFarewell()
            goodbye.leave(100, byMuse = true)
            goodbye.began("new")
            goodbye.ended(true, 1_000)
            goodbye.said("new", text)
            assertEquals(text, 2_500L, (1_100L..20_000 step 100).firstOrNull { goodbye.ended(false, it) })
            assertTrue(goodbye.byMuse)
        }
    }

    @Test fun whatTheUserBeginsAfterTheAnswerDoesNotKeepTheCall() {
        farewell.leave(0, byMuse = true)
        farewell.ended(true, 500)
        farewell.began("new")
        farewell.said("new", "待って")
        assertEquals(2_000L, end(600, 20_000))
    }

    @Test fun theLateTextOfAnEarlierLineDoesNotKeepTheEndOfMuse() {
        farewell.leave(0, byMuse = true)
        assertFalse(farewell.heard("うん、ありがとう", 2_000))
        farewell.ended(true, 2_500)
        assertEquals(4_000L, end(2_600, 20_000))
    }

    @Test fun videoCallsTakeTheNextLineForWhatTheUserBegan() {
        farewell.leave(100, byMuse = true)
        farewell.began(null)
        assertFalse(farewell.heard("待って", 1_000))
        assertFalse(farewell.pending)
        assertEquals(null, end(1_100, 60_000))
    }

    @Test fun wordsWithoutAMicrophoneEndTheCallAMomentLater() {
        farewell.spoke(1_000)
        assertTrue(farewell.answered)
        assertEquals(2_500L, end(1_000, 20_000))
        assertTrue(farewell.byMuse)
    }

}
