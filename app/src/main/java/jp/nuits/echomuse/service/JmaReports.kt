package jp.nuits.echomuse.service

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import java.text.Normalizer
import java.time.Instant
import java.time.OffsetDateTime
import javax.xml.parsers.SAXParserFactory

/**
 * A part of a report of the Japan Meteorological Agency. AXIS sends the reports as JSON made from the XML, so both
 * become the same tree. In the JSON some names end with "_", and what can repeat is always a list.
 */
internal class ReportNode(val value: String, private val parts: Map<String, List<ReportNode>>) {
    fun all(name: String): List<ReportNode> = parts[name].orEmpty()

    fun first(vararg path: String): ReportNode? = path.fold(this as ReportNode?) { node, name -> node?.all(name)?.firstOrNull() }

    fun text(vararg path: String): String = first(*path)?.value.orEmpty()

    val type get() = text("type")

    /** Every part with this name, however deep. */
    fun within(name: String): List<ReportNode> = parts.flatMap { (key, nodes) -> nodes.flatMap { (if (key == name) listOf(it) else emptyList()) + it.within(name) } }

    companion object {
        /**
         * Large reports list every city of a prefecture. [keep] gets each part as soon as it is complete, with its name, and
         * drops it by returning false, so that the whole report is never in memory.
         */
        fun ofJson(json: String, keep: (String, ReportNode) -> Boolean = { _, _ -> true }): ReportNode = JsonReader(StringReader(json)).use { read(it, keep) }

        private fun read(json: JsonReader, keep: (String, ReportNode) -> Boolean): ReportNode {
            when (json.peek()) {
                JsonToken.BEGIN_OBJECT -> {
                    var value = ""
                    val parts = mutableMapOf<String, MutableList<ReportNode>>()
                    json.beginObject()
                    while (json.hasNext()) {
                        val key = json.nextName()
                        val name = key.removeSuffix("_")
                        val list = json.peek() == JsonToken.BEGIN_ARRAY
                        if (key == "valueOf_") {
                            value = read(json, keep).value
                            continue
                        }
                        val nodes = parts.getOrPut(name) { mutableListOf() }
                        if (list) json.beginArray()
                        while (!list || json.hasNext()) {
                            read(json, keep).takeIf { keep(name, it) }?.let(nodes::add)
                            if (!list) break
                        }
                        if (list) json.endArray()
                    }
                    json.endObject()
                    return ReportNode(value, parts)
                }
                JsonToken.BOOLEAN -> return ReportNode(json.nextBoolean().toString(), emptyMap())
                JsonToken.STRING, JsonToken.NUMBER -> return ReportNode(json.nextString(), emptyMap())
                else -> {
                    json.skipValue()
                    return ReportNode("", emptyMap())
                }
            }
        }

        fun ofXml(xml: String, keep: (String, ReportNode) -> Boolean = { _, _ -> true }): ReportNode {
            class Open(val value: StringBuilder = StringBuilder(), val parts: MutableMap<String, MutableList<ReportNode>> = mutableMapOf())
            val root = Open()
            val open = ArrayDeque(listOf(root))
            SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser().parse(InputSource(StringReader(xml)), object : DefaultHandler() {
                override fun startElement(uri: String?, name: String, fullName: String?, attributes: Attributes) {
                    open.addLast(Open().apply {
                        for (i in 0 until attributes.length) parts[attributes.getLocalName(i)] = mutableListOf(ReportNode(attributes.getValue(i), emptyMap()))
                    })
                }

                override fun characters(text: CharArray, start: Int, length: Int) {
                    open.last().value.append(text, start, length)
                }

                override fun endElement(uri: String?, name: String, fullName: String?) {
                    val node = open.removeLast().let { ReportNode(it.value.trim().toString(), it.parts) }
                    if (keep(name, node)) open.last().parts.getOrPut(name) { mutableListOf() } += node
                }
            })
            return root.parts.values.first().first()
        }
    }
}

/** Reads the reports that the device uses. */
internal class JmaReports(
    private val areas: MapAreas,
    cities: Sequence<String>,
    quakeAreas: () -> MapAreas,
    coasts: () -> MapAreas,
) {
    private val quakeAreas by lazy(quakeAreas)
    private val coasts by lazy(coasts)

    /** All that one report says about one kind of danger, such as storms, by the code of the area. */
    class Warnings(val kind: String, val reported: Instant, val byArea: Map<String, List<Warning>>)

    private val cityAreas = cities.filter { it.isNotBlank() }.map { it.split('\t') }.associateTo(java.util.TreeMap()) { it[0] to it[1] }

    /** Null unless the report is in the format that began in May 2026, which has one report for each kind of danger. */
    fun warnings(report: ReportNode): Warnings? {
        if (!real(report) || !title(report).startsWith(WARNINGS)) return null
        val table = report.first("Body")?.all("Warning")?.firstOrNull { "一次細分区域" in it.type } ?: return null
        return Warnings(title(report), reported(report) ?: return null, table.all("Item").associate { item ->
            item.text("Area", "Code") to item.all("Kind")
                .filter { it.text("Name").isNotEmpty() && it.text("Status") != "解除" }
                .mapNotNull { kind -> level(kind.text("Name"))?.let { Warning(kind.text("Name"), it) } }
        })
    }

    /** Null unless the report has both the epicenter and the intensities. [region] is the place of the user, and [here] the same for the reports. */
    fun quake(report: ReportNode, region: Region, here: ReportPlace): Quake? {
        if (!real(report) || title(report) != QUAKE) return null
        val quake = report.first("Body", "Earthquake") ?: return null
        val observed = report.first("Body", "Intensity", "Observation") ?: return null
        val place = quake.first("Hypocenter", "Area") ?: return null
        val position = POSITION.find(place.text("Coordinate")) ?: return null
        val home = here.area
        val cities = observed.all("Pref").flatMap { it.all("Area") }.flatMap { it.all("City") }
        val shaken = cities
            .mapNotNull { city -> shaking(city.text("MaxInt"))?.let { area(city.text("Code")) to it } }
            .groupBy({ it.first }, { it.second }).mapValues { it.value.max() }
        // The report lists every city that felt it.
        val felt = if (here.city.isEmpty() || region.city.isEmpty()) shaken[home]
            else cities.filter { here.isQuakeCity(it.text("Code"), it.text("Name")) }.mapNotNull(::felt).maxOrNull()
        return Quake(
            id = report.text("Head", "EventID").ifEmpty { return null },
            occurred = time(quake.text("OriginTime")) ?: return null,
            reported = reported(report) ?: return null,
            place = place.text("Name"),
            latitude = position.groupValues[1].toDouble(), longitude = position.groupValues[2].toDouble(),
            magnitude = quake.text("Magnitude").toDoubleOrNull()?.takeIf { it.isFinite() },
            depthKm = position.groupValues[3].toIntOrNull()?.let { -it / 1000 },
            strongest = shaking(observed.text("MaxInt")) ?: return null,
            home = felt,
            places = shaken.mapNotNull { (code, shaking) ->
                // Some areas have several entries on the map. The largest is where the label belongs.
                val area = areas.all.filter { it.code == code }.maxByOrNull { it.outlines.sumOf { points -> points.size } } ?: return@mapNotNull null
                // The area of the user can have shaken more elsewhere.
                if (code == home && shaking == felt) ShakenPlace(area.name, region.latitude, region.longitude, shaking)
                else ShakenPlace(area.name, area.middle.first, area.middle.second, shaking)
            } + listOfNotNull(felt?.takeIf { it != shaken[home] }?.let { ShakenPlace(region.shortName(japanese = true), region.latitude, region.longitude, it) }),
            tsunami = report.text("Body", "Comments", "ForecastComment", "Text").replace("\n", ""),
        )
    }

    /** Without data from a place that must have shaken strongly, the agency says "震度５弱以上未入電" in its place. */
    private fun felt(city: ReportNode): Shaking? =
        listOfNotNull(shaking(city.text("MaxInt")), if ("５弱以上" in city.text("Condition")) Shaking.FIVE_LOW else null).maxOrNull()

    /** The first report on an earthquake, about 90 seconds after it. It has only intensities, only from 3, and only the strongest of each area with several cities. */
    fun earlyQuake(report: ReportNode, region: Region): Quake? {
        if (!real(report) || title(report) != EARLY_QUAKE) return null
        val observed = report.first("Body", "Intensity", "Observation") ?: return null
        val home = quakeAreas.at(region.latitude, region.longitude).code
        val shaken = observed.all("Pref").flatMap { it.all("Area") }
            .mapNotNull { area -> shaking(area.text("MaxInt"))?.let { area.text("Code") to it } }.toMap()
        return Quake(
            id = report.text("Head", "EventID").ifEmpty { return null },
            occurred = time(report.text("Head", "TargetDateTime")) ?: return null,
            reported = reported(report) ?: return null,
            place = "", latitude = null, longitude = null, magnitude = null, depthKm = null,
            strongest = shaking(observed.text("MaxInt")) ?: return null,
            home = shaken[home],
            places = quakeAreas.all.mapNotNull { area ->
                val shaking = shaken[area.code] ?: return@mapNotNull null
                if (area.code == home) ShakenPlace(area.name, region.latitude, region.longitude, shaking)
                else ShakenPlace(area.name, area.middle.first, area.middle.second, shaking)
            },
            tsunami = report.text("Body", "Comments", "ForecastComment", "Text").replace("\n", ""),
        )
    }

    /** A report on an earthquake that was taken back. [early] is true if it was only the first one. */
    class Withdrawal(val id: String, val reported: Instant, val early: Boolean)

    fun withdrawal(report: ReportNode): Withdrawal? {
        if (!valid(report) || report.text("Head", "InfoType") != "取消" || title(report) != QUAKE && title(report) != EARLY_QUAKE) return null
        return Withdrawal(report.text("Head", "EventID"), reported(report) ?: return null, title(report) == EARLY_QUAKE)
    }

    /** Both the warnings and the later reports with times and measurements list every coast where something is in force. */
    fun tsunami(report: ReportNode, region: Region): Tsunami? {
        val warnings = title(report).startsWith(TSUNAMI_WARNINGS)
        if (!valid(report) || !warnings && !title(report).startsWith(TSUNAMI_REPORT)) return null
        val near = coasts.coastsOf(region.latitude, region.longitude).map { it.code }
        val reported = reported(report) ?: return null
        // Without its details a warning stays in force.
        if (report.text("Head", "InfoType") == "取消") return if (warnings) Tsunami(reported, emptyList(), near, withdrawn = true) else null
        val tsunami = report.first("Body", "Tsunami") ?: return null
        val measured = tsunami.first("Observation")?.all("Item").orEmpty().associate { item ->
            item.text("Area", "Code") to item.all("Station").mapNotNull { station ->
                val height = words(station.first("MaxHeight", "TsunamiHeight")?.text("description").orEmpty())
                NUMBER.find(height)?.let { it.value.toDouble() to "${station.text("Name")} $height" }
            }.maxByOrNull { it.first }?.second
        }
        val items = tsunami.first("Forecast")?.all("Item") ?: return null
        return Tsunami(reported, items.mapNotNull { item ->
            val code = item.text("Area", "Code")
            CoastTsunami(
                code, item.text("Area", "Name"), tsunamiLevel(item.text("Category", "Kind", "Name")) ?: return@mapNotNull null,
                arrival = time(item.text("FirstHeight", "ArrivalTime")),
                state = item.text("FirstHeight", "Condition"),
                height = words(item.first("MaxHeight", "TsunamiHeight")?.text("description").orEmpty()),
                measured = measured[code].orEmpty(),
            )
        }, near)
    }

    /** What to show when no report on a tsunami came within the last week. */
    fun noTsunami(at: Instant, region: Region) = Tsunami(at, emptyList(), coasts.coastsOf(region.latitude, region.longitude).map { it.code })

    /**
     * Reports on earthquakes name the wards of large cities, and the list has only the city. It also divides some cities,
     * which the reports do not.
     */
    private fun area(city: String): String? = cityAreas[city]
        ?: cityAreas.ceilingEntry(city)?.takeIf { it.key.take(5) == city.take(5) }?.value
        ?: cityAreas.floorEntry(city)?.takeIf { it.key.take(3) == city.take(3) }?.value

    companion object {
        const val CITIES = "disaster/cities.tsv"
        private const val WARNINGS = "気象警報・注意報（Ｒ０６）"
        private const val OLD_WARNINGS = "気象警報・注意報（Ｈ２７）"
        private const val QUAKE = "震源・震度に関する情報"
        private const val EARLY_QUAKE = "震度速報"
        // From about March 2027 each has two formats, which end with "a" and "b".
        private const val TSUNAMI_WARNINGS = "津波警報・注意報・予報"
        private const val TSUNAMI_REPORT = "津波情報"
        private val NUMBER = Regex("""\d+(\.\d+)?""")
        /** Latitude, longitude and height in meters. The height is missing if the depth is not known. */
        private val POSITION = Regex("""^([+-][\d.]+)([+-][\d.]+)([+-]\d+)?/""")

        fun title(report: ReportNode) = report.text("Control", "Title")

        /** Drills and tests of the agency come in the same way as real reports. */
        private fun valid(report: ReportNode) = report.text("Control", "Status") == "通常"

        private fun real(report: ReportNode) = valid(report) && report.text("Head", "InfoType") != "取消"

        /** Numbers and units come in wide characters. */
        private fun words(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC)

        private fun tsunamiLevel(name: String): TsunamiLevel? =
            if ("解除" in name) null else TsunamiLevel.entries.firstOrNull { name.startsWith(it.japanese) }

        /** The areas of a report in the format before May 2026, which leaves out the new danger warnings. */
        fun oldWarningAreas(report: ReportNode): List<String> =
            if (!title(report).startsWith(OLD_WARNINGS)) emptyList()
            else report.first("Body")?.all("Warning").orEmpty().filter { "一次細分区域" in it.type }.flatMap { it.all("Item") }.map { it.text("Area", "Code") }

        fun level(name: String): Int? = when {
            name.endsWith("特別警報") -> 5
            name.endsWith("危険警報") -> 4
            name.endsWith("警報") -> 3
            name.endsWith("注意報") -> 2
            else -> null
        }

        private fun shaking(text: String): Shaking? = Shaking.entries.firstOrNull { it.english == text }

        private fun reported(report: ReportNode) = time(report.text("Head", "ReportDateTime"))

        private fun time(text: String): Instant? = runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
    }
}
