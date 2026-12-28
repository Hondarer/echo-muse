package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallTranscriptTest {
    @Test fun finalTextReplacesDeltasAndCanArriveWithoutThem() {
        val transcript = CallTranscript()
        transcript.update("a", "par", false)
        assertEquals("part", transcript.shown("a", "t", false))
        assertEquals("first", transcript.shown("a", "first", true))
        assertEquals("first\n\nsecond", transcript.shown("b", "second", true))
        assertEquals("first\n\nsecond", transcript.shown("b", "second", true))
        assertEquals("x".repeat(2400), transcript.shown("c", "x".repeat(2600), true))
    }

    private fun CallTranscript.shown(id: String?, text: String, final: Boolean): String {
        update(id, text, final)
        return snapshot().text
    }

    private fun CallTranscript.parts() = snapshot().let { shown -> shown.userParts.map { shown.text.substring(it) } }

    @Test fun userLinesKeepTheOrderOfTheConversation() {
        val transcript = CallTranscript()
        transcript.turnStarted(0)
        assertEquals("shown", transcript.user(UserLine("1", "q1"), 0))
        transcript.update("a", "a1", true)
        transcript.turnStarted(0)
        transcript.update("b", "a2", false)
        transcript.update("c", "a3", false)
        // The text comes after the reply has begun, and the reply goes on.
        assertEquals("shown_late", transcript.user(UserLine("2", "q2"), 0))
        transcript.update("c", "+", false)
        assertEquals("q1\n\na1\n\nq2\n\na2\n\na3+", transcript.snapshot().text)
        // A second message in the same turn follows what is already there.
        assertEquals("shown", transcript.user(UserLine("3", "q3"), 0))
        transcript.user(UserLine("2", "Q2!"), 0)
        assertEquals("q1\n\na1\n\nQ2!\n\na2\n\na3+\n\nq3", transcript.snapshot().text)
        assertEquals(listOf("q1", "Q2!", "q3"), transcript.parts())
    }

    @Test fun aLineThatArrivesJustBeforeItsTurnFollowsTheLastReply() {
        val transcript = CallTranscript()
        for (i in 1..3) {
            assertEquals(if (i == 1) "held" else "shown", transcript.user(UserLine("$i", "q$i"), 0))
            transcript.turnStarted(0)
            transcript.update("$i", "a$i", true)
            // More talk in the same turn.
            assertEquals("shown", transcript.user(UserLine("$i+", "q$i+"), 0))
            transcript.update("$i+", "a$i+", true)
            transcript.turnEnded()
        }
        val expected = (1..3).flatMap { listOf("q$it", "a$it", "q$it+", "a$it+") }.joinToString("\n\n")
        assertEquals(expected, transcript.snapshot().text)
    }

    @Test fun aLineBetweenTurnsGoesToTheEndEvenIfTheLastTurnHadNone() {
        val transcript = CallTranscript()
        transcript.turnStarted(0)
        transcript.update("a", "a1", true)
        transcript.turnEnded()
        assertEquals("shown", transcript.user(UserLine("2", "q2"), 0))
        transcript.turnStarted(0)
        transcript.update("b", "a2", true)
        assertEquals("a1\n\nq2\n\na2", transcript.snapshot().text)
    }

    @Test fun messagesFromBeforeTheCallAreNotShown() {
        val old = CallTranscript()
        assertEquals("held", old.user(UserLine("0", "old"), 0))
        assertEquals(false, old.turnStarted(5_001))
        assertEquals("", old.snapshot().text)
        val early = CallTranscript()
        early.user(UserLine("0", "old"), 0)
        early.user(UserLine("1", "q1"), 100)
        assertEquals("a1", early.update("a", "a1", false, 1_000))
        assertEquals("q1\n\na1", early.snapshot().text)
        assertEquals(listOf("q1"), early.parts())
    }

    private fun CallTranscript.reactions() = snapshot().let { shown -> shown.reactions.map { shown.text.substring(it) } }

    @Test fun aReactionFollowsWhatTheUserSaidInTheTurn() {
        val transcript = CallTranscript()
        transcript.turnStarted(0)
        // The emoji can arrive before the text of the user.
        transcript.react("👀", latest = false, 0)
        transcript.user(UserLine("1", "q1"), 1_000)
        transcript.update("a", "a1", true)
        assertEquals("q1\u00a0👀\n\na1", transcript.snapshot().text)
        transcript.react("❤️", latest = false, 1_000)
        assertEquals(listOf("❤️"), transcript.reactions())
        assertEquals(listOf("q1"), transcript.parts())
        transcript.turnEnded()
        // The next turn does not change the line of the last one.
        transcript.turnStarted(2_000)
        transcript.react("🔍", latest = false, 2_000)
        transcript.user(UserLine("2", "q2"), 2_000)
        assertEquals(listOf("❤️", "🔍"), transcript.reactions())
        assertEquals(listOf("q1", "q2"), transcript.parts())
        // A changed text keeps its emoji.
        transcript.user(UserLine("2", "Q2!"), 2_000)
        assertEquals("q1\u00a0❤️\n\na1\n\nQ2!\u00a0🔍", transcript.snapshot().text)
    }

    @Test fun aReactionWithoutItsLineIsDropped() {
        val transcript = CallTranscript()
        transcript.turnStarted(0)
        transcript.react("👀", latest = false, 0)
        transcript.user(UserLine("1", "q1"), 5_001)
        transcript.react("👀", latest = false, 5_001)
        transcript.turnEnded()
        transcript.update("a", "a1", true)
        transcript.react("🔍", latest = false, 6_000)
        transcript.turnEnded()
        transcript.user(UserLine("2", "q2"), 6_000)
        assertEquals("q1\u00a0👀\n\na1\n\nq2", transcript.snapshot().text)
    }

    @Test fun aChosenReactionStaysAndFindsItsLine() {
        val transcript = CallTranscript()
        transcript.turnStarted(0)
        // Before the text of the user, and together with the emoji of the work.
        transcript.choose("😊", latest = false, 0)
        transcript.react("👀", latest = false, 0)
        transcript.user(UserLine("1", "q1"), 1_000)
        transcript.react("🔍", latest = false, 1_000)
        assertEquals("q1\u00a0😊", transcript.snapshot().text)
        assertTrue(transcript.takeNewReaction())
        transcript.update("a", "a1", true)
        transcript.turnEnded()
        // The next turn, with the emoji only after the reply.
        transcript.turnStarted(20_000)
        transcript.user(UserLine("2", "q2"), 20_000)
        transcript.react("🔍", latest = false, 20_000)
        transcript.update("b", "b1", true)
        transcript.turnEnded()
        transcript.choose("🎉", latest = false, 25_000)
        assertEquals("q1\u00a0😊\n\na1\n\nq2\u00a0🎉\n\nb1", transcript.snapshot().text)
        // A turn whose text has not arrived does not change the line before it.
        transcript.turnStarted(40_000)
        transcript.choose("👍", latest = false, 40_000)
        assertEquals(listOf("😊", "🎉"), transcript.reactions())
        transcript.user(UserLine("3", "q3"), 41_000)
        assertEquals(listOf("😊", "🎉", "👍"), transcript.reactions())
    }

    @Test fun theAppFillsInAboutHalfOfTheReactions() {
        val transcript = CallTranscript()
        transcript.turnStarted(0)
        fun say(id: Int, text: String) {
            transcript.user(UserLine("$id", text), id * 10_000L)
            transcript.fill(id * 10_000L + 2_999)
            transcript.fill(id * 10_000L + 3_000)
        }
        say(1, "今日は休み")
        say(2, "散歩した")
        say(3, "ありがとう")
        say(4, "パンを検索して")
        say(5, "地震があったね")
        assertEquals(listOf("😊", "🐰", "🔍"), transcript.reactions())
        // Muse's own emoji takes the place of the app's.
        say(6, "今日も休み")
        transcript.react("👀", latest = true, 64_000)
        assertEquals("👀", transcript.reactions().last())
        assertFalse(transcript.fill(99_000))
    }

    @Test fun userPartsMatchATextThatWasCut() {
        val transcript = CallTranscript()
        transcript.turnStarted(0)
        transcript.user(UserLine("1", "u".repeat(1_000)), 0)
        transcript.update("a", "m".repeat(2_000), true)
        val shown = transcript.snapshot()
        assertEquals(2_400, shown.text.length)
        assertEquals(listOf("u".repeat(398)), transcript.parts())
    }
}
