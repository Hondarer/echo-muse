package jp.nuits.echomuse.ui

import jp.nuits.echomuse.service.BubbleColor
import jp.nuits.echomuse.service.CallTranscript
import jp.nuits.echomuse.service.UserLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionBubblesTest {
    private fun CallTranscript.messages() = snapshot().run { captionMessages(text, userParts, reactions) }

    @Test
    fun eachMessageAndParagraphGetsItsBubble() {
        val transcript = CallTranscript().apply {
            turnStarted(0)
            user(UserLine("1", "Draw a cat."), 0)
            react("🎨", true, 0)
            update("a", "Sure.\n\nHere it is.", true)
            user(UserLine("2", "Thanks."), 0)
            user(UserLine("3", "Bye."), 0)
        }
        assertEquals(
            listOf(
                CaptionMessage("Draw a cat.", user = true, reaction = "🎨"),
                CaptionMessage("Sure.", user = false),
                CaptionMessage("Here it is.", user = false),
                CaptionMessage("Thanks.", user = true),
                CaptionMessage("Bye.", user = true),
            ),
            transcript.messages(),
        )
    }

    @Test
    fun rangesOutsideTheTextAreIgnored() {
        assertEquals(listOf(CaptionMessage("Hi", user = false)), captionMessages("Hi", listOf(0..9), listOf(4..5)))
        assertEquals(emptyList<CaptionMessage>(), captionMessages("", emptyList(), emptyList()))
    }

    @Test
    fun onlyANewEmojiMoves() {
        fun line(text: String, reaction: String? = null) = CaptionMessage(text, user = true, reaction = reaction)
        val reply = CaptionMessage("Sure.", user = false)
        val old = listOf(line("A", "🎨"), reply, line("B"))
        assertEquals(BadgePop.BADGE, badgePop(old, listOf(line("A", "🎨"), reply, line("B", "🐇"))))
        // The first line of the captions left at the same time.
        assertEquals(BadgePop.BADGE, badgePop(old, listOf(reply, line("B", "🐇"))))
        assertEquals(BadgePop.NONE, badgePop(old, old + reply))
        val reacted = listOf(line("A"), line("B", "🐇"))
        assertEquals(BadgePop.NONE, badgePop(reacted, listOf(line("A"), line("B, please", "🐇"), reply)))
        assertEquals(BadgePop.EMOJI, badgePop(reacted, listOf(line("A"), line("B", "🔍"))))
        // The next line of the user can bring the same emoji.
        assertEquals(BadgePop.BADGE, badgePop(reacted, reacted + line("C", "🐇")))
        assertEquals(BadgePop.NONE, badgePop(reacted, reacted + line("C")))
    }

    @Test
    fun movementStartsEmptyAndComesToRest() {
        assertEquals(0f, popScale(0f), 1e-3f)
        assertEquals(1f, popScale(1f), 0f)
        assertEquals(0f, popSway(0f), 0f)
        assertEquals(0f, popSway(1f), 0f)
        val scales = (0..100).map { popScale(it / 100f) }
        assertTrue(scales.min() > -1e-3f && scales.max() in 1.05f..1.2f)
    }

    @Test
    fun storedColorIsReadBack() {
        BubbleColor.entries.forEach { assertEquals(it, BubbleColor.of(it.key)) }
        assertEquals(BubbleColor.BROWN, BubbleColor.of(null))
        assertEquals(BubbleColor.BROWN, BubbleColor.of("other"))
    }
}
