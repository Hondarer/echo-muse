package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CommandFailure
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MuseReactionsTest {
    private val shown = mutableListOf<String>()

    private fun call(emoji: String, react: (String) -> Unit = { shown += it }) =
        MuseReactions.run(JSONObject().put("emoji", emoji), react)

    @Test fun showsOneEmoji() {
        assertTrue(call(" 😊 ").getBoolean("shown"))
        assertEquals(listOf("😊"), shown)
    }

    @Test fun saysWhyNothingIsShown() {
        for (text in listOf("", "smile", "いいね", ":+1:")) {
            val result = call(text)
            assertFalse(result.getBoolean("shown"))
            assertEquals("Send one emoji.", result.getString("reason"))
        }
        val result = call("😊") { throw MuseReactions.noCall() }
        assertFalse(result.getBoolean("shown"))
        assertTrue(result.getString("reason").startsWith("No call is active."))
        assertEquals(emptyList<String>(), shown)
    }

    @Test fun namesTheChatReactionThatFailsInCalls() {
        val guide = requireNotNull(EchoMuseRuntime.buildDeviceDescription("test").guide)
        assertTrue(guide.contains("Never use `muse.react_to_user_message` in a call"))
    }
}
