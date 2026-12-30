package jp.nuits.echomuse.service

import java.text.Normalizer
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime

/** The place of the user in the terms of the reports. */
internal class ReportPlace(
    /** The area on the map, which most reports use. */
    val area: String,
    val city: String,
    /** Where the temperatures of the next days are measured. */
    val station: String,
    /** The areas that the forecast for the week can use for this place, each with its station. */
    val weeks: List<Pair<String, String>>,
    /** The codes in the reports by city. More than [city] if the agency divides it and it is not known which part is meant. */
    val parts: Set<String> = setOf(city),
    /** The areas of the city between it and [area], which only the report on the storm of a typhoon uses. */
    val districts: Set<String> = emptySet(),
    /** How the reports on earthquakes can end the name of the ward. Empty outside of the large cities, which only those reports divide so. */
    private val ward: List<String> = emptyList(),
) {
    fun isCity(code: String) = code.take(5) == city.take(5)

    /** True for the city, or the ward of a large city, of a report on an earthquake. */
    fun isQuakeCity(code: String, name: String) = if (ward.isEmpty()) isCity(code) else code.take(2) == area.take(2) && ward.any(name::endsWith)

    companion object {
        private val WARD = Regex("^(.+?)市(.+区)$")
        const val FORECASTS = "disaster/forecast.tsv"

        /** [cities] are the lines of [JmaReports.CITIES], and [forecasts] those of [FORECASTS]. */
        fun of(region: Region, area: String, cities: Sequence<String>, forecasts: Sequence<String>): ReportPlace {
            val names = cities.filter { it.isNotBlank() }.map { it.split('\t') }.filter { it[0].take(2) == area.take(2) }.toList()
            // The postal service writes the county before a town. The agency divides some cities, such as 静岡市南部.
            val base = region.city.substringBefore('市') + "市"
            val whole = names.filter { region.city.endsWith(it[2]) || region.city.startsWith(it[2]) }.maxByOrNull { it[2].length }
            // Also some towns, such as 日高町日高.
            val town = region.shortName(japanese = true)
            val divided = names.filter { it[2].startsWith(base) || town.isNotEmpty() && it[2].startsWith(town) }.let { parts -> parts.filter { it[1] == area }.ifEmpty { parts } }
            val parts = listOfNotNull(whole).ifEmpty { divided }.ifEmpty { names.filter { it[1] == area }.take(1) }
            val forecast = forecasts.map { it.split('\t') }.firstOrNull { it[0] == area }
            return ReportPlace(
                area, parts.firstOrNull()?.get(0).orEmpty(), forecast?.get(1).orEmpty(),
                forecast?.get(2)?.split(' ')?.map { it.substringBefore(':') to it.substringAfter(':') }.orEmpty(), parts.map { it[0] }.toSet(), parts.map { it[3] }.toSet(),
                // 横浜市南区 is 横浜南区 there, and 堺市南区 is 大阪堺市南区. 横浜港南区 is another ward, so the ward alone is not enough.
                WARD.find(region.city)?.destructured?.let { (city, ward) -> listOf(city + ward, "${city}市$ward") }.orEmpty(),
            )
        }
    }
}

/** Reads the reports for the dashboard that are not about an acute danger. Each function gives null for other reports. */
internal object DashboardReports {
    /** One report adds only some parts to a [WeekForecast]. */
    class ForecastPart(
        val kind: String, val reported: Instant,
        val days: List<WeekForecast.Day> = emptyList(), val risks: List<WeekForecast.Risk> = emptyList(), val trend: WeekForecast.Trend? = null,
    )

    /** The state of one volcano. [towns] are the codes of the cities that have to be careful. */
    class VolcanoState(val code: String, val level: Int, val numbered: Boolean, val label: String, val towns: List<String>, val reported: Instant)

    class EruptionReport(val volcano: String, val name: String, val kind: String, val at: Instant, val plume: String, val towns: List<String>, val reported: Instant, val urgent: Boolean)

    const val DAYS = "府県天気予報"
    const val WEEK = "府県週間天気予報"
    const val RISKS = "早期注意情報（明後日まで）"
    const val LATER_RISKS = "警報級の可能性（明後日以降）"
    const val TREND = "地方季節予報（２週間気温予報）"
    private const val OUTLOOK = "気象警報・注意報時系列情報"
    private const val TORNADO = "竜巻注意情報"
    private const val BULLETIN = "府県気象防災速報"
    private const val VOLCANO = "噴火警報・予報"
    private val ERUPTIONS = listOf("噴火速報", "噴火に関する火山観測報")
    // The name changes in November 2026.
    private val ASH = listOf("降灰予報", "火山灰予報")
    private val ERUPTED = listOf("噴火", "爆発")

    /** Reports list every city or station of a large area. Only what this returns true for is needed. */
    fun wanted(code: String?, place: ReportPlace): (String, ReportNode) -> Boolean = { name, node ->
        name != "Item" || when (code) {
            "VPWP50" -> node.text("Area", "Code") in place.parts
            "VPTA50", "VPTA51", "VPTA52", "VPTA53", "VPTA54", "VPTA55" -> node.first("Area") == null || node.text("Area", "Code") in place.districts
            "VPCK70" -> node.text("Station", "Code") in place.weeks.map { it.second }
            else -> true
        }
    }

    private fun valid(report: ReportNode) = report.text("Control", "Status") == "通常"
    private fun issued(report: ReportNode) = valid(report) && report.text("Head", "InfoType") != "取消"
    private fun title(report: ReportNode) = report.text("Control", "Title")
    private fun reported(report: ReportNode) = time(report.text("Head", "ReportDateTime"))
    private fun time(text: String): Instant? = runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
    private fun words(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)

    private class Series(node: ReportNode) {
        /** The time by the number that the values refer to. */
        val starts = node.first("TimeDefines")?.all("TimeDefine").orEmpty()
            .mapNotNull { define -> time(define.text("DateTime"))?.let { define.text("timeId") to it } }.toMap()
        val lengths = node.first("TimeDefines")?.all("TimeDefine").orEmpty().associate { it.text("timeId") to it.text("Duration") }
        val items = node.all("Item")

        fun date(value: ReportNode): LocalDate? = starts[value.text("refID")]?.japaneseDate()
    }

    private fun series(report: ReportNode) = report.first("Body")?.all("MeteorologicalInfos").orEmpty().flatMap { it.all("TimeSeriesInfo") }.map(::Series)

    private fun properties(item: ReportNode) = item.all("Kind").flatMap { it.all("Property") }

    fun outlook(report: ReportNode, place: ReportPlace): Outlook? {
        if (!issued(report) || !title(report).startsWith(OUTLOOK)) return null
        val series = series(report)
        val steps = series.firstOrNull { all -> all.lengths.isNotEmpty() && all.lengths.values.all { it == "PT3H" } } ?: return null
        val times = steps.starts.values.sorted()
        val rows = series.flatMap { part ->
            part.items.filter { it.text("Area", "Code") in place.parts }.flatMap(::properties).filter { it.text("Type").endsWith(DANGER) }.map { property ->
                val levels = MutableList(times.size) { 0 }
                var numbered = false
                // Some cities have parts, such as the land and the sea. The worst one counts.
                for (value in property.within("Significancy")) {
                    val name = words(value.text("Name"))
                    if (LEVEL in name) numbered = true
                    val start = part.starts[value.text("refID")] ?: continue
                    val end = runCatching { start.plus(Duration.parse(part.lengths[value.text("refID")])) }.getOrNull() ?: continue
                    times.forEachIndexed { step, time -> if (time >= start && time < end) levels[step] = maxOf(levels[step], level(name)) }
                }
                Outlook.Row(property.text("Type").removeSuffix(DANGER).removeSuffix("浸水"), numbered, levels) to (part === steps)
            }
        }
        // Those for whole days matter only if there is something.
        val shown = rows.filter { (row, detailed) -> detailed || row.strongest > 0 }.map { it.first }
            // The worst part of a divided city counts.
            .groupBy { it.danger }.map { (danger, same) ->
                Outlook.Row(danger, same.any { it.numbered }, times.indices.map { step -> same.maxOf { it.levels[step] } })
            }
        return if (rows.isEmpty()) null else Outlook(place.city, reported(report) ?: return null, times, shown)
    }

    private fun level(name: String): Int {
        val below = name.endsWith("未満")
        val level = Regex("$LEVEL(\\d)").find(name)?.groupValues?.get(1)?.toInt()?.let { if (below) it - 1 else it }
            ?: if (below) 0 else when {
                "特別警報" in name -> 5
                "危険警報" in name -> 4
                "警報" in name -> 3
                "注意報" in name -> 2
                else -> 0
            }
        return if (level < 2) 0 else level
    }

    fun forecast(report: ReportNode, place: ReportPlace): ForecastPart? {
        if (!issued(report)) return null
        val title = title(report)
        val kind = listOf(DAYS, WEEK, RISKS, LATER_RISKS, TREND).firstOrNull(title::startsWith) ?: return null
        val reported = reported(report) ?: return null
        val series = series(report)
        return when (kind) {
            DAYS -> ForecastPart(kind, reported, days = days(series, place.area, place.station))
            WEEK -> {
                val areas = series.flatMap { it.items }.map { it.text("Area", "Code") }
                val (area, station) = place.weeks.firstOrNull { it.first in areas } ?: return null
                ForecastPart(kind, reported, days = days(series, area, station))
            }
            RISKS, LATER_RISKS -> {
                val wanted = if (kind == RISKS) listOf(place.area) else place.weeks.map { it.first }
                val risks = series.flatMap { part ->
                    part.items.filter { it.text("Area", "Code") in wanted }.flatMap(::properties).flatMap { property ->
                        property.first("PossibilityRankOfWarningPart")?.all("PossibilityRankOfWarning").orEmpty().mapNotNull { rank ->
                            if (rank.value !in listOf("高", "中")) return@mapNotNull null
                            WeekForecast.Risk(part.date(rank) ?: return@mapNotNull null, risk(property.text("Type")), rank.value == "高")
                        }
                    }
                }
                ForecastPart(kind, reported, risks = risks.groupBy { it.date to it.danger }.map { (_, same) -> same.firstOrNull { it.high } ?: same.first() })
            }
            else -> {
                val known = series.flatMap { it.items }.map { it.text("Station", "Code") }
                val station = place.weeks.firstOrNull { it.second in known }?.second ?: return null
                val steps = series.flatMap { part ->
                    part.items.filter { it.text("Station", "Code") == station }.flatMap(::properties)
                        .filter { it.text("Type") in listOf("最高気温階級", "最低気温階級") }
                        .flatMap { it.within("Comparison") }.mapNotNull { value ->
                            val middle = part.date(value) ?: return@mapNotNull null
                            WeekForecast.Trend(middle.minusDays(2), middle.plusDays(2), value.value.toIntOrNull() ?: return@mapNotNull null)
                        }
                }
                ForecastPart(kind, reported, trend = steps.maxWithOrNull(compareBy<WeekForecast.Trend> { kotlin.math.abs(it.step) }.thenByDescending { it.from }) ?: return null)
            }
        }
    }

    private fun risk(type: String): String = when (val danger = type.substringBefore("の警報級").substringBefore('（')) {
        "雨" -> "大雨"
        "雪" -> "大雪"
        "風" -> "暴風"
        "波" -> "高波"
        "潮位" -> "高潮"
        else -> danger
    }

    private fun days(series: List<Series>, area: String, station: String): List<WeekForecast.Day> {
        val weather = mutableMapOf<LocalDate, String>()
        val rain = mutableMapOf<LocalDate, Int>()
        val highs = mutableMapOf<LocalDate, Int>()
        val lows = mutableMapOf<LocalDate, Int>()
        for (part in series) for (item in part.items) for (property in properties(item)) {
            fun put(to: MutableMap<LocalDate, Int>, container: String, name: String) {
                for (value in property.first(container)?.all(name).orEmpty()) {
                    val date = part.date(value) ?: continue
                    val number = value.value.toIntOrNull() ?: continue
                    to[date] = maxOf(to[date] ?: number, number)
                }
            }
            val type = property.text("Type")
            if (item.text("Area", "Code") == area) when (type) {
                "天気" -> for (value in property.first("WeatherPart")?.all("Weather").orEmpty()) part.date(value)?.let { weather[it] = value.value }
                "降水確率" -> put(rain, "ProbabilityOfPrecipitationPart", "ProbabilityOfPrecipitation")
            } else if (item.text("Station", "Code") == station) when (type) {
                "最高気温", "日中の最高気温" -> put(highs, "TemperaturePart", "Temperature")
                "最低気温", "朝の最低気温" -> put(lows, "TemperaturePart", "Temperature")
            }
        }
        return weather.toSortedMap().map { (date, words) -> WeekForecast.Day(date, words, highs[date], lows[date], rain[date]) }
    }

    /** Puts the parts together. The forecast for the next days is newer than the one for the week. */
    fun join(area: String, parts: Collection<ForecastPart>, today: LocalDate): WeekForecast? {
        fun days(kind: String) = parts.firstOrNull { it.kind == kind }?.days.orEmpty().associateBy { it.date }
        val near = days(DAYS)
        val week = days(WEEK)
        val days = (near.keys + week.keys).sorted().map { date ->
            val first = near[date] ?: return@map week.getValue(date)
            val second = week[date]
            first.copy(high = first.high ?: second?.high, low = first.low ?: second?.low, rain = first.rain ?: second?.rain)
        }
        if (days.isEmpty()) return null
        val risks = parts.flatMap { it.risks }.groupBy { it.date to it.danger }.map { (_, same) -> same.firstOrNull { it.high } ?: same.first() }
        return WeekForecast(area, parts.maxOf { it.reported }, days, risks.sortedWith(compareBy({ it.date }, { !it.high })), parts.firstNotNullOfOrNull { it.trend })
            .from(today)
    }

    /** What a report in words says for the area of the user. A report that was taken back gives one that is over. */
    fun bulletin(report: ReportNode, place: ReportPlace): Bulletin? {
        if (!valid(report)) return null
        val tornado = title(report).startsWith(TORNADO)
        if (!tornado && !title(report).startsWith(BULLETIN)) return null
        val reported = reported(report) ?: return null
        val name = if (tornado) TORNADO else BRACKETS.find(report.text("Head", "Title"))?.groupValues?.get(1) ?: return null
        val text = words(report.text("Head", "Headline", "Text"))
        if (!issued(report)) return Bulletin(name, reported, text, reported)
        val here = if (tornado) report.first("Body")?.all("Warning").orEmpty().flatMap { it.all("Item") }
                .any { it.text("Area", "Code") == place.area && it.text("Kind", "Code") != "0" }
            else report.first("Head", "Headline")?.all("Information").orEmpty().flatMap { it.within("Area") }.any { it.text("Code") == place.area }
        if (!here) return null
        val until = time(report.text("Head", "ValidDateTime")) ?: reported.plus(if ("雪" in name) SNOW_LASTS else LASTS)
        return Bulletin(name, reported, text, until)
    }

    fun volcanoes(report: ReportNode): List<VolcanoState>? {
        if (!issued(report) || title(report) != VOLCANO) return null
        val parts = report.first("Body")?.all("VolcanoInfo").orEmpty()
        val towns = parts.filter { "市町村" in it.type }.flatMap { it.within("Area") }.map { it.text("Code") }.distinct()
        val reported = reported(report) ?: return null
        return parts.filter { "対象火山" in it.type }.flatMap { it.all("Item") }.flatMap { item ->
            item.first("Areas")?.all("Area").orEmpty().mapNotNull { area -> state(area.text("Code"), item.text("Kind", "Name"), item.text("Kind", "Code"), towns, reported) }
        }
    }

    /** The website of the agency has what is in force, also if it was reported years ago. */
    fun volcanoesInForce(json: String): List<VolcanoState> = ReportNode.ofJson("{\"all\": $json}").all("all").flatMap { report ->
        val parts = report.all("volcanoInfos")
        val towns = report.all("areas").map { it.value }
        val reported = time(report.text("reportDatetime")) ?: return@flatMap emptyList()
        parts.filter { "対象火山" in it.type }.flatMap { it.all("items") }.flatMap { item ->
            item.all("areas").mapNotNull { state(it.text("code"), item.text("name"), item.text("code"), towns, reported) }
        }
    }

    private fun state(volcano: String, name: String, code: String, towns: List<String>, reported: Instant): VolcanoState? {
        val words = words(name)
        val numbered = VOLCANO_LEVEL.find(words)
        if (numbered != null) return VolcanoState(volcano, numbered.groupValues[1].toInt(), true, numbered.groupValues[2], towns, reported)
        // The other volcanoes have words with the same meaning as the levels, and those under the sea have two.
        val level = when (code) {
            "21", "35" -> 1
            "22", "36" -> 2
            "23" -> 3
            "24" -> 4
            "25" -> 5
            else -> return null
        }
        return VolcanoState(volcano, level, false, words, towns, reported)
    }

    fun eruption(report: ReportNode): EruptionReport? {
        if (!issued(report) || title(report) !in ERUPTIONS) return null
        val parts = report.first("Body")?.all("VolcanoInfo").orEmpty()
        val item = parts.firstOrNull { "市町村" !in it.type }?.first("Item") ?: return null
        val kind = item.text("Kind", "Name")
        if (ERUPTED.none { it in kind }) return null
        val volcano = item.first("Areas", "Area") ?: return null
        val reported = reported(report) ?: return null
        val plume = report.first("Body", "VolcanoObservation", "ColorPlume", "PlumeHeightAboveCrater")
        return EruptionReport(
            volcano.text("Code"), volcano.text("Name"), kind, time(item.text("EventTime", "EventDateTime")) ?: reported,
            plume?.takeIf { it.value.toIntOrNull() != null }?.let { words(it.text("description")) }.orEmpty(),
            parts.filter { "市町村" in it.type }.flatMap { it.within("Area") }.map { it.text("Code") }, reported, urgent = title(report) == ERUPTIONS.first(),
        )
    }

    fun ash(report: ReportNode, place: ReportPlace): Volcanoes.Ash? {
        if (!issued(report) || ASH.none(title(report)::startsWith)) return null
        val parts = report.first("Body")?.all("VolcanoInfo").orEmpty()
        val volcano = parts.firstOrNull { "対象火山" in it.type }?.first("Item", "Areas", "Area") ?: return null
        val falls = parts.filter { "市町村" in it.type }.flatMap { it.all("Item") }
            .filter { item -> item.within("Area").any { place.isCity(it.text("Code")) } }.map { words(it.text("Kind", "Name")) }.distinct()
        val reported = reported(report) ?: return null
        return Volcanoes.Ash(volcano.text("Code"), volcano.text("Name"), falls.joinToString("、"), time(report.text("Head", "ValidDateTime")) ?: return null, reported)
    }

    private const val DANGER = "危険度"
    private const val LEVEL = "警戒レベル"
    private val BRACKETS = Regex("（(.+)）$")
    private val VOLCANO_LEVEL = Regex("""^レベル(\d)\((.+)\)$""")
    private val LASTS = Duration.ofHours(3)
    private val SNOW_LASTS = Duration.ofHours(6)
}
