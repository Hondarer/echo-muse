package jp.nuits.echomuse.service

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.LocalDateTime

class WeatherTest {
    private val region = Region("1000001", "東京都", "千代田区", "Tokyo", "Chiyoda", 35.6940123, 139.75)

    private fun body(rain: String = "[10, 60]"): String {
        val times = (0 until 48).map { LocalDateTime.of(2026, 12, 28, 0, 0).plusHours(it.toLong()) }
        return """{
            "current": {"time": "2026-12-28T10:15", "temperature_2m": 7.6, "weather_code": 2, "is_day": 1},
            "hourly": {
                "time": [${times.joinToString { "\"$it\"" }}],
                "temperature_2m": [${times.indices.joinToString { if (it == 47) "null" else "${it - 1.4}" }}],
                "weather_code": [${times.joinToString { if (it.hour == 15) "61" else "0" }}],
                "is_day": [${times.joinToString { if (it.hour in 7..16) "1" else "0" }}]
            },
            "daily": {"temperature_2m_max": [11.4, 9], "temperature_2m_min": [-0.4, 1], "precipitation_probability_max": $rain}
        }"""
    }

    @Test fun readsAForecast() {
        val forecast = Weather.parse(body())
        assertEquals(listOf(Sky.PARTLY, 8, 11, 0, 10), forecast.run { listOf(sky, temperature, high, low, rainChance) })
        assertEquals("the empty last hour is left out", 47, forecast.hours.size)
        assertNull(Weather.parse(body("[null, 60]")).rainChance)
    }

    @Test fun picksTheNextThreeHourSteps() {
        val forecast = Weather.parse(body())
        val next = forecast.upcoming(LocalDateTime.of(2026, 12, 28, 12, 0))
        assertEquals(listOf(15, 18, 21, 0, 3), next.map { it.time.hour })
        assertEquals(listOf(Sky.RAIN, Sky.CLEAR_NIGHT), next.take(2).map { it.sky })
        assertEquals(14, next[0].temperature)
        assertEquals(2, forecast.upcoming(LocalDateTime.of(2026, 12, 29, 17, 30)).size)
        assertEquals(listOf(13, 14, 15), forecast.upcoming(LocalDateTime.of(2026, 12, 28, 12, 0), 3, step = 1).map { it.time.hour })
    }

    @Test fun groupsWeatherCodes() {
        val expected = mapOf(
            0 to Sky.CLEAR, 1 to Sky.CLEAR, 2 to Sky.PARTLY, 3 to Sky.CLOUDY, 45 to Sky.FOG, 51 to Sky.RAIN, 67 to Sky.RAIN,
            71 to Sky.SNOW, 77 to Sky.SNOW, 80 to Sky.RAIN, 86 to Sky.SNOW, 95 to Sky.THUNDER, 99 to Sky.THUNDER,
        )
        assertEquals(expected, expected.mapValues { Weather.sky(it.key, true) })
        assertEquals(Sky.CLEAR_NIGHT, Weather.sky(0, false))
        assertEquals(Sky.PARTLY_NIGHT, Weather.sky(2, false))
    }

    @Test fun sendsOnlyThePositionOfTheCity() {
        val address = Weather.address(region)
        assertEquals("api.open-meteo.com", address.host)
        assertEquals("35.694", address.queryParameter("latitude"))
        assertEquals("139.750", address.queryParameter("longitude"))
        assertTrue("1000001" !in address.toString())
    }

    @Test fun reportsFailuresWithoutAForecast() = runBlocking<Unit> {
        assertTrue(Weather { WebText.Reply(200, body()) }.updates(region) { 0 }.first().isSuccess)
        for (get in listOf<suspend (okhttp3.HttpUrl) -> WebText.Reply>(
            { WebText.Reply(500, "") }, { WebText.Reply(200, "<html>") }, { throw IOException() },
        )) assertTrue(Weather(get).updates(region) { 0 }.take(1).toList().single().isFailure)
    }

    @Test fun refusesErrorPages() {
        assertThrows(IOException::class.java) { runBlocking { Weather { WebText.Reply(429, body()) }.load(region) } }
    }
}
