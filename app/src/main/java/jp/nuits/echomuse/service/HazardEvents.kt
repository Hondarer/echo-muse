package jp.nuits.echomuse.service

import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/** The agency says that a very large earthquake is more likely than usual, or explains why it looks into it. */
data class GreatQuake(
    val sea: Sea,
    val stage: Stage,
    override val reported: Instant,
    val text: String,
    /** The region of the user is among those that are called on to prepare. */
    val near: Boolean,
    override val sample: Boolean = false,
) : DisasterEvent {
    /** [prefectures] are those whose people are called on to prepare, by the beginning of their codes. */
    enum class Sea(val title: String, val english: String, val prefectures: Set<String>) {
        /** From 茨城県 to 沖縄県 along the Pacific (南海トラフ地震防災対策推進地域). */
        NANKAI(
            "南海トラフ地震臨時情報", "Nankai Trough Earthquake Information",
            "08 12 13 14 19 20 21 22 23 24 25 26 27 28 29 30 33 34 35 36 37 38 39 40 43 44 45 46 47".split(' ').toSet(),
        ),
        /** 北海道, 青森県, 岩手県, 宮城県, 福島県, 茨城県 and 千葉県. */
        NORTH("北海道・三陸沖後発地震注意情報", "Hokkaido-Sanriku Quake Advisory", "01 02 03 04 07 08 12".split(' ').toSet()),
    }

    /** From the least to the most urgent. [lasts] is for how long the government calls on people to prepare. */
    enum class Stage(val japanese: String, val english: String, val lasts: Duration) {
        /** Only an explanation, which comes every month as well. */
        NOTE("解説", "Explanation", Duration.ofDays(35)),
        OVER("調査終了", "Investigation over", Duration.ofDays(1)),
        INVESTIGATING("調査中", "Investigating", Duration.ofDays(1)),
        CAUTION("巨大地震注意", "Megaquake advisory", Duration.ofDays(7)),
        /** One week as a warning, and another one as an advisory. */
        ALERT("巨大地震警戒", "Megaquake warning", Duration.ofDays(14)),
    }

    // An explanation must not take the place of an advisory that is in force.
    override val subject get() = if (stage == Stage.NOTE) "great_quake:${sea.name}:note" else "great_quake:${sea.name}"
    override val key get() = "$subject:${reported.toEpochMilli()}:${stage.name}:${text.hashCode()}"
    val until: Instant get() = reported.plus(stage.lasts)
    /** More than an explanation. */
    val urgent get() = stage >= Stage.INVESTIGATING

    /** The explanations of the Nankai Trough have a name of their own. */
    fun title(japanese: Boolean) = when {
        sea == Sea.NANKAI && stage == Stage.NOTE -> if (japanese) "南海トラフ地震関連解説情報" else "Nankai Trough Earthquake Comment"
        japanese -> sea.title
        else -> sea.english
    }

    fun name(japanese: Boolean) = when {
        sea == Sea.NORTH && stage == Stage.CAUTION -> if (japanese) "後発地震注意" else "Subsequent earthquake advisory"
        japanese -> stage.japanese
        else -> stage.english
    }

    override fun toJson(): JSONObject = JSONObject().put("sea", sea.name).put("stage", stage.name).put("reported", reported.toEpochMilli())
        .put("text", text).put("near", near).put("sample", sample)

    companion object {
        fun fromJson(json: JSONObject) = GreatQuake(
            Sea.valueOf(json.getString("sea")), Stage.valueOf(json.getString("stage")), json.time("reported"), json.getString("text"), json.getBoolean("near"), json.optBoolean("sample"),
        )
    }
}

/** How strongly an earthquake shook high buildings, from 1 to 4. It arrives some minutes after the [Quake]. */
data class LongShaking(
    /** The [Quake.id]. */
    val quake: String,
    override val reported: Instant,
    val strongest: Int,
    /** In the region of the user. Null when it was not felt there. */
    val home: Int?,
    override val sample: Boolean = false,
) : DisasterEvent {
    override val subject get() = subject(quake)
    override val key get() = "$subject:${reported.toEpochMilli()}:$strongest:$home"

    override fun toJson(): JSONObject =
        JSONObject().put("quake", quake).put("reported", reported.toEpochMilli()).put("strongest", strongest).put("home", home).put("sample", sample)

    companion object {
        fun subject(quake: String) = "long:$quake"

        fun fromJson(json: JSONObject) =
            LongShaking(json.getString("quake"), json.time("reported"), json.getInt("strongest"), json.intOrNull("home"), json.optBoolean("sample"))
    }
}

/** A typhoon, or a storm that is about to become one, with the forecast of its way. */
data class Typhoon(
    /** Stays the same from before it has a number. */
    val id: String,
    override val reported: Instant,
    /** Such as 18 for the eighteenth of the year. Null before it is a typhoon. */
    val number: Int?,
    val name: String,
    val kana: String,
    /** Where the center is now, in words. */
    val place: String,
    /** Where to and how fast it moves, in words. */
    val course: String,
    /** The first one is now. The others are the forecast. */
    val points: List<Point>,
    /** It is not a typhoon any more, or will not become one. */
    val over: Boolean = false,
    override val sample: Boolean = false,
) : DisasterEvent {
    /**
     * [circle] is the radius in km of the circle that the center will be in with a probability of 70 percent. [storm] is where
     * the wind has 25 m/s or more now, or can have it at that time, and [gale] the same for 15 m/s. [wind] and [gust] are in m/s.
     */
    data class Point(
        val at: Instant, val latitude: Double, val longitude: Double, val size: String = "", val strength: String = "",
        val pressure: Int? = null, val wind: Int? = null, val gust: Int? = null, val circle: Int? = null, val storm: Int? = null, val gale: Int? = null,
    )

    override val subject get() = "typhoon:$id"
    override val key get() = "$subject:${reported.toEpochMilli()}:${listOf(points, over, place, course).hashCode()}"
    val now get() = points.first()

    fun title(japanese: Boolean) = when {
        number == null -> if (japanese) "台風になる見込みの熱帯低気圧" else "Tropical depression"
        japanese -> "台風${number}号"
        else -> "Typhoon No. $number"
    }

    /** When and how near the center comes. The way between two points of the forecast is a guess. */
    fun nearest(latitude: Double, longitude: Double, from: Instant): Pair<Instant, Double> {
        val steps = points.zipWithNext().flatMap { (a, b) ->
            val hours = Duration.between(a.at, b.at).toHours().coerceAtLeast(1)
            (0..hours).map { hour ->
                val part = hour.toDouble() / hours
                Triple(a.at.plus(Duration.ofHours(hour)), a.latitude + (b.latitude - a.latitude) * part, a.longitude + (b.longitude - a.longitude) * part)
            }
        }.ifEmpty { listOf(Triple(now.at, now.latitude, now.longitude)) }
        return steps.filter { it.first >= from }.ifEmpty { steps.takeLast(1) }
            .map { (at, north, east) -> at to MapAreas.distanceKm(latitude, longitude, north, east) }.minBy { it.second }
    }

    override fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("reported", reported.toEpochMilli()).put("number", number).put("name", name).put("kana", kana)
        .put("place", place).put("course", course).put("over", over).put("sample", sample)
        .put("points", points.json {
            JSONObject().put("at", it.at.toEpochMilli()).put("latitude", it.latitude).put("longitude", it.longitude).put("size", it.size).put("strength", it.strength)
                .put("pressure", it.pressure).put("wind", it.wind).put("gust", it.gust).put("circle", it.circle).put("storm", it.storm).put("gale", it.gale)
        })

    companion object {
        /** A new report comes at least every 6 hours. */
        val LASTS: Duration = Duration.ofHours(24)

        fun fromJson(json: JSONObject) = Typhoon(
            json.getString("id"), json.time("reported"), json.intOrNull("number"), json.getString("name"), json.getString("kana"), json.getString("place"), json.getString("course"),
            json.getJSONArray("points").map {
                Point(
                    it.time("at"), it.getDouble("latitude"), it.getDouble("longitude"), it.getString("size"), it.getString("strength"),
                    it.intOrNull("pressure"), it.intOrNull("wind"), it.intOrNull("gust"), it.intOrNull("circle"), it.intOrNull("storm"), it.intOrNull("gale"),
                )
            },
            json.getBoolean("over"), json.optBoolean("sample"),
        )
    }
}

/** How probable it is that the region of the user gets into the wind of 25 m/s or more around a [Typhoon]. */
data class StormChance(
    /** The [Typhoon.id]. */
    val typhoon: String,
    override val reported: Instant,
    /** Until one day, two days and so on after [from], in percent. */
    val days: List<Int>,
    val from: Instant,
    /** When it is most probable, for 3 hours. Null if it is never. */
    val peak: Instant? = null,
    override val sample: Boolean = false,
) : DisasterEvent {
    override val subject get() = subject(typhoon)
    override val key get() = "$subject:${reported.toEpochMilli()}:${listOf(days, peak).hashCode()}"

    override fun toJson(): JSONObject = JSONObject().put("typhoon", typhoon).put("reported", reported.toEpochMilli()).put("days", JSONArray(days))
        .put("from", from.toEpochMilli()).put("peak", peak?.toEpochMilli()).put("sample", sample)

    companion object {
        fun subject(typhoon: String) = "storm:$typhoon"

        fun fromJson(json: JSONObject) = StormChance(
            json.getString("typhoon"), json.time("reported"), json.getJSONArray("days").let { days -> (0 until days.length()).map(days::getInt) },
            json.time("from"), if (json.has("peak")) json.time("peak") else null, json.optBoolean("sample"),
        )
    }
}

/** The forecast for one river in the prefecture of the user. */
data class RiverFlood(
    val id: String,
    /** The river, or a part of it. */
    val river: String,
    override val reported: Instant,
    /** As in [Warning]. 0 means that it was lifted. */
    val level: Int,
    /** In the words of the agency, such as レベル４氾濫危険警報. */
    val name: String,
    val text: String,
    /** The city of the user can be flooded. */
    val near: Boolean,
    /** The first ones are nearest to the user. */
    val stations: List<Station> = emptyList(),
    override val sample: Boolean = false,
) : DisasterEvent {
    /** Where the water is measured. The first of [waters] is now, and each one after it an hour later. */
    data class Station(val name: String, val place: String, val waters: List<Water>)

    /** [height] is in the unit of the report, m or m³/s. [level] is from 0 to 5. */
    data class Water(val at: Instant, val height: Double, val unit: String, val level: Int)

    override val subject get() = "river:$id"
    override val key get() = "$subject:${reported.toEpochMilli()}:${listOf(level, text, stations, near).hashCode()}"

    override fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("river", river).put("reported", reported.toEpochMilli()).put("level", level).put("name", name).put("text", text).put("near", near).put("sample", sample)
        .put("stations", stations.json { station ->
            JSONObject().put("name", station.name).put("place", station.place)
                .put("waters", station.waters.json { JSONObject().put("at", it.at.toEpochMilli()).put("height", it.height).put("unit", it.unit).put("level", it.level) })
        })

    companion object {
        /** The agency says when it is over. This is only for the case that the device missed it. */
        val LASTS: Duration = Duration.ofDays(3)

        fun fromJson(json: JSONObject) = RiverFlood(
            json.getString("id"), json.getString("river"), json.time("reported"), json.getInt("level"), json.getString("name"), json.getString("text"), json.getBoolean("near"),
            json.getJSONArray("stations").map { station ->
                Station(station.getString("name"), station.getString("place"), station.getJSONArray("waters").map {
                    Water(it.time("at"), it.getDouble("height"), it.getString("unit"), it.getInt("level"))
                })
            },
            json.optBoolean("sample"),
        )
    }
}

/** 熱中症警戒アラート for the prefecture of the user. */
data class HeatAlert(
    /** The day that it is for. */
    val date: LocalDate,
    override val reported: Instant,
    /** 熱中症特別警戒アラート, which is worse. */
    val special: Boolean,
    val text: String,
    /** The highest expected heat index (暑さ指数) in the prefecture. */
    val index: Int? = null,
    /** The agency took it back. */
    val withdrawn: Boolean = false,
    override val sample: Boolean = false,
) : DisasterEvent {
    override val subject get() = "heat:$date"
    override val key get() = "$subject:${reported.toEpochMilli()}:${listOf(special, text, index, withdrawn).hashCode()}"

    fun title(japanese: Boolean) = when {
        japanese -> if (special) "熱中症特別警戒アラート" else "熱中症警戒アラート"
        special -> "Special heat stroke alert"
        else -> "Heat stroke alert"
    }

    override fun toJson(): JSONObject = JSONObject().put("date", date.toString()).put("reported", reported.toEpochMilli())
        .put("special", special).put("text", text).put("index", index).put("withdrawn", withdrawn).put("sample", sample)

    companion object {
        fun fromJson(json: JSONObject) = HeatAlert(
            LocalDate.parse(json.getString("date")), json.time("reported"), json.getBoolean("special"), json.getString("text"),
            json.intOrNull("index"), json.getBoolean("withdrawn"), json.optBoolean("sample"),
        )
    }
}
