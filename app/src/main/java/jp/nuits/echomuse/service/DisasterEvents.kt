package jp.nuits.echomuse.service

import jp.nuits.echomuse.audio.DisasterSound
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The Japanese seismic intensity scale. [code] sorts by strength and is what the store keeps. */
enum class Shaking(val code: Int, val japanese: String, val english: String) {
    ONE(10, "1", "1"),
    TWO(20, "2", "2"),
    THREE(30, "3", "3"),
    FOUR(40, "4", "4"),
    FIVE_LOW(45, "5弱", "5-"),
    FIVE_HIGH(50, "5強", "5+"),
    SIX_LOW(55, "6弱", "6-"),
    SIX_HIGH(60, "6強", "6+"),
    SEVEN(70, "7", "7");

    fun label(inJapanese: Boolean) = if (inJapanese) japanese else english

    companion object {
        fun of(code: Int): Shaking? = entries.firstOrNull { it.code == code }
    }
}

/** News about a disaster. An event is one report. A later report on the same [subject] takes its place. */
sealed interface DisasterEvent {
    /** The same for the same report, whichever source and however often it arrives. */
    val key: String
    val subject: String
    val reported: Instant
    /** Made up for a test. It must never pass for a real disaster. */
    val sample: Boolean

    fun toJson(): JSONObject
}

/** One warning or advisory. [level] is 2 for an advisory, 3 warning, 4 danger warning and 5 emergency warning. */
data class Warning(val name: String, val level: Int) {
    /** What it warns of. The official name changes with the level, for example from レベル３高潮警報 to レベル４高潮危険警報. */
    val danger get() = name.replace(LEVELS, "")

    private companion object {
        val LEVELS = Regex("^レベル.|(特別警報|危険警報|警報|注意報)$")
    }
}

/** All that is in force in the region of the user. An empty list means that everything was lifted. */
data class RegionWarnings(
    /** The place these warnings are for, by the code of its area on the map. */
    val area: String,
    override val reported: Instant,
    val warnings: List<Warning>,
    /** When to be careful, in words. */
    val period: String = "",
    /** Highest level in each area around, by area code. */
    val around: Map<String, Int> = emptyMap(),
    override val sample: Boolean = false,
) : DisasterEvent {
    override val subject get() = "warnings:$area"
    override val key get() = "$subject:${reported.toEpochMilli()}:${warnings.sortedBy { it.name }.hashCode()}"
    val level get() = warnings.maxOfOrNull { it.level } ?: 0

    override fun toJson(): JSONObject = JSONObject()
        .put("area", area).put("reported", reported.toEpochMilli()).put("period", period).put("sample", sample)
        .put("warnings", JSONArray(warnings.map { JSONObject().put("name", it.name).put("level", it.level) }))
        .put("around", JSONObject(around))

    companion object {
        fun fromJson(json: JSONObject) = RegionWarnings(
            json.getString("area"), Instant.ofEpochMilli(json.getLong("reported")),
            json.getJSONArray("warnings").objects().map { Warning(it.getString("name"), it.getInt("level")) },
            json.optString("period"),
            json.getJSONObject("around").let { around -> around.keys().asSequence().associateWith(around::getInt) },
            json.optBoolean("sample"),
        )
    }
}

data class ShakenPlace(val name: String, val latitude: Double, val longitude: Double, val shaking: Shaking)

/** The first report on an earthquake has no epicenter, and gives intensities only from 3. */
data class Quake(
    val id: String,
    val occurred: Instant,
    override val reported: Instant,
    /** Empty while the epicenter is not known. */
    val place: String,
    val latitude: Double?,
    val longitude: Double?,
    /** Null when not known. */
    val magnitude: Double?,
    val depthKm: Int?,
    val strongest: Shaking,
    /** In the city of the user, but in the first report the strongest of the area around it. Null when it was not felt there. */
    val home: Shaking?,
    val places: List<ShakenPlace> = emptyList(),
    /** What the source says about a tsunami, in words. */
    val tsunami: String = "",
    override val sample: Boolean = false,
    /** The source took the report back. */
    val withdrawn: Boolean = false,
) : DisasterEvent {
    override val subject get() = "quake:$id"
    /** True for the first report. */
    val early get() = latitude == null || longitude == null
    // The first report and the full one can have the same minute.
    override val key get() = "$subject:${reported.toEpochMilli()}" + (if (early) ":early" else "") + if (withdrawn) ":withdrawn" else ""

    override fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("occurred", occurred.toEpochMilli()).put("reported", reported.toEpochMilli())
        .put("place", place).put("latitude", latitude).put("longitude", longitude)
        .put("magnitude", magnitude).put("depth", depthKm)
        .put("strongest", strongest.code).put("home", home?.code).put("tsunami", tsunami).put("sample", sample).put("withdrawn", withdrawn)
        .put("places", JSONArray(places.map {
            JSONObject().put("name", it.name).put("latitude", it.latitude).put("longitude", it.longitude).put("shaking", it.shaking.code)
        }))

    companion object {
        fun fromJson(json: JSONObject) = Quake(
            json.getString("id"), Instant.ofEpochMilli(json.getLong("occurred")), Instant.ofEpochMilli(json.getLong("reported")),
            json.getString("place"),
            if (json.has("latitude")) json.getDouble("latitude") else null, if (json.has("longitude")) json.getDouble("longitude") else null,
            if (json.has("magnitude")) json.getDouble("magnitude") else null,
            if (json.has("depth")) json.getInt("depth") else null,
            requireNotNull(Shaking.of(json.getInt("strongest"))), Shaking.of(json.optInt("home")),
            json.getJSONArray("places").objects().mapNotNull { place ->
                Shaking.of(place.getInt("shaking"))?.let {
                    ShakenPlace(place.getString("name"), place.getDouble("latitude"), place.getDouble("longitude"), it)
                }
            },
            json.optString("tsunami"), json.optBoolean("sample"), json.optBoolean("withdrawn"),
        )
    }
}

/** [code] sorts by danger and is what the store keeps. */
enum class TsunamiLevel(val code: Int, val japanese: String, val english: String) {
    /** Small changes of the sea level without danger. */
    FORECAST(1, "津波予報", "Tsunami forecast"),
    ADVISORY(2, "津波注意報", "Tsunami advisory"),
    WARNING(3, "津波警報", "Tsunami warning"),
    MAJOR(4, "大津波警報", "Major tsunami warning");

    fun label(inJapanese: Boolean) = if (inJapanese) japanese else english
}

/** What is in force on one coast. */
data class CoastTsunami(
    val code: String,
    val name: String,
    val level: TsunamiLevel,
    /** When the first wave is expected. Null if it is not known, or has come. Then [state] can say more. */
    val arrival: Instant? = null,
    val state: String = "",
    /** The expected height in words, such as "3m" or "巨大". */
    val height: String = "",
    /** The highest wave measured so far, with the place, such as "大洗 4.0m". */
    val measured: String = "",
)

/** All tsunami warnings of the country. Each report replaces the last one, and an empty list means that nothing is in force. */
data class Tsunami(
    override val reported: Instant,
    val coasts: List<CoastTsunami>,
    /** The codes of the coasts near the user, nearest first. */
    val near: List<String>,
    override val sample: Boolean = false,
    /** The source took the warnings back as a mistake. */
    val withdrawn: Boolean = false,
) : DisasterEvent {
    override val subject get() = SUBJECT
    // Two formats of the same report can arrive, and they have the same content.
    override val key get() = "$subject:${reported.toEpochMilli()}:${listOf(coasts, near, withdrawn).hashCode()}"

    /** Near the user. Null if nothing is in force there. */
    val home: CoastTsunami? get() = near.mapNotNull { code -> coasts.firstOrNull { it.code == code } }.maxByOrNull { it.level }

    override fun toJson(): JSONObject = JSONObject()
        .put("reported", reported.toEpochMilli()).put("near", JSONArray(near)).put("sample", sample).put("withdrawn", withdrawn)
        .put("coasts", JSONArray(coasts.map {
            JSONObject().put("code", it.code).put("name", it.name).put("level", it.level.code).put("arrival", it.arrival?.toEpochMilli())
                .put("state", it.state).put("height", it.height).put("measured", it.measured)
        }))

    companion object {
        const val SUBJECT = "tsunami"

        fun fromJson(json: JSONObject) = Tsunami(
            Instant.ofEpochMilli(json.getLong("reported")),
            json.getJSONArray("coasts").objects().map { coast ->
                CoastTsunami(
                    coast.getString("code"), coast.getString("name"), TsunamiLevel.entries.first { it.code == coast.getInt("level") },
                    if (coast.has("arrival")) Instant.ofEpochMilli(coast.getLong("arrival")) else null,
                    coast.optString("state"), coast.optString("height"), coast.optString("measured"),
                )
            },
            json.getJSONArray("near").let { near -> (0 until near.length()).map(near::getString) },
            json.optBoolean("sample"), json.optBoolean("withdrawn"),
        )
    }
}

private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)

/** What the device does when a report arrives. */
internal enum class DisasterReaction { NONE, SCREEN, ANNOUNCE }

internal object DisasterRules {
    /** A report older than this comes from filling a gap, for example after a power cut. */
    const val FRESH_MS = 10 * 60_000L

    /** Important enough to disturb the user in night mode. */
    fun severe(event: DisasterEvent) = when (event) {
        is RegionWarnings -> event.level >= 4
        is Quake -> !event.withdrawn && (event.home?.code ?: 0) >= Shaking.FIVE_LOW.code
        is Tsunami -> (event.home?.level ?: TsunamiLevel.FORECAST) >= TsunamiLevel.WARNING
        is Volcanoes -> event.all.any { it.near && it.level >= 4 } || event.eruptions.any { urgent(it, event.reported) }
        is Bulletin -> event.severe
        is GreatQuake -> event.near && event.stage == GreatQuake.Stage.ALERT
        is RiverFlood -> event.near && event.level >= 4
        is Outlook, is WeekForecast, is NewsFlash, is LongShaking, is Typhoon, is StormChance, is HeatAlert -> false
    }

    private fun urgent(eruption: Volcanoes.Eruption, now: Instant) =
        eruption.near && eruption.urgent && now.toEpochMilli() - eruption.reported.toEpochMilli() < FRESH_MS

    /** The sound for the early warning is not used here, because it means that shaking is about to come. */
    fun sound(event: DisasterEvent) = when (event) {
        is RegionWarnings -> if (event.level >= 4) DisasterSound.DANGER else DisasterSound.WARNING
        is Quake -> if (severe(event)) DisasterSound.WARNING else DisasterSound.INFO
        is Tsunami -> when {
            severe(event) -> DisasterSound.TSUNAMI
            event.home?.level == TsunamiLevel.ADVISORY -> DisasterSound.WARNING
            else -> DisasterSound.INFO
        }
        is GreatQuake -> if (event.stage >= GreatQuake.Stage.CAUTION) DisasterSound.WARNING else DisasterSound.INFO
        is Volcanoes, is Bulletin, is RiverFlood -> if (severe(event)) DisasterSound.DANGER else DisasterSound.WARNING
        is Outlook, is WeekForecast, is NewsFlash, is LongShaking, is Typhoon, is StormChance, is HeatAlert -> DisasterSound.INFO
    }

    /** From this intensity on, the strongest of the area is reason enough. Weaker ones wait some minutes for that of the city. */
    private val AREA_FROM = Shaking.FIVE_LOW
    val QUAKE_CHOICES = Shaking.entries.filter { it <= Shaking.SIX_LOW }
    val QUAKE_DEFAULT = Shaking.THREE
    val QUAKE_NIGHT_DEFAULT = Shaking.FIVE_LOW

    /** What the user chose for the day and the night. The [night] must not be below the day, so the one that was not [changed] follows. */
    fun quakeFrom(day: Shaking, night: Shaking, changed: Shaking) = if (day <= night) day to night else changed to changed

    /** True if the shaking at the user's place is worth showing. [from] is what the user chose for this time of day. */
    private fun felt(quake: Quake, from: Shaking) = quake.home != null && quake.home >= (if (quake.early) maxOf(from, AREA_FROM) else from)

    /**
     * [previous] is the last report on the same subject. Something that was already announced opens the screen
     * again only when it has become worse. Old quakes stay silent, but warnings that are still in force do not.
     */
    fun react(event: DisasterEvent, previous: DisasterEvent?, now: Instant, night: Boolean, quakeFrom: Shaking = if (night) QUAKE_NIGHT_DEFAULT else QUAKE_DEFAULT): DisasterReaction {
        val fresh = now.toEpochMilli() - event.reported.toEpochMilli() < FRESH_MS
        val open = when (event) {
            is RegionWarnings -> {
                val before = (previous as? RegionWarnings)?.warnings.orEmpty().groupBy({ it.danger }, { it.level }).mapValues { it.value.max() }
                event.warnings.any { it.level >= 3 && it.level > (before[it.danger] ?: 0) }
            }
            is Quake -> {
                val last = previous as? Quake
                // Once for each earthquake, and again only if the agency takes it back.
                fresh && felt(event, quakeFrom) && (event.withdrawn || last == null || !felt(last, quakeFrom))
            }
            is Tsunami -> {
                val last = previous as? Tsunami
                val before = last?.home?.level ?: TsunamiLevel.FORECAST
                val home = event.home?.level ?: TsunamiLevel.FORECAST
                // Whoever fled needs to know that a warning was lifted, but not days later.
                home > before || home < before && fresh && last?.near == event.near
            }
            is Volcanoes -> {
                val last = previous as? Volcanoes
                val levels = last?.all.orEmpty().associate { it.code to it.level }
                val known = last?.eruptions.orEmpty().filter { it.urgent }.map { it.volcano to it.at }
                event.all.any { it.near && it.level > (levels[it.code] ?: 1) && now.toEpochMilli() - (it.reported?.toEpochMilli() ?: 0) < FRESH_MS } ||
                    event.eruptions.any { urgent(it, now) && it.volcano to it.at !in known }
            }
            // Later reports on the same thing, about once an hour, only change the text.
            is Bulletin -> event.until > now && ((previous as? Bulletin)?.until ?: Instant.MIN) < event.reported
            is GreatQuake -> {
                val before = (previous as? GreatQuake)?.takeIf { it.urgent && it.until > now }?.stage
                // Whoever got ready needs to know that it was a false alarm, but not days later.
                event.near && event.until > now && if (event.urgent) before == null || event.stage > before || event.stage != before && fresh else before != null && fresh
            }
            is RiverFlood -> event.near && event.level >= 3 && event.reported.plus(RiverFlood.LASTS) > now &&
                event.level > ((previous as? RiverFlood)?.takeIf { it.near && it.reported.plus(RiverFlood.LASTS) > now }?.level ?: 0)
            // The warnings of the region tell when it becomes dangerous there.
            is Typhoon, is StormChance, is HeatAlert, is LongShaking -> false
            is Outlook, is WeekForecast, is NewsFlash -> false
        }
        return when {
            !open -> DisasterReaction.NONE
            // For earthquakes the user has chosen an intensity for the night.
            night && event !is Quake && !severe(event) -> DisasterReaction.SCREEN
            else -> DisasterReaction.ANNOUNCE
        }
    }
}

/** The facts for Muse, which puts them into words. */
internal object DisasterFacts {
    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private val JAPAN = ZoneId.of("Asia/Tokyo")

    fun time(at: Instant): String = TIME.format(at.atZone(JAPAN))

    fun of(event: DisasterEvent, region: Region, japanese: Boolean): JSONObject = when (event) {
        is RegionWarnings -> JSONObject().put("type", "weather_warnings").put("region", region.fullName(japanese))
            .put("in_force", JSONArray(event.warnings.sortedByDescending { it.level }.map { it.name }))
            .put("careful_period", event.period.ifEmpty { null })
        is Quake -> JSONObject().put("type", "earthquake").put("occurred", time(event.occurred))
            .put("withdrawn", if (event.withdrawn) "The agency took this report back. Say so." else null)
            .put("epicenter", event.place.ifEmpty { "not known yet" }).put("magnitude", event.magnitude).put("depth_km", event.depthKm)
            .put("max_intensity", event.strongest.label(japanese))
            .put("region", region.fullName(japanese))
            .put("intensity_in_region", event.home?.label(japanese) ?: if (event.early) "below 3 or not known yet" else "not felt")
            .put(if (event.early) "note" else "tsunami", event.tsunami.ifEmpty { null })
        is Tsunami -> tsunami(event, region, japanese)
        is Outlook -> outlook(event)
        is WeekForecast -> JSONObject().put("type", "weather_forecast").put("source", "Japan Meteorological Agency")
            .put("days", JSONArray(event.days.map {
                JSONObject().put("date", it.date.toString()).put("weather", it.weather).put("high_c", it.high).put("low_c", it.low).put("rain_percent", it.rain)
            }))
            .put("warnings_possible", JSONArray(event.risks.map {
                JSONObject().put("date", it.date.toString()).put("of", it.danger).put("chance", if (it.high) "high" else "medium")
            }))
            .put("next_two_weeks", event.trend?.let {
                "Around ${it.from} to ${it.to} the temperature will probably be " + when (it.step) {
                    -3, -2 -> "much lower than usual"
                    -1 -> "lower than usual"
                    0 -> "about the same as usual"
                    1 -> "higher than usual"
                    else -> "much higher than usual"
                }
            })
        is Volcanoes -> volcanoes(event, japanese)
        is Bulletin -> JSONObject().put("type", "bulletin").put("about", event.name).put("text", event.text).put("counts_until", time(event.until))
        is GreatQuake -> JSONObject().put("type", "great_earthquake_information").put("name", event.title(japanese))
            .put("stage", event.name(japanese)).put("text", event.text).put("region_is_called_on_to_prepare", event.near)
            .put("meaning", when (event.stage) {
                GreatQuake.Stage.ALERT -> "A very large earthquake is much more likely than usual. For one week, those who could not flee from a tsunami in time leave beforehand, as their city asks."
                GreatQuake.Stage.CAUTION -> "A very large earthquake is somewhat more likely than usual, but far from certain. For about a week: check supplies and ways to flee, and be ready to flee at once."
                GreatQuake.Stage.INVESTIGATING -> "The agency has begun to examine whether an earthquake is connected with a very large one. The result follows, usually within hours."
                GreatQuake.Stage.OVER -> "The state of alert does not apply. An earthquake can still come at any time."
                GreatQuake.Stage.NOTE -> "An explanation only. No state of alert."
            })
            .put("until_about", if (event.urgent && event.stage != GreatQuake.Stage.INVESTIGATING) time(event.until) else null)
        is LongShaking -> JSONObject().put("type", "long_period_ground_motion").put("max_class", event.strongest).put("class_in_region", event.home ?: "none")
            .put("meaning", "How strongly high buildings swayed, from 1 to 4. From 3 it is hard to stand on high floors.")
        is Typhoon -> typhoon(event, region, japanese)
        is StormChance -> JSONObject().put("type", "storm_probability").put("region", region.fullName(japanese))
            .put("percent", JSONArray(event.days.mapIndexed { i, percent -> JSONObject().put("until", time(event.from.plus(java.time.Duration.ofDays(i + 1L)))).put("percent", percent) }))
            .put("most_likely_from", event.peak?.let(::time))
        is RiverFlood -> JSONObject().put("type", "river_flood_forecast").put("river", event.river).put("level", event.level).put("name", event.name)
            .put("text", event.text).put("city_of_the_user_can_be_flooded", event.near)
            .put("stations", JSONArray(event.stations.take(4).map { station ->
                val now = station.waters.first()
                val highest = station.waters.maxBy { it.height }
                JSONObject().put("name", station.name).put("place", station.place).put("water", "${now.height} ${now.unit}").put("water_level_class", now.level)
                    .put("measured", time(now.at)).put("highest_expected", "${highest.height} ${highest.unit}").put("highest_expected_class", highest.level).put("highest_expected_at", time(highest.at))
            }))
            .put("advice", when {
                !event.near || event.level < 3 -> null
                event.level == 3 -> "Old people and others who need time leave the area that can be flooded now. The others get ready."
                event.level == 4 -> "Everyone leaves the area that can be flooded now."
                else -> "It is probably flooding already. Everyone goes at once to the safest place that is still in reach, such as an upper floor."
            })
        is HeatAlert -> JSONObject().put("type", "heat_alert").put("name", event.title(japanese)).put("date", event.date.toString()).put("text", event.text)
            .put("highest_heat_index", event.index).put("advice", "Stay in cooled rooms, drink often, and do not exercise outside.")
        is NewsFlash -> JSONObject().put("type", "news").put("source", event.source).put("text", event.lines.joinToString("\n"))
    }.put("reported", time(event.reported)).apply { if (event.sample) put("sample", SAMPLE) }

    private fun typhoon(event: Typhoon, region: Region, japanese: Boolean): JSONObject {
        val (at, km) = event.nearest(region.latitude, region.longitude, event.now.at)
        fun JSONObject.strength(point: Typhoon.Point) = put("size", point.size.ifEmpty { null }).put("strength", point.strength.ifEmpty { null })
            .put("pressure_hpa", point.pressure).put("max_wind_ms", point.wind).put("max_gust_ms", point.gust)
        return JSONObject().put("type", "typhoon").put("name", event.title(japanese)).put("international_name", event.name.ifEmpty { null })
            .put("center", event.place).put("moves", event.course.ifEmpty { null }).strength(event.now).put("as_of", time(event.now.at))
            .put("distance_from_user_km", MapAreas.distanceKm(region.latitude, region.longitude, event.now.latitude, event.now.longitude).toInt())
            .put("nearest_to_user", JSONObject().put("at", time(at)).put("km", km.toInt()).put("note", "A guess from the middle of the forecast. The way can change."))
            .put("forecast", JSONArray(event.points.drop(1).filter { it.circle != null }.takeLast(5).map {
                JSONObject().put("at", time(it.at)).put("latitude", it.latitude).put("longitude", it.longitude).put("circle_radius_km", it.circle).strength(it)
            }))
    }

    /** From when until when each danger has which level. */
    private fun outlook(event: Outlook) = JSONObject().put("type", "outlook").put("dangers", JSONArray(event.rows.filter { it.strongest >= 2 }.map { row ->
        val runs = mutableListOf<Pair<IntRange, Int>>()
        row.levels.forEachIndexed { step, level ->
            val last = runs.lastOrNull()
            if (last?.second == level) runs[runs.lastIndex] = last.first.first..step to level else runs += step..step to level
        }
        JSONObject().put("danger", row.danger).put("expected", JSONArray(runs.filter { it.second >= 2 }.map { (steps, level) ->
            JSONObject().put("from", time(event.times[steps.first])).put("until", time(event.times[steps.last].plus(Outlook.STEP)))
                .put("as_strong_as", listOf("advisory", "warning", "danger warning", "emergency warning")[(level - 2).coerceAtMost(3)])
        }))
    })).put("covers_until", event.times.lastOrNull()?.let { time(it.plus(Outlook.STEP)) })

    private fun volcanoes(event: Volcanoes, japanese: Boolean): JSONObject {
        fun of(volcano: Volcanoes.Volcano) = JSONObject().put("name", if (japanese) volcano.name else volcano.english)
            .put("level", if (volcano.numbered) volcano.level else null).put("asked", volcano.label.ifEmpty { null })
            .put("since", volcano.reported?.let(::time))
        val (near, far) = event.all.filter { it.level >= 2 }.sortedByDescending { it.level }.partition { it.near }
        return JSONObject().put("type", "volcanoes").put("near_region", JSONArray(near.map(::of))).put("elsewhere", JSONArray(far.map(::of)))
            .put("eruptions", JSONArray(event.eruptions.sortedByDescending { it.at }.map {
                JSONObject().put("volcano", it.name).put("what", it.kind).put("at", time(it.at)).put("smoke", it.plume.ifEmpty { null }).put("near_region", it.near)
            }))
            .put("ash_in_region", JSONArray(event.ash.filter { it.falls.isNotEmpty() }.map {
                JSONObject().put("volcano", it.name).put("what", it.falls).put("until", time(it.until)).put("note", "Only if it erupts, unless there was an eruption.")
            }))
    }

    private fun tsunami(event: Tsunami, region: Region, japanese: Boolean): JSONObject {
        fun of(coast: CoastTsunami) = JSONObject().put("coast", coast.name).put("level", coast.level.label(japanese))
            .put("first_wave", coast.arrival?.let(::time)).put("state", coast.state.ifEmpty { null })
            .put("expected_height", coast.height.ifEmpty { null }).put("measured", coast.measured.ifEmpty { null })
        val (near, others) = event.coasts.sortedByDescending { it.level }.partition { it.code in event.near }
        return JSONObject().put("type", "tsunami").put("region", region.fullName(japanese))
            .put("withdrawn", if (event.withdrawn) "The agency took the warnings back as a mistake. Say so." else null)
            .put("near_region", JSONArray(near.map(::of)))
            .put("region_at_the_sea", event.near.isNotEmpty())
            .put("advice", when {
                near.isEmpty() || near.first().level == TsunamiLevel.FORECAST -> null
                near.first().level == TsunamiLevel.ADVISORY -> "Get out of the sea and leave the shore at once, until it is lifted."
                else -> "Leave the shore and rivers at once for high ground or an evacuation building, and stay there until it is lifted."
            })
            .put("elsewhere", JSONObject().apply {
                for ((level, coasts) in others.groupBy { it.level }) put(level.label(japanese), JSONArray(coasts.map { it.name }))
            })
    }

    const val SAMPLE = "Made-up data for a test. Say first that this is a sample and not a real disaster."
}
