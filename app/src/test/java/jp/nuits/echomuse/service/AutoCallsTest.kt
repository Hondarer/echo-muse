package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CommandFailure
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoCallsTest {
    private val region = WeatherState(region = Region("100-0001", "東京都", "千代田区", "Tokyo", "Chiyoda", 35.69, 139.75))
    private val state = EchoMuseUiState(weather = region)

    private fun blocked(st: EchoMuseUiState, kind: String, quiet: Boolean = true) = AutoCalls.describe(st, quiet).getJSONObject(kind).let { entry ->
        val reasons = entry.getJSONArray("blocked_by").let { all -> List(all.length(), all::getString) }
        assertEquals(reasons.isEmpty(), entry.getBoolean("can_call"))
        reasons
    }

    @Test fun takesOnlyTrueOrFalse() {
        assertTrue(AutoCalls.enabled(JSONObject().put("enabled", true)))
        assertFalse(AutoCalls.enabled(JSONObject().put("enabled", false)))
        for (params in listOf(JSONObject(), JSONObject().put("enabled", "false"), JSONObject().put("enabled", 0))) {
            assertEquals("invalid_params", assertThrows(CommandFailure::class.java) { AutoCalls.enabled(params) }.code)
        }
    }

    @Test fun tellsWhetherItIsTurnedOn() {
        assertTrue(AutoCalls.describe(state, quiet = true).getBoolean("enabled"))
        assertFalse(AutoCalls.describe(state.copy(autoCalls = false), quiet = true).getBoolean("enabled"))
        assertEquals(listOf("turned_off"), blocked(state.copy(autoCalls = false), "notices"))
    }

    @Test fun tellsWhatPreventsACall() {
        assertEquals(emptyList<String>(), blocked(state, "notices"))
        assertEquals(emptyList<String>(), blocked(state, "disasters", quiet = false))
        assertEquals(listOf("room_not_quiet_for_30_seconds"), blocked(state, "notices", quiet = false))
        // The room is quiet only for a microphone that hears it.
        assertEquals(listOf("microphone_muted"), blocked(state.copy(hardwareMicMuted = true), "notices", quiet = false))
        assertEquals(listOf("turned_off", "night_mode"), blocked(state.copy(autoCalls = false, nightDimEnabled = true), "disasters"))
        val music = state.copy(music = NowPlaying("a", "b", playing = true))
        assertEquals(listOf("music_playing"), blocked(music, "notices"))
        assertEquals(listOf("music_playing"), blocked(music, "news"))
        assertEquals(listOf("music_playing"), blocked(music, "earthquakes"))
        assertEquals(emptyList<String>(), blocked(music, "disasters"))
        assertEquals(listOf("no_region_set"), blocked(state.copy(weather = WeatherState()), "disasters"))
        assertEquals(listOf("no_region_set"), blocked(state.copy(weather = WeatherState()), "earthquakes"))
    }

    @Test fun tellsInACallHowItIsAfterwards() {
        val call = state.copy(callPhase = CallPhase.LISTENING)
        assertTrue(AutoCalls.describe(call, quiet = false).getBoolean("in_call"))
        assertEquals(emptyList<String>(), blocked(call, "notices", quiet = false))
    }

    @Test fun theButtonTellsWhetherACallWouldStart() {
        val ready = state.copy(isPaired = true, hasMicPermission = true, autoCallReady = true)
        assertTrue(ready.startsCallNow)
        assertFalse("The room is not quiet", ready.copy(autoCallReady = false).startsCallNow)
        for (blocked in listOf(
            ready.copy(autoCalls = false), ready.copy(nightDimEnabled = true), ready.copy(hardwareMicMuted = true), ready.copy(isPaired = false),
            ready.copy(music = NowPlaying("a", "b", playing = true)), ready.copy(callPhase = CallPhase.LISTENING), ready.copy(suspendedVmId = "vm"),
        )) assertFalse(blocked.startsCallNow)
    }

    @Test fun readsNotificationsWhereANoticeWouldStartACall() {
        assertTrue(AutoCalls.mayRead(state, quiet = true))
        assertFalse("The user wants no voice", AutoCalls.mayRead(state.copy(autoCalls = false), quiet = true))
        assertFalse(AutoCalls.mayRead(state, quiet = false))
        for (blocked in listOf(state.copy(music = NowPlaying("a", "b", playing = true)), state.copy(hardwareMicMuted = true), state.copy(nightDimEnabled = true))) {
            assertFalse(AutoCalls.mayRead(blocked, quiet = true))
        }
    }

    @Test fun nothingIsReadAtZeroPercent() {
        val reads = EchoMuseUiState()
        assertTrue(AutoCalls.readsAloud(reads))
        for (ratio in listOf(10, 100, 200)) assertTrue("$ratio", AutoCalls.readsAloud(reads.copy(noticeRatio = ratio)))
        assertFalse(AutoCalls.readsAloud(reads.copy(noticeRatio = 0)))
        assertFalse(AutoCalls.readsAloud(reads.copy(readsIphone = false)))
        assertFalse(AutoCalls.readsAloud(reads.copy(autoCalls = false)))
    }

    @Test fun theButtonDoesNotFlicker() {
        val steady = AutoCalls.Steady()
        assertFalse(steady.update(true, 1_000))
        assertFalse(steady.update(true, 3_000))
        assertTrue(steady.update(true, 4_000))
        assertFalse(steady.update(false, 5_000))
        assertFalse(steady.update(true, 6_000))
        assertTrue(steady.update(true, 9_000))
    }
}
