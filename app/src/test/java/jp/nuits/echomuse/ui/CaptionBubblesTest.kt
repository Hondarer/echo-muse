package jp.nuits.echomuse.ui

import jp.nuits.echomuse.service.BubbleColor
import jp.nuits.echomuse.service.CallTranscript
import jp.nuits.echomuse.service.UserLine
import org.junit.Assert.assertEquals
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
    fun storedColorIsReadBack() {
        BubbleColor.entries.forEach { assertEquals(it, BubbleColor.of(it.key)) }
        assertEquals(BubbleColor.BROWN, BubbleColor.of(null))
        assertEquals(BubbleColor.BROWN, BubbleColor.of("other"))
    }
}
