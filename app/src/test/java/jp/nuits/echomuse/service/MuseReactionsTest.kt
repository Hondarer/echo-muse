package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CommandFailure
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MuseReactionsTest {
    private val shown = mutableListOf<String>()

    private fun call(emoji: String, react: (String) -> Unit = { shown += it }) =
        MuseReactions.run(JSONObject().put("emoji", emoji), react)

    @Test fun showsOneEmoji() {
        assertEquals("ok", call(" 😊 ").getString("result"))
        assertEquals(listOf("😊"), shown)
    }

    @Test fun refusesTextAndCallsThatHaveEnded() {
        for (text in listOf("", "smile", "いいね", ":+1:")) {
            assertEquals("bad_params", assertThrows(CommandFailure::class.java) { call(text) }.code)
        }
        assertEquals("no_call", assertThrows(CommandFailure::class.java) { call("😊") { throw MuseReactions.noCall() } }.code)
        assertEquals(emptyList<String>(), shown)
    }
}
