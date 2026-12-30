package jp.nuits.echomuse.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.time.LocalDateTime
import java.util.Locale
import kotlin.math.roundToInt

enum class Sky { CLEAR, CLEAR_NIGHT, PARTLY, PARTLY_NIGHT, CLOUDY, FOG, RAIN, SNOW, THUNDER }

data class HourForecast(val time: LocalDateTime, val sky: Sky, val temperature: Int)

data class Forecast(
    val sky: Sky,
    val temperature: Int,
    val high: Int,
    val low: Int,
    /** Highest chance of rain today in percent. Null when the source gives none. */
    val rainChance: Int?,
    /** Every hour from the start of today, so that the screen can move on between two downloads. */
    val hours: List<HourForecast>,
) {
    /** The next [count] times of day that divide by [step] hours. */
    fun upcoming(now: LocalDateTime, count: Int = 5, step: Int = 3): List<HourForecast> =
        hours.filter { it.time.isAfter(now) && it.time.hour % step == 0 }.take(count)
}

/** What the weather card shows. [region] is null until the user enters a postal code. */
data class WeatherState(
    val enabled: Boolean = true,
    val region: Region? = null,
    val forecast: Forecast? = null,
    /** No forecast could be downloaded for a while. */
    val failed: Boolean = false,
)

/** Forecasts from Open-Meteo, which needs no key and gets only the position of the city. */
internal class Weather(private val get: suspend (HttpUrl) -> WebText.Reply = WebText::get) {
    suspend fun load(region: Region): Forecast {
        val reply = get(address(region))
        if (reply.status != 200) throw java.io.IOException("HTTP ${reply.status}")
        return parse(reply.body)
    }

    /** Keeps the forecast fresh. An old one stays through short failures and gives way to a notice later. */
    fun updates(region: Region, clock: () -> Long): Flow<Result<Forecast>> = flow {
        var loadedAt: Long? = null
        var failures = 0
        while (true) {
            val result = try {
                Result.success(load(region))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            if (result.isSuccess) {
                loadedAt = clock()
                failures = 0
                emit(result)
                delay(REFRESH_MS)
            } else {
                failures++
                if (loadedAt == null || clock() - loadedAt >= STALE_MS) emit(result)
                delay((RETRY_MS shl (failures - 1).coerceAtMost(5)).coerceAtMost(REFRESH_MS))
            }
        }
    }

    companion object {
        const val REFRESH_MS = 30 * 60_000L
        const val RETRY_MS = 60_000L
        const val STALE_MS = 3 * 60 * 60_000L

        fun address(region: Region): HttpUrl = "https://api.open-meteo.com/v1/forecast".toHttpUrl().newBuilder()
            .addQueryParameter("latitude", String.format(Locale.ROOT, "%.3f", region.latitude))
            .addQueryParameter("longitude", String.format(Locale.ROOT, "%.3f", region.longitude))
            .addQueryParameter("current", "temperature_2m,weather_code,is_day")
            .addQueryParameter("hourly", "temperature_2m,weather_code,is_day")
            .addQueryParameter("daily", "temperature_2m_max,temperature_2m_min,precipitation_probability_max")
            .addQueryParameter("timezone", "Asia/Tokyo")
            .addQueryParameter("forecast_days", "2")
            .build()

        fun parse(body: String): Forecast {
            val root = JSONObject(body)
            val current = root.getJSONObject("current")
            val daily = root.getJSONObject("daily")
            val hourly = root.getJSONObject("hourly")
            val times = hourly.getJSONArray("time")
            val temperatures = hourly.getJSONArray("temperature_2m")
            val codes = hourly.getJSONArray("weather_code")
            val days = hourly.getJSONArray("is_day")
            val rain = daily.optJSONArray("precipitation_probability_max")
            return Forecast(
                sky = sky(current.getInt("weather_code"), current.optInt("is_day", 1) == 1),
                temperature = current.getDouble("temperature_2m").roundToInt(),
                high = daily.getJSONArray("temperature_2m_max").getDouble(0).roundToInt(),
                low = daily.getJSONArray("temperature_2m_min").getDouble(0).roundToInt(),
                rainChance = rain?.takeIf { !it.isNull(0) }?.getInt(0),
                // Models can leave gaps at the end of the range.
                hours = (0 until times.length()).filter { !temperatures.isNull(it) && !codes.isNull(it) }.map {
                    HourForecast(
                        LocalDateTime.parse(times.getString(it)),
                        sky(codes.getInt(it), days.optInt(it, 1) == 1),
                        temperatures.getDouble(it).roundToInt(),
                    )
                },
            )
        }

        /** Groups the WMO weather codes that Open-Meteo uses. */
        fun sky(code: Int, day: Boolean): Sky = when (code) {
            0, 1 -> if (day) Sky.CLEAR else Sky.CLEAR_NIGHT
            2 -> if (day) Sky.PARTLY else Sky.PARTLY_NIGHT
            45, 48 -> Sky.FOG
            in 51..67, in 80..82 -> Sky.RAIN
            in 71..77, 85, 86 -> Sky.SNOW
            in 95..99 -> Sky.THUNDER
            else -> Sky.CLOUDY
        }
    }
}
