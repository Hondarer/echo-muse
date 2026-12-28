package jp.nuits.echomuse.service

import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Made-up reports around the region of the user, to try the screens and the voice before real ones can be received. */
internal class DisasterSamples(private val region: Region, private val areas: MapAreas, private val coasts: MapAreas, private val text: (Text) -> String) {
    enum class Text { HEAVY_RAIN, HEAVY_RAIN_DANGER, THUNDER, STRONG_WIND, PERIOD, EPICENTER, NO_TSUNAMI, TORNADO, VOLCANO, VOLCANO_LABEL, NEWS_SOURCE, NEWS_HEADLINE, NEWS_TEXT, GREAT_QUAKE, RIVER, RIVER_NAME, RIVER_TEXT, STATION, SEA, COURSE, HEAT }

    private val home = areas.at(region.latitude, region.longitude)

    fun warnings(now: Instant, danger: Boolean): RegionWarnings {
        val near = areas.all.filter { it !== home }.sortedBy { distance(it, region.latitude, region.longitude) }.take(3)
        return RegionWarnings(
            home.code, now,
            listOf(
                Warning(text(if (danger) Text.HEAVY_RAIN_DANGER else Text.HEAVY_RAIN), if (danger) 4 else 3),
                Warning(text(Text.THUNDER), 2), Warning(text(Text.STRONG_WIND), 2),
            ),
            text(Text.PERIOD), near.associate { it.code to if (danger) 3 else 2 } + (home.code to if (danger) 4 else 3), sample = true,
        )
    }

    /** [strong] shakes the region of the user with 5弱, otherwise with 3. */
    fun quake(now: Instant, strong: Boolean, id: String = UUID.randomUUID().toString()): Quake {
        val latitude = region.latitude - 0.2
        val longitude = region.longitude + 1.3
        val epicenterKm = MapAreas.distanceKm(region.latitude, region.longitude, latitude, longitude)
        val levels = Shaking.entries
        val home = if (strong) Shaking.FIVE_LOW else Shaking.THREE
        val places = areas.all.mapNotNull { area ->
            val (middleLatitude, middleLongitude) = area.middle
            // One step weaker or stronger for each 60 km that the place is farther or nearer than the user.
            val steps = (distance(area, latitude, longitude) - epicenterKm) / 60
            levels.getOrNull((home.ordinal - Math.round(steps).toInt()).coerceAtMost(home.ordinal + 1))
                ?.let { ShakenPlace(area.name, middleLatitude, middleLongitude, it) }
        }.filter { it.name != this.home.name } + ShakenPlace(this.home.name, region.latitude, region.longitude, home)
        return Quake(
            id, now.minus(Duration.ofMinutes(4)), now, text(Text.EPICENTER), latitude, longitude,
            if (strong) 6.4 else 5.2, 40, places.maxOf { it.shaking }, home, places, text(Text.NO_TSUNAMI), sample = true,
        )
    }

    /** The first report: no epicenter, and only what shook with 3 or more. */
    fun early(now: Instant): Quake = quake(now, strong = false).let { quake ->
        quake.copy(place = "", latitude = null, longitude = null, magnitude = null, depthKm = null, tsunami = "", places = quake.places.filter { it.shaking >= Shaking.THREE })
    }

    /** The coast of the user has the warning, or the nearest one if the user lives inland, and those around an advisory. */
    fun tsunami(now: Instant, warning: Boolean): Tsunami {
        val byDistance = coasts.all.sortedBy { it.distanceKm(region.latitude, region.longitude) }
        val near = coasts.coastsOf(region.latitude, region.longitude).ifEmpty { byDistance.take(1) }.map { it.code }
        return Tsunami(now, byDistance.take(7).mapIndexed { i, coast ->
            val strong = warning && (coast.code in near || i < 3)
            CoastTsunami(
                coast.code, coast.name, if (strong) TsunamiLevel.WARNING else TsunamiLevel.ADVISORY,
                now.plus(Duration.ofMinutes(20L + 10 * i)).truncatedTo(ChronoUnit.MINUTES), height = if (strong) "3m" else "1m",
            )
        }, near, sample = true)
    }

    fun tornado(now: Instant) = Bulletin("竜巻注意情報", now, text(Text.TORNADO), now.plus(Duration.ofMinutes(70)), sample = true)

    fun outlook(now: Instant, city: String): Outlook {
        val hour = now.truncatedTo(ChronoUnit.HOURS)
        val times = List(10) { hour.plus(Outlook.STEP.multipliedBy(it.toLong())) }
        fun row(danger: String, numbered: Boolean, vararg levels: Int) = Outlook.Row(danger, numbered, List(times.size) { levels.getOrElse(it) { 0 } })
        return Outlook(
            city, now, times,
            listOf(row("大雨", true, 2, 3, 3, 2), row("土砂災害", true, 0, 2, 2, 2, 2), row("雷", false, 2, 2, 2), row("風", false, 0, 0, 2, 2, 2, 2), row("波", false)),
            sample = true,
        )
    }

    fun forecast(now: Instant): WeekForecast {
        val today = now.japaneseDate()
        val days = listOf(
            Triple("雨のちくもり", 19 to 14, 80), Triple("晴れ", 21 to 12, 10), Triple("晴れ時々くもり", 20 to 11, 10), Triple("くもり", 18 to 12, 40),
            Triple("雨", 15 to 11, 70), Triple("くもり一時雨", 16 to 10, 50), Triple("晴れ", 18 to 9, 20),
        )
        return WeekForecast(
            home.code, now,
            days.mapIndexed { i, (weather, range, rain) -> WeekForecast.Day(today.plusDays(i.toLong()), weather, range.first, range.second, rain) },
            listOf(WeekForecast.Risk(today.plusDays(4), "大雨", true), WeekForecast.Risk(today.plusDays(5), "大雨", false)),
            WeekForecast.Trend(today.plusDays(9), today.plusDays(13), 2), sample = true,
        )
    }

    fun volcanoes(now: Instant): Volcanoes {
        val name = text(Text.VOLCANO)
        fun volcano(code: String, name: String, north: Double, east: Double, level: Int) = Volcanoes.Volcano(
            code, name, name, region.latitude + north, region.longitude + east, level, true, if (level > 1) text(Text.VOLCANO_LABEL) else "", near = level > 1, reported = now,
        )
        return Volcanoes(
            now, listOf(volcano("s1", name, 0.5, -0.9, 2), volcano("s2", "$name 2", -0.5, -0.8, 1), volcano("s3", "$name 3", -0.9, 0.2, 1)),
            listOf(Volcanoes.Eruption("s1", name, "噴火", now.minus(Duration.ofMinutes(12)), "火口上1200m", near = true, reported = now)),
            listOf(Volcanoes.Ash("s1", name, "", now.plus(Duration.ofHours(18)), now)), sample = true,
        )
    }

    fun news(now: Instant): List<NewsFlash> = listOf(27L, 172, 377).mapIndexed { i, minutes ->
        NewsFlash(text(Text.NEWS_SOURCE), now.minus(Duration.ofMinutes(minutes)), listOf("${text(Text.NEWS_HEADLINE)} ${i + 1}", text(Text.NEWS_TEXT)), sample = true)
    }

    fun greatQuake(now: Instant) = GreatQuake(GreatQuake.Sea.NANKAI, GreatQuake.Stage.CAUTION, now, text(Text.GREAT_QUAKE), near = true, sample = true)

    /** Comes from the southwest and passes near the user after two days. */
    fun typhoon(now: Instant): Typhoon {
        val hour = now.truncatedTo(ChronoUnit.HOURS)
        fun point(hours: Long, north: Double, east: Double, strength: String, pressure: Int, wind: Int, circle: Int?, storm: Int?, gale: Int? = null) = Typhoon.Point(
            hour.plus(Duration.ofHours(hours)), region.latitude + north, region.longitude + east, if (gale == null) "" else "大型", strength, pressure, wind, wind * 7 / 5, circle, storm, gale,
        )
        return Typhoon(
            "sample", now, 18, "SAMPLE", "サンプル", text(Text.SEA), text(Text.COURSE),
            listOf(
                point(0, -9.0, -6.0, "非常に強い", 940, 45, null, 150, 440), point(24, -5.0, -3.6, "強い", 955, 40, 80, 280), point(48, -0.6, -0.5, "強い", 970, 35, 150, 330),
                point(72, 4.2, 4.0, "", 985, 25, 260, null), point(96, 7.5, 9.5, "", 996, 20, 390, null),
            ),
            sample = true,
        )
    }

    fun stormChance(now: Instant) = now.truncatedTo(ChronoUnit.HOURS).let { StormChance("sample", now, listOf(3, 58, 67, 67, 67), it, it.plus(Duration.ofHours(45)), sample = true) }

    fun river(now: Instant): RiverFlood {
        val hour = now.truncatedTo(ChronoUnit.HOURS)
        fun station(name: String, vararg waters: Pair<Double, Int>) =
            RiverFlood.Station(name, region.city, waters.mapIndexed { i, (height, level) -> RiverFlood.Water(hour.plus(Duration.ofHours(i.toLong())), height, "m", level) })
        return RiverFlood(
            "sample", text(Text.RIVER), now, 4, text(Text.RIVER_NAME), text(Text.RIVER_TEXT), near = true,
            listOf(
                station(text(Text.STATION) + " 1", 4.6 to 3, 5.2 to 4, 5.4 to 4, 5.1 to 4, 4.5 to 3, 4.1 to 3, 3.6 to 2),
                station(text(Text.STATION) + " 2", 3.1 to 2, 3.9 to 3, 4.4 to 3, 4.2 to 3, 3.8 to 3, 3.2 to 2, 2.7 to 1),
            ),
            sample = true,
        )
    }

    fun heat(now: Instant) = HeatAlert(now.japaneseDate(), now, special = false, text(Text.HEAT), 34, sample = true)

    fun longShaking(quake: Quake) = LongShaking(quake.id, quake.reported, 3, 2, sample = true)

    private fun distance(area: MapArea, latitude: Double, longitude: Double) =
        area.middle.let { (middleLatitude, middleLongitude) -> MapAreas.distanceKm(latitude, longitude, middleLatitude, middleLongitude) }
}
