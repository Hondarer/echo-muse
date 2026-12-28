package jp.nuits.echomuse.service

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.drawable.Drawable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant

class EarlyWarningsTest {
    private val areas = File("src/main/assets/${MapAreas.QUAKE_AREAS}").useLines { MapAreas(it) }
    private val tokyo = Region("1000001", "東京都", "千代田区", "Tokyo", "Chiyoda", 35.694, 139.762)
    private val state = MutableStateFlow(EchoMuseUiState(weather = WeatherState(region = tokyo)))
    private val log = mutableListOf<String>()
    private var now = Instant.parse("2026-12-28T10:00:10Z")

    private object Picture : Drawable() {
        override fun draw(canvas: Canvas) = Unit
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = 0
    }

    private val center = EarlyWarnings(
        state, { state.value.weather.region }, { areas }, { warning, _, home ->
            assertEquals("350", home)
            EarlyWarningScreen(warning, Picture, 0f, 0f, 1f)
        },
        object : EarlyWarnings.Actions {
            override fun wakeScreen() { log += "wake" }
            override fun alarm() { log += "alarm" }
        }, { now }, EarlyWarnings.Timing(shownMs = 150, cancelledMs = 50),
    )

    /** In the form that AXIS documents. [here] is the forecast for 東京都２３区. */
    private fun message(here: String?, strongest: String = here ?: "4", at: String = "10:00:08", cancel: Boolean = false, training: Boolean = false, longitude: Double = 140.7) = JSONObject(
        """{"Title": "緊急地震速報（予報）", "OriginDateTime": "2026-12-28T10:00:00Z", "ReportDateTime": "2026-12-28T${at}Z", "EventID": "1", "Serial": 5,
        "Hypocenter": {"Code": 471, "Name": "千葉県東方沖", "Coordinate": [$longitude, 35.6], "Depth": "10km"},
        "Intensity": "$strongest", "Magnitude": "5.3", "Flag": {"is_final": false, "is_cancel": $cancel, "is_training": $training},
        "Forecast": [${here?.let { """{"Code": 350, "Name": "東京都２３区", "Intensity": {"From": "$it", "To": "$it", "Description": ""}}""" }.orEmpty()}], "Text": ""}""",
    )

    private fun receive(message: JSONObject) = center.receive(EarlyWarning.of(message)!!)

    @Test fun readsTheForm() {
        val warning = EarlyWarning.of(message("5-"))!!
        assertEquals(ExpectedShaking(Shaking.FIVE_LOW, Shaking.FIVE_LOW), warning.areas["350"])
        assertEquals(35.6 to 140.7, warning.latitude to warning.longitude)
        assertEquals(5.3, warning.magnitude!!, 0.0)
        val open = message("5-").apply { getJSONArray("Forecast").getJSONObject(0).getJSONObject("Intensity").put("To", "over") }
        assertNull(EarlyWarning.of(open)!!.areas["350"]!!.to)
        // Unknown values, and what must never pass for a warning.
        val vague = message(null, "不明").put("Magnitude", "Ｍ不明").put("OriginDateTime", JSONObject.NULL)
        assertNull(EarlyWarning.of(vague)!!.run { strongest ?: magnitude ?: occurred })
        assertNull(EarlyWarning.of(message("7", training = true)))
        assertNull(EarlyWarning.of(message("7").apply { remove("Flag") }))
        assertNull(EarlyWarning.of(JSONObject()))
    }

    @Test fun warnsOnceAndAgainWhenItBecomesDangerous() {
        receive(message("4"))
        assertEquals(listOf("alarm", "wake"), log)
        receive(message("4", at = "10:00:09"))
        assertEquals(2, log.size)
        assertEquals(Instant.parse("2026-12-28T10:00:09Z"), state.value.earlyWarning!!.warning.reported)
        // Out of order.
        receive(message("7", at = "10:00:07"))
        assertEquals(2, log.size)
        receive(message("5+", at = "10:00:10"))
        assertEquals(4, log.size)
    }

    @Test fun followsTheSettings() {
        state.update { it.copy(earlyWarningFrom = Shaking.FIVE_LOW, earlyWarningSound = false) }
        receive(message("4"))
        assertNull(state.value.earlyWarning)
        receive(message("5-", at = "10:00:09"))
        assertEquals(listOf("wake"), log)
        assertNotNull(state.value.earlyWarning)
    }

    @Test fun usesTheDistanceBelowFour() {
        // No areas are given then.
        receive(message(null, "3"))
        assertTrue(log.isEmpty())
        state.update { it.copy(earlyWarningFrom = Shaking.TWO) }
        receive(message(null, "3", at = "10:00:09"))
        assertEquals(listOf("alarm", "wake"), log)
        val home = areas.at(tokyo.latitude, tokyo.longitude).code
        assertNull(EarlyWarning.of(message(null, "3", longitude = 143.5))!!.strength(home, tokyo))
        assertEquals(Shaking.THREE, EarlyWarning.of(message(null, "5+", longitude = 140.0))!!.strength(home, tokyo))
        assertNull(EarlyWarning.of(message(null, "1"))!!.strength(home, tokyo).takeIf { it != Shaking.ONE })
    }

    @Test fun ignoresOldOnesAndCancels() = runBlocking {
        val running = launch { center.run() }
        now = Instant.parse("2026-12-28T10:05:00Z")
        receive(message("7"))
        assertTrue(log.isEmpty())
        now = Instant.parse("2026-12-28T10:00:10Z")
        // Nothing to take back.
        receive(message(null, at = "10:00:05", cancel = true))
        assertNull(state.value.earlyWarning)
        val other = message("5-").put("EventID", "2")
        receive(other)
        receive(message(null, at = "10:00:10", cancel = true).put("EventID", "2"))
        assertTrue(state.value.earlyWarning!!.warning.cancelled)
        // Not brought back by a late report.
        receive(other)
        assertTrue(state.value.earlyWarning!!.warning.cancelled)
        assertEquals(2, log.size)
        delay(120)
        assertNull(state.value.earlyWarning)
        running.cancel()
    }

    @Test fun closesByItself() = runBlocking {
        val running = launch { center.run() }
        center.sample(tokyo, "見本")
        assertTrue(state.value.earlyWarning!!.warning.sample)
        assertEquals(Shaking.FIVE_LOW, state.value.earlyWarning!!.warning.areas["350"]!!.from)
        delay(300)
        assertNull(state.value.earlyWarning)
        running.cancel()
    }
}
