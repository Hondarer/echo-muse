package jp.nuits.echomuse.service

import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

internal fun <T> JSONArray.map(read: (JSONObject) -> T): List<T> = (0 until length()).map { read(getJSONObject(it)) }

internal fun <T> List<T>.json(write: (T) -> JSONObject) = JSONArray(map(write))

internal fun JSONObject.intOrNull(name: String) = if (has(name)) getInt(name) else null

internal fun JSONObject.time(name: String): Instant = Instant.ofEpochMilli(getLong(name))

private val JAPAN = java.time.ZoneId.of("Asia/Tokyo")

/** How dangerous the coming hours are, in steps of 3 hours. */
data class Outlook(
    /** The code of the city. */
    val city: String,
    override val reported: Instant,
    /** When each step begins. */
    val times: List<Instant>,
    val rows: List<Row>,
    override val sample: Boolean = false,
) : DisasterEvent {
    /** [levels] are as in [Warning], and 0 is less than an advisory. If [numbered] is false, the danger has no official levels. */
    data class Row(val danger: String, val numbered: Boolean, val levels: List<Int>) {
        val strongest get() = levels.maxOrNull() ?: 0
    }

    override val subject get() = "outlook:$city"
    override val key get() = "$subject:${reported.toEpochMilli()}:${rows.hashCode()}"

    /** The same without the steps that are over. */
    fun from(now: Instant): Outlook {
        val over = times.count { it.plus(STEP) <= now }
        return copy(times = times.drop(over), rows = rows.map { it.copy(levels = it.levels.drop(over)) })
    }

    /** From when until when there is at least this [level]. Null if it does not come. */
    fun span(level: Int): Pair<Instant, Instant>? {
        val steps = times.indices.filter { step -> rows.any { it.levels[step] >= level } }
        return if (steps.isEmpty()) null else times[steps.first()] to times[steps.last()].plus(STEP)
    }

    override fun toJson(): JSONObject = JSONObject()
        .put("city", city).put("reported", reported.toEpochMilli()).put("sample", sample)
        .put("times", JSONArray(times.map { it.toEpochMilli() }))
        .put("rows", rows.json { JSONObject().put("danger", it.danger).put("numbered", it.numbered).put("levels", JSONArray(it.levels)) })

    companion object {
        val STEP: Duration = Duration.ofHours(3)

        fun fromJson(json: JSONObject) = Outlook(
            json.getString("city"), json.time("reported"),
            json.getJSONArray("times").let { times -> (0 until times.length()).map { Instant.ofEpochMilli(times.getLong(it)) } },
            json.getJSONArray("rows").map { row ->
                Row(row.getString("danger"), row.getBoolean("numbered"), row.getJSONArray("levels").let { levels -> (0 until levels.length()).map(levels::getInt) })
            },
            json.optBoolean("sample"),
        )
    }
}

/** The official forecast for the coming week, put together from several reports. */
data class WeekForecast(
    /** The code of the area on the map. */
    val area: String,
    override val reported: Instant,
    val days: List<Day>,
    val risks: List<Risk> = emptyList(),
    val trend: Trend? = null,
    override val sample: Boolean = false,
) : DisasterEvent {
    /** [weather] is in the words of the agency, such as "晴れ時々くもり". The agency leaves out temperatures that are over. */
    data class Day(val date: LocalDate, val weather: String, val high: Int? = null, val low: Int? = null, val rain: Int? = null) {
        val sky: Sky get() = when {
            "雷" in weather -> Sky.THUNDER
            "雪" in weather && !weather.startsWith("雨") -> Sky.SNOW
            "雨" in weather -> Sky.RAIN
            "霧" in weather -> Sky.FOG
            weather.startsWith("くもり") && "晴" !in weather -> Sky.CLOUDY
            "晴" in weather && "くもり" in weather -> Sky.PARTLY
            "晴" in weather -> Sky.CLEAR
            else -> Sky.CLOUDY
        }
    }

    /** A warning may be needed on that day (早期注意情報). [high] is 高, otherwise 中. */
    data class Risk(val date: LocalDate, val danger: String, val high: Boolean)

    /** The temperature of 5 days within the next two weeks, compared with other years. [step] is from -3 to 3, and 0 is about the same. */
    data class Trend(val from: LocalDate, val to: LocalDate, val step: Int)

    override val subject get() = "forecast:$area"
    override val key get() = "$subject:${reported.toEpochMilli()}:${listOf(days, risks, trend).hashCode()}"

    fun from(today: LocalDate) = copy(days = days.filter { it.date >= today }, risks = risks.filter { it.date >= today })

    override fun toJson(): JSONObject = JSONObject()
        .put("area", area).put("reported", reported.toEpochMilli()).put("sample", sample)
        .put("days", days.json {
            JSONObject().put("date", it.date.toString()).put("weather", it.weather).put("high", it.high).put("low", it.low).put("rain", it.rain)
        })
        .put("risks", risks.json { JSONObject().put("date", it.date.toString()).put("danger", it.danger).put("high", it.high) })
        .put("trend", trend?.let { JSONObject().put("from", it.from.toString()).put("to", it.to.toString()).put("step", it.step) })

    companion object {
        fun fromJson(json: JSONObject) = WeekForecast(
            json.getString("area"), json.time("reported"),
            json.getJSONArray("days").map {
                Day(LocalDate.parse(it.getString("date")), it.getString("weather"), it.intOrNull("high"), it.intOrNull("low"), it.intOrNull("rain"))
            },
            json.getJSONArray("risks").map { Risk(LocalDate.parse(it.getString("date")), it.getString("danger"), it.getBoolean("high")) },
            json.optJSONObject("trend")?.let { Trend(LocalDate.parse(it.getString("from")), LocalDate.parse(it.getString("to")), it.getInt("step")) },
            json.optBoolean("sample"),
        )
    }
}

/** What is known about the volcanoes of the country. */
data class Volcanoes(
    override val reported: Instant,
    val all: List<Volcano>,
    /** The last one of each volcano. */
    val eruptions: List<Eruption> = emptyList(),
    /** For the volcanoes from which ash can reach the region of the user. */
    val ash: List<Ash> = emptyList(),
    override val sample: Boolean = false,
) : DisasterEvent {
    /**
     * [level] is from 1 to 5. Volcanoes without official levels have the one with the same meaning, and [numbered] is false.
     * [label] is what the agency asks for. [near] means that the region of the user can be affected.
     */
    data class Volcano(
        val code: String, val name: String, val english: String, val latitude: Double, val longitude: Double,
        val level: Int, val numbered: Boolean, val label: String = "", val near: Boolean = false, val reported: Instant? = null,
    )

    /** [plume] is how high the smoke went, in words. */
    data class Eruption(val volcano: String, val name: String, val kind: String, val at: Instant, val plume: String, val near: Boolean, val reported: Instant,
        /** The agency called on people to protect themselves at once (噴火速報). */
        val urgent: Boolean = false,
    )

    /** What may fall in the city of the user until then, in words. Empty for nothing. */
    data class Ash(val volcano: String, val name: String, val falls: String, val until: Instant, val reported: Instant)

    override val subject get() = SUBJECT
    override val key get() = "$subject:${reported.toEpochMilli()}:${listOf(all, eruptions, ash).hashCode()}"

    /** The one that matters most to the user. Null if all are quiet. */
    val main: Volcano? get() {
        val erupted = eruptions.filter { it.near }.map { it.volcano }
        return all.filter { it.level >= 2 || it.code in erupted }.maxWithOrNull(compareBy({ it.near }, { it.level }, { it.reported ?: Instant.EPOCH }))
    }

    override fun toJson(): JSONObject = JSONObject().put("reported", reported.toEpochMilli()).put("sample", sample)
        .put("all", all.json {
            JSONObject().put("code", it.code).put("name", it.name).put("english", it.english).put("latitude", it.latitude).put("longitude", it.longitude)
                .put("level", it.level).put("numbered", it.numbered).put("label", it.label).put("near", it.near).put("reported", it.reported?.toEpochMilli())
        })
        .put("eruptions", eruptions.json {
            JSONObject().put("volcano", it.volcano).put("name", it.name).put("kind", it.kind).put("at", it.at.toEpochMilli())
                .put("plume", it.plume).put("near", it.near).put("reported", it.reported.toEpochMilli()).put("urgent", it.urgent)
        })
        .put("ash", ash.json {
            JSONObject().put("volcano", it.volcano).put("name", it.name).put("falls", it.falls)
                .put("until", it.until.toEpochMilli()).put("reported", it.reported.toEpochMilli())
        })

    companion object {
        const val SUBJECT = "volcanoes"

        fun fromJson(json: JSONObject) = Volcanoes(
            json.time("reported"),
            json.getJSONArray("all").map {
                Volcano(
                    it.getString("code"), it.getString("name"), it.getString("english"), it.getDouble("latitude"), it.getDouble("longitude"),
                    it.getInt("level"), it.getBoolean("numbered"), it.getString("label"), it.getBoolean("near"), if (it.has("reported")) it.time("reported") else null,
                )
            },
            json.getJSONArray("eruptions").map {
                Eruption(it.getString("volcano"), it.getString("name"), it.getString("kind"), it.time("at"), it.getString("plume"), it.getBoolean("near"), it.time("reported"), it.getBoolean("urgent"))
            },
            json.getJSONArray("ash").map { Ash(it.getString("volcano"), it.getString("name"), it.getString("falls"), it.time("until"), it.time("reported")) },
            json.optBoolean("sample"),
        )
    }
}

/** A report in words on something that begins at once, such as 竜巻注意情報 or 線状降水帯発生. Only for the region of the user. */
data class Bulletin(
    /** What it is about, in the words of the agency. */
    val name: String,
    override val reported: Instant,
    val text: String,
    /** The reports do not always say until when they count. Then this is a guess. */
    val until: Instant,
    override val sample: Boolean = false,
) : DisasterEvent {
    override val subject get() = "$SUBJECT:$name"
    override val key get() = "$subject:${reported.toEpochMilli()}:${text.hashCode()}:${until.toEpochMilli()}"

    /** It is dangerous right now. */
    val severe get() = "線状降水帯" in name || "記録的短時間大雨" in name

    override fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("reported", reported.toEpochMilli()).put("text", text).put("until", until.toEpochMilli()).put("sample", sample)

    companion object {
        const val SUBJECT = "bulletin"

        fun fromJson(json: JSONObject) =
            Bulletin(json.getString("name"), json.time("reported"), json.getString("text"), json.time("until"), json.optBoolean("sample"))
    }
}

/** News of a broadcaster or an agency. */
data class NewsFlash(
    /** Who sent it. */
    val source: String,
    override val reported: Instant,
    /** One text, broken where the sender did. The first line need not be a headline. */
    val lines: List<String>,
    override val sample: Boolean = false,
) : DisasterEvent {
    /** The source gives none. */
    val id get() = "${reported.toEpochMilli()}:${lines.hashCode()}"
    override val subject get() = "news:$id"
    override val key get() = subject

    override fun toJson(): JSONObject =
        JSONObject().put("source", source).put("reported", reported.toEpochMilli()).put("lines", JSONArray(lines)).put("sample", sample)

    companion object {
        val KEPT: Duration = Duration.ofDays(1)

        fun fromJson(json: JSONObject) = NewsFlash(json.getString("source"), json.time("reported"), json.getJSONArray("lines").strings(), json.optBoolean("sample"))

        /** Null if the message has another form, which can change because the channel is experimental. */
        fun of(message: JSONObject): NewsFlash? {
            val lines = message.optJSONArray("Text")?.strings()?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()
            val reported = runCatching { java.time.OffsetDateTime.parse(message.optString("ReportDateTime")).toInstant() }.getOrNull()
            return if (lines.isEmpty() || reported == null) null else NewsFlash(message.optString("Title").trim(), reported, lines)
        }

        /** For Muse. As JSON, the text of the sender cannot pass for a part of the message around it. */
        fun toRead(news: List<NewsFlash>) = JSONArray(news.map { JSONObject().put("title", it.source.take(100)).put("text", it.lines.joinToString("\n").take(1_000)) }).toString()

        private fun JSONArray.strings() = (0 until length()).map(::getString)
    }
}

internal fun Instant.japaneseDate(): LocalDate = atZone(JAPAN).toLocalDate()
