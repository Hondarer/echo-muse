package jp.nuits.echomuse.service

import java.text.Normalizer
import java.time.Instant
import java.time.OffsetDateTime

/** Reads the reports on great earthquakes, typhoons, rivers and heat. Each function gives null for other reports. */
internal object HazardReports {
    private const val NANKAI = "南海トラフ地震"
    private const val NANKAI_EXTRA = "南海トラフ地震臨時情報"
    private const val NORTH = "北海道・三陸沖後発地震注意情報"
    private const val LONG_SHAKING = "長周期地震動に関する観測情報"
    private const val TYPHOON = "台風解析・予報情報"
    private const val STORM = "台風の暴風域に入る確率"
    private const val RIVER = "指定河川洪水予報"
    private const val HEAT = "熱中症"

    private fun title(report: ReportNode) = report.text("Control", "Title")
    private fun valid(report: ReportNode) = report.text("Control", "Status") == "通常"
    private fun withdrawn(report: ReportNode) = report.text("Head", "InfoType") == "取消"
    private fun reported(report: ReportNode) = time(report.text("Head", "ReportDateTime"))
    private fun time(text: String): Instant? = runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
    private fun words(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC).trim()

    fun greatQuake(report: ReportNode, place: ReportPlace): GreatQuake? {
        val title = title(report)
        val sea = when {
            title.startsWith(NANKAI) -> GreatQuake.Sea.NANKAI
            title.startsWith(NORTH) -> GreatQuake.Sea.NORTH
            else -> return null
        }
        if (!valid(report)) return null
        val extra = title.startsWith(NANKAI_EXTRA)
        val info = report.first("Body", "EarthquakeInfo")
        val stage = when {
            // Without the explanation the older one stays.
            withdrawn(report) -> if (extra || sea == GreatQuake.Sea.NORTH) GreatQuake.Stage.OVER else return null
            sea == GreatQuake.Sea.NORTH -> GreatQuake.Stage.CAUTION
            !extra -> GreatQuake.Stage.NOTE
            else -> when (info?.text("InfoSerial", "Code")?.take(2)) {
                "11" -> GreatQuake.Stage.INVESTIGATING
                "12" -> GreatQuake.Stage.ALERT
                "13" -> GreatQuake.Stage.CAUTION
                "19" -> GreatQuake.Stage.OVER
                else -> return null
            }
        }
        val text = report.text("Head", "Headline", "Text").ifBlank { info?.text("Text").orEmpty() }
        return GreatQuake(sea, stage, reported(report) ?: return null, words(text).replace(BREAKS, ""), place.area.take(2) in sea.prefectures)
    }

    /** [area] is where the user lives, in the terms of the reports on intensities. */
    fun longShaking(report: ReportNode, area: () -> String): LongShaking? {
        if (title(report) != LONG_SHAKING || !valid(report) || withdrawn(report)) return null
        val observed = report.first("Body", "Intensity", "Observation") ?: return null
        val home = area()
        return LongShaking(
            report.text("Head", "EventID").ifEmpty { return null }, reported(report) ?: return null,
            observed.text("MaxLgInt").toIntOrNull()?.takeIf { it > 0 } ?: return null,
            observed.all("Pref").flatMap { it.all("Area") }.firstOrNull { it.text("Code") == home }?.text("MaxLgInt")?.toIntOrNull()?.takeIf { it > 0 },
        )
    }

    private fun properties(item: ReportNode) = item.all("Kind").flatMap { it.all("Property") }

    fun typhoon(report: ReportNode): Typhoon? {
        if (!title(report).startsWith(TYPHOON) || !valid(report) || withdrawn(report)) return null
        val steps = report.first("Body")?.all("MeteorologicalInfos").orEmpty().flatMap { it.all("MeteorologicalInfo") }
        val points = steps.mapNotNull(::point).sortedBy { it.at }.distinctBy { it.at }
        val now = steps.firstOrNull { it.first("DateTime")?.type == "実況" }?.first("Item")?.let(::properties).orEmpty()
        val name = now.firstNotNullOfOrNull { it.first("TyphoonNamePart") }
        val center = now.firstNotNullOfOrNull { it.first("CenterPart") }
        if (points.isEmpty() || center == null) return null
        val remark = name?.text("Remark").orEmpty()
        val kind = now.firstNotNullOfOrNull { it.first("ClassPart") }?.text("TyphoonClass").orEmpty()
        val course = listOf(
            words(center.text("Direction")).let { if (it.isEmpty()) "" else "${it}へ" },
            center.all("Speed").firstOrNull { it.text("unit") == "km/h" }?.let { words(it.text("description")).ifEmpty { "時速${it.value}キロ" } }.orEmpty(),
        ).joinToString(" ").trim()
        return Typhoon(
            report.text("Head", "EventID").ifEmpty { return null }, reported(report) ?: return null,
            name?.text("Number")?.trim()?.takeLast(2)?.toIntOrNull(), name?.text("Name")?.trim().orEmpty(), name?.text("NameKana")?.trim().orEmpty(),
            words(center.text("Location")), course, points,
            over = "消滅" in remark || "小さくなった" in remark || kind.startsWith("温帯低気圧"),
        )
    }

    private fun point(step: ReportNode): Typhoon.Point? {
        val parts = step.first("Item")?.let(::properties) ?: return null
        val center = parts.firstNotNullOfOrNull { it.first("CenterPart") } ?: return null
        val circle = center.first("ProbabilityCircle")
        val position = (center.all("Coordinate") + circle?.all("BasePoint").orEmpty()).firstNotNullOfOrNull { POSITION.find(it.value) } ?: return null
        val grade = parts.firstNotNullOfOrNull { it.first("ClassPart") }
        val winds = parts.flatMap { it.all("WindPart") }.flatMap { it.all("WindSpeed") }.filter { it.text("unit") == "m/s" }
        val areas = parts.flatMap { it.all("WarningAreaPart") }
        // It can reach farther on one side. The farthest counts.
        fun radius(node: ReportNode) = node.within("Radius").filter { it.text("unit") == "km" }.mapNotNull { it.value.toIntOrNull() }.maxOrNull()
        return Typhoon.Point(
            time(step.text("DateTime")) ?: return null, position.groupValues[1].toDouble(), position.groupValues[2].toDouble(),
            grade?.text("AreaClass")?.trim().orEmpty(), grade?.text("IntensityClass")?.trim().orEmpty(),
            center.all("Pressure").firstNotNullOfOrNull { it.value.toIntOrNull() },
            winds.firstOrNull { it.type == "最大風速" }?.value?.toIntOrNull(), winds.firstOrNull { it.type == "最大瞬間風速" }?.value?.toIntOrNull(),
            circle?.let(::radius), areas.filter { it.type.startsWith("暴風") }.firstNotNullOfOrNull(::radius), areas.filter { it.type == "強風域" }.firstNotNullOfOrNull(::radius),
        )
    }

    fun stormChance(report: ReportNode, place: ReportPlace): StormChance? {
        if (title(report) != STORM || !valid(report) || withdrawn(report)) return null
        val parts = report.first("Body")?.all("MeteorologicalInfos").orEmpty()
        fun chances(items: List<ReportNode>) = items.filter { it.text("Area", "Code") in place.districts }.flatMap { it.within("FiftyKtWindProbability") }
        val totals = parts.flatMap { it.all("MeteorologicalInfo") }.filter { STORM in it.type }.sortedBy { it.type }
        val days = totals.mapNotNull { total -> chances(total.all("Item")).mapNotNull { it.value.toIntOrNull() }.maxOrNull() }
        if (days.isEmpty()) return null
        val series = parts.flatMap { it.all("TimeSeriesInfo") }
        val times = series.flatMap { it.first("TimeDefines")?.all("TimeDefine").orEmpty() }.associate { it.text("timeId") to time(it.text("DateTime")) }
        val peak = chances(series.flatMap { it.all("Item") }).mapNotNull { value -> value.value.toIntOrNull()?.let { it to times[value.text("refID")] } }.maxByOrNull { it.first }
        val reported = reported(report) ?: return null
        return StormChance(
            report.text("Head", "EventID").ifEmpty { return null }, reported, days, time(totals.first().text("DateTime")) ?: reported, peak?.takeIf { it.first > 0 }?.second,
        )
    }

    /** Null as well for a river that is not in the prefecture of the user. [office] is the one that forecasts the weather there. */
    fun river(report: ReportNode, region: Region, place: ReportPlace, office: String): RiverFlood? {
        if (title(report) != RIVER || !valid(report)) return null
        val headline = report.first("Head", "Headline") ?: return null
        val information = headline.all("Information")
        val towns = report.first("Body")?.all("Warning").orEmpty().flatMap { it.within("Area") }.map { it.text("CityCode") }.filter { it.isNotEmpty() }
        val near = towns.any(place::isCity)
        val here = near || information.filter { "府県予報区" in it.type }.flatMap { it.within("Area") }.any { it.text("Code") == office }
        if (!here) return null
        val main = information.firstOrNull { "予報区域" in it.type }?.first("Item") ?: return null
        val kind = main.first("Kind") ?: return null
        val over = withdrawn(report) || "解除" in kind.text("Name")
        return RiverFlood(
            report.text("Head", "EventID").ifEmpty { main.text("Areas", "Area", "Code") }.ifEmpty { return null },
            main.text("Areas", "Area", "Name"), reported(report) ?: return null,
            // The second digit tells only how it came to this level.
            level = if (over) 0 else kind.text("Code").take(1).toIntOrNull() ?: return null,
            words(kind.text("Name")).replace(" ", ""), words(headline.text("Text")).replace(BREAKS, " ").replace(BRACKETED, ""), near,
            stations(report).sortedByDescending { station -> region.city.endsWith(station.place) || station.place.endsWith(region.city) || region.city.substringBefore('市') + "市" == station.place },
        )
    }

    private fun stations(report: ReportNode): List<RiverFlood.Station> {
        val series = report.first("Body")?.all("MeteorologicalInfos").orEmpty().filter { it.type == "水位・流量情報" }.flatMap { it.all("TimeSeriesInfo") }
        return series.flatMap { part ->
            val times = part.first("TimeDefines")?.all("TimeDefine").orEmpty().associate { it.text("timeId") to time(it.text("DateTime")) }
            part.all("Item").mapNotNull { item ->
                val values = properties(item).flatMap { it.within("WaterLevel") + it.within("Discharge") }
                val levels = values.filter { it.type == "レベル" }.associate { it.text("refID") to it.value.toIntOrNull() }
                val waters = values.filter { it.type != "レベル" }.mapNotNull { value ->
                    val id = value.text("refID")
                    RiverFlood.Water(times[id] ?: return@mapNotNull null, value.value.toDoubleOrNull() ?: return@mapNotNull null, if (value.type == "流量") "m³/s" else "m", levels[id] ?: return@mapNotNull null)
                }.sortedBy { it.at }
                if (waters.isEmpty()) null else RiverFlood.Station(item.text("Station", "Name"), item.text("Station", "Location"), waters)
            }
        }
    }

    /** Null as well for another prefecture, which only the title tells. [office] is the one that forecasts the weather there. */
    fun heat(report: ReportNode, region: Region, office: String): HeatAlert? {
        if (!title(report).startsWith(HEAT) || !valid(report)) return null
        val area = report.text("Head", "Title").substringBefore(HEAT)
        val part = PARTS[office]
        val here = when {
            part != null -> part in area && "除" !in area
            // The prefecture without its distant islands.
            else -> area.startsWith(region.prefecture) && ("奄美" !in area || "除" in area)
        }
        if (!here) return null
        val reported = reported(report) ?: return null
        val text = report.first("Body", "Comment")?.all("Text").orEmpty().firstOrNull { it.type == "本文" }?.value.orEmpty().trim()
        val today = (time(report.text("Head", "TargetDateTime")) ?: reported).japaneseDate()
        val first = words(text.substringBefore("\n"))
        val tomorrow = "明日" in first.substringBefore("。") && today == reported.japaneseDate()
        val index = text.substringAfter("予測される日最高暑さ指数", "").substringAfter("\n").substringBefore("\n")
        return HeatAlert(
            if (tomorrow) today.plusDays(1) else today, reported, "特別" in report.text("Head", "Title"), first,
            NUMBER.findAll(words(index)).mapNotNull { it.value.toIntOrNull() }.maxOrNull(), withdrawn(report),
        )
    }

    private val BREAKS = Regex("""\s*\n\s*""")
    private val BRACKETED = Regex("""^(【[^】]*】|〔[^〕]*〕|《[^》]*》|\[[^]]*]|\s)+""")
    private val POSITION = Regex("""^([+-]\d+\.\d+)([+-]\d+\.\d+)""")
    private val NUMBER = Regex("""\d+""")
    /** Prefectures that several offices share, with a word that only the name of that part has. */
    private val PARTS = mapOf(
        "011000" to "宗谷", "012000" to "上川", "013000" to "網走", "014030" to "十勝", "014100" to "釧路", "015000" to "胆振", "016000" to "石狩", "017000" to "渡島",
        "460040" to "奄美", "471000" to "沖縄本島", "472000" to "大東", "473000" to "宮古", "474000" to "八重山",
    )
}
