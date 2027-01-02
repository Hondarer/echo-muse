package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CommandFailure
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MuseCallsTest {
    private var state = EchoMuseUiState(isPaired = true, hasMicPermission = true)
    private var quiet = true
    private var inCall = false
    private var works = true
    private var duringChime: suspend () -> Unit = {}
    private val events = mutableListOf<String>()
    private val calls = MuseCalls({ state }, { inCall }, { quiet }, { events += "chime"; duringChime() }, { name ->
        if (name == "nowhere") throw CommandFailure("unknown_chat", "") else if (name == "Main") null else "id-$name"
    }, { events += it.topic; works })

    private fun start(topic: Any? = "薬の時間") = runBlocking { calls.start(JSONObject().put("topic", topic)) }

    private fun JSONObject.reasons() = getJSONArray("blocked_by").let { all -> List(all.length(), all::getString) }

    @Test fun aCallStartsAfterTheChime() {
        assertTrue(start().getBoolean("started"))
        assertEquals(listOf("chime", "薬の時間"), events)
    }

    @Test fun museGetsTheReasonsAndNothingSounds() {
        for ((st, reason) in listOf(
            state.copy(autoCalls = false) to "turned_off", state.copy(nightDimEnabled = true) to "night_mode", state.copy(callPhase = CallPhase.LISTENING) to "in_call",
            state.copy(music = NowPlaying("a", "b", playing = true)) to "music_playing", state.copy(hardwareMicMuted = true) to "microphone_muted",
            state.copy(heldNotices = setOf("a")) to "notice_first", state.copy(suspendedVmId = "vm") to "unavailable", state.copy(hasMicPermission = false) to "unavailable",
        )) {
            state = st
            val result = start()
            assertFalse(result.getBoolean("started"))
            assertEquals(listOf(reason), result.reasons())
        }
        state = EchoMuseUiState(isPaired = true, hasMicPermission = true)
        quiet = false
        assertEquals(listOf("room_not_quiet_for_30_seconds"), start().reasons())
        assertEquals(emptyList<String>(), events)
    }

    @Test fun whatHappensDuringTheChimeCounts() {
        // The chime itself makes the room loud, which does not count.
        duringChime = { quiet = false }
        assertTrue(start().getBoolean("started"))
        quiet = true
        duringChime = { inCall = true }
        assertEquals(listOf("in_call"), start().reasons())
        inCall = false
        duringChime = { assertEquals(listOf("call_starting"), calls.start(JSONObject().put("topic", "b")).reasons()) }
        assertTrue(start().getBoolean("started"))
        duringChime = {}
        works = false
        assertEquals(listOf("unavailable"), start().reasons())
    }

    @Test fun theResultGoesToTheChatThatMuseNames() {
        fun to(chat: Any?) = runBlocking { calls.start(JSONObject().put("topic", "a").put("report_to", chat)) }
        start()
        assertEquals(null, calls.last!!.chat)
        to("Side")
        assertEquals("id-Side", calls.last!!.chat)
        to("Main")
        assertEquals(null, calls.last!!.chat)
        val before = calls.last
        events.clear()
        assertEquals("unknown_chat", assertThrows(CommandFailure::class.java) { to("nowhere") }.code)
        for (bad in listOf(5, " ")) assertEquals("invalid_params", assertThrows(CommandFailure::class.java) { to(bad) }.code)
        assertEquals(emptyList<String>(), events)
        works = false
        to("Side")
        // A call that did not start has no result.
        assertEquals(before, calls.last)
    }

    @Test fun needsATopic() {
        for (topic in listOf(null, " ", 5, "a".repeat(MuseCalls.MAX_TOPIC + 1))) {
            assertEquals("invalid_params", assertThrows(CommandFailure::class.java) { start(topic) }.code)
        }
        assertEquals(emptyList<String>(), events)
    }
}
