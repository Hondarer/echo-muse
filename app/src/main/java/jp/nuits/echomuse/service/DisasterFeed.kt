package jp.nuits.echomuse.service

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Turns the messages of AXIS into events. AXIS sends only what is new, so [refill] gets what is in force already, and what
 * was missed, from the public feeds of the Japan Meteorological Agency.
 */
internal class DisasterFeed(
    private val areas: () -> MapAreas,
    private val cities: () -> Sequence<String>,
    private val offices: () -> Sequence<String>,
    private val quakeAreas: () -> MapAreas,
    private val coasts: () -> MapAreas,
    private val forecasts: () -> Sequence<String>,
    private val volcanoes: () -> Sequence<String>,
    private val region: () -> Region?,
    private val receive: (DisasterEvent) -> Unit,
    private val withdraw: (JmaReports.Withdrawal) -> Unit,
    private val warn: (EarlyWarning) -> Unit,
    /** The time of the last earthquake report that a refill has read. It outlives the app. */
    private val quakesRead: Mark,
    private val get: suspend (HttpUrl) -> WebText.Reply = WebText::get,
    private val lines: suspend (HttpUrl, (String) -> Unit) -> Unit = WebText::lines,
    private val clock: () -> Instant = Instant::now,
) {
    interface Mark { var value: String }

    private class Entry(val reported: Instant, val warnings: List<Warning>)

    private val reports by lazy { JmaReports(areas(), cities(), quakeAreas, coasts) }
    private val lock = Mutex()
    /** The last report by area and kind of danger. */
    private val board = mutableMapOf<String, MutableMap<String, Entry>>()
    /**
     * The area whose [board] has been filled. Before that it lacks kinds of danger, and showing it would take
     * warnings back that are still in force and then announce them again.
     */
    private var filled: String? = null

    /**
     * Files of [HAZARD_FILE]. It is not known in which feed the agency lists them, and the feeds are too large to read them twice.
     * Only [refill] uses it.
     */
    private val rare = mutableListOf<MatchResult>()

    private var place: Pair<Region, ReportPlace>? = null
    /** The last report on each part of the forecast, for this area. */
    private var forecast: Pair<String, MutableMap<String, DashboardReports.ForecastPart>>? = null
    /** Null until it is known what is in force. */
    private var mountains: Volcanoes? = null
    /** The cities that each volcano can affect. */
    private val towns = mutableMapOf<String, List<String>>()
    private val officeOf by lazy { offices().filter { it.isNotBlank() }.associate { it.substringBefore('\t') to it.substringAfter('\t') } }

    @Synchronized
    private fun reportPlace(region: Region): ReportPlace = place?.takeIf { it.first == region }?.second
        ?: ReportPlace.of(region, area(region), cities(), forecasts()).also { place = region to it }
    /** AXIS sends the present format. If it does not, each old report tells when to look at the feeds. */
    @Volatile private var presentFormat = false

    /** What a message was. If [refill] is set, the feeds have something that the message lacks. */
    data class Received(val kind: String, val used: Boolean = false, val refill: Boolean = false)

    suspend fun message(text: String): Received {
        // Some reports have megabytes. Reading them only to drop them would take most of the memory of the device.
        val code = code(text)
        if (if (code == null) text.length > MAX_UNNAMED else !USED.matches(code) || code == OLD_WARNINGS && presentFormat) return Received(code ?: "large")
        val home = region()
        // These come from each office for its own cities, and are for one part of the country.
        if (code != null && LOCAL.matches(code) && (home == null || office(text) !in officesOf(home))) return Received(code)
        if (code != null && home != null && LARGE.matches(code)) {
            val report = ReportNode.ofJson(text, DashboardReports.wanted(code, reportPlace(home))).first("message") ?: return Received(code)
            return Received(JmaReports.title(report), used = apply(report))
        }
        val json = JSONObject(text)
        val channel = json.optString("channel")
        if (channel == "breaking-news") {
            receive(json.optJSONObject("message")?.let(NewsFlash::of) ?: return Received(channel))
            return Received(channel, used = true)
        }
        if (channel == "eew") {
            val warning = json.optJSONObject("message")?.let(EarlyWarning::of) ?: return Received(channel)
            // Without the lock, because it cannot wait.
            warn(warning)
            return Received(channel, used = true)
        }
        // Other channels have formats of their own. An early warning or news must not pass for an observed event.
        if (channel !in OFFICIAL) return Received(channel.take(40).ifEmpty { "other" })
        val report = ReportNode.ofJson((json.optJSONObject("message") ?: return Received(channel)).toString())
        val title = JmaReports.title(report)
        if (apply(report)) {
            if (code?.startsWith("VPWW") != false && channel == "jmx-meteorology") presentFormat = true
            return Received(title, used = true)
        }
        val refill = !presentFormat && home != null && area(home) in JmaReports.oldWarningAreas(report)
        return Received(title, used = refill, refill = refill)
    }

    /** The kind of a report of the agency, such as VXSE53. AXIS puts it into the name of the report. */
    private fun code(text: String): String? {
        val name = text.lastIndexOf("\"uuid_\"")
        return if (name < 0) null else CODE.find(text.substring(name, minOf(text.length, name + 80)))?.groupValues?.get(1)
    }

    /** The office that a report comes from, which follows its [code]. */
    private fun office(text: String): String? = OFFICE.find(text.substring(maxOf(0, text.lastIndexOf("\"uuid_\""))).take(80))?.groupValues?.get(1)

    /** Two offices leave the forecast to a neighbor, but not the warnings. */
    private fun officesOf(region: Region): List<String> = officeOf[area(region)].let { listOfNotNull(it, FORECAST_OFFICES[it]) }

    /** Returns false if the report is of a kind that is not used. */
    private suspend fun apply(report: ReportNode): Boolean = lock.withLock {
        val place = region()
        reports.warnings(report)?.let { warnings ->
            for ((area, list) in warnings.byArea) {
                val kinds = board.getOrPut(area) { mutableMapOf() }
                val before = kinds[warnings.kind]
                if (before == null || warnings.reported >= before.reported) kinds[warnings.kind] = Entry(warnings.reported, list)
            }
            if (place != null && filled == area(place) && filled in warnings.byArea) show(place)
            return true
        }
        if (place == null) return false
        if (dashboard(report, reportPlace(place), place) || hazard(report, place)) return true
        reports.withdrawal(report)?.let(withdraw)
            ?: (reports.quake(report, place, reportPlace(place)) ?: reports.earlyQuake(report, place) ?: reports.tsunami(report, place))?.let(receive)
            ?: return false
        true
    }

    private fun hazard(report: ReportNode, region: Region): Boolean {
        val here = reportPlace(region)
        val office = officesOf(region).firstOrNull().orEmpty()
        val event = HazardReports.greatQuake(report, here)
            ?: HazardReports.longShaking(report) { quakeAreas().at(region.latitude, region.longitude).code }
            ?: HazardReports.typhoon(report) ?: HazardReports.stormChance(report, here)
            ?: HazardReports.river(report, region, here, office) ?: HazardReports.heat(report, region, office) ?: return false
        receive(event)
        return true
    }

    private fun dashboard(report: ReportNode, here: ReportPlace, region: Region): Boolean {
        val now = clock()
        (DashboardReports.outlook(report, here) ?: DashboardReports.bulletin(report, here))?.let { receive(it); return true }
        DashboardReports.forecast(report, here)?.let { part ->
            val parts = forecast?.takeIf { it.first == here.area }?.second ?: mutableMapOf<String, DashboardReports.ForecastPart>().also { forecast = here.area to it }
            val before = parts[part.kind]
            if (before != null && before.reported > part.reported) return true
            // The high of today is missing from the evening on, and the low from the morning on.
            val known = before?.days.orEmpty().associateBy { it.date }
            parts[part.kind] = DashboardReports.ForecastPart(
                part.kind, part.reported, part.days.map { it.copy(high = it.high ?: known[it.date]?.high, low = it.low ?: known[it.date]?.low) }, part.risks, part.trend,
            )
            // The parts come within minutes. Without the days there is nothing to show.
            DashboardReports.join(here.area, parts.values, now.japaneseDate())?.let(receive)
            return true
        }
        val states = DashboardReports.volcanoes(report)
        val eruption = DashboardReports.eruption(report)
        val ash = DashboardReports.ash(report, here)
        if (states == null && eruption == null && ash == null) return false
        // Before the refill it is not known what else is in force. The refill brings this report as well.
        val known = mountains ?: return true
        val next = when {
            states != null -> states.fold(known) { all, state -> with(all, state, here, region) }
            eruption != null -> with(known, eruption, here, region)
            else -> known.copy(ash = known.ash.filter { it.volcano != ash!!.volcano } + ash!!)
        }
        show(next.copy(reported = maxOf(known.reported, states?.maxOfOrNull { it.reported } ?: eruption?.reported ?: ash!!.reported)))
        return true
    }

    private fun show(volcanoes: Volcanoes) {
        mountains = volcanoes
        receive(volcanoes)
    }

    private fun near(volcano: Volcanoes.Volcano, towns: List<String>, here: ReportPlace, region: Region) =
        towns.any(here::isCity) || MapAreas.distanceKm(region.latitude, region.longitude, volcano.latitude, volcano.longitude) <= VOLCANO_KM

    private fun with(all: Volcanoes, state: DashboardReports.VolcanoState, here: ReportPlace, region: Region) = all.copy(all = all.all.map {
        if (it.code != state.code || it.reported != null && it.reported > state.reported) return@map it
        towns[it.code] = state.towns
        it.copy(level = state.level, numbered = state.numbered, label = state.label, near = near(it, state.towns, here, region), reported = state.reported)
    })

    private fun with(all: Volcanoes, eruption: DashboardReports.EruptionReport, here: ReportPlace, region: Region): Volcanoes {
        val before = all.eruptions.firstOrNull { it.volcano == eruption.volcano }
        if (before != null && before.at > eruption.at) return all
        val near = all.all.firstOrNull { it.code == eruption.volcano }?.let { near(it, eruption.towns + towns[it.code].orEmpty(), here, region) } ?: false
        val same = before?.takeIf { it.at == eruption.at }
        // The first report on an eruption does not say how high the smoke went.
        val plume = eruption.plume.ifEmpty { same?.plume.orEmpty() }
        return all.copy(eruptions = all.eruptions - setOfNotNull(before) + Volcanoes.Eruption(eruption.volcano, eruption.name, eruption.kind, eruption.at, plume, near, eruption.reported, eruption.urgent || same?.urgent == true))
    }

    private fun area(region: Region) = areas().at(region.latitude, region.longitude).code

    private fun show(region: Region) {
        val home = area(region)
        val entries = board[home]?.values.orEmpty()
        receive(RegionWarnings(
            home,
            // Without any report in the last week nothing is in force.
            entries.maxOfOrNull { it.reported } ?: clock().truncatedTo(ChronoUnit.DAYS),
            entries.flatMap { it.warnings }.distinct().sortedByDescending { it.level },
            around = near(region, AROUND_KM).associateWith { code -> board[code]?.values.orEmpty().flatMap { it.warnings }.maxOfOrNull { it.level } ?: 0 }
                .filterValues { it > 0 },
        ))
    }

    /** The codes of the areas around, nearest first, beginning with the one of the region. */
    private fun near(region: Region, km: Double): List<String> = (listOf(area(region)) + areas().all
        .map { it.code to it.middle.let { (latitude, longitude) -> MapAreas.distanceKm(region.latitude, region.longitude, latitude, longitude) } }
        .filter { it.second <= km }.sortedBy { it.second }.map { it.first }).distinct()

    /** Reads the feeds. Throws if that fails. What has arrived until then is shown all the same. */
    suspend fun refill() {
        val place = region() ?: return
        rare.clear()
        var failure: IOException? = null
        // The rest is tried all the same if one fails.
        for (part in listOf<suspend (Region) -> Unit>(::refillQuakes, ::refillWarnings, ::refillVolcanoes, ::refillForecast, ::refillHazards)) try {
            part(place)
        } catch (e: IOException) {
            failure = failure ?: e
        }
        failure?.let { throw it }
    }

    private suspend fun refillForecast(place: Region) {
        val offices = officesOf(place)
        val found = mutableMapOf<String, MatchResult>()
        // The short list has the last hours, and the long one several megabytes.
        for (feed in listOf(FORECAST_FEED, LONG_FORECAST_FEED)) {
            if (found.size == FORECASTS) break
            for (file in files(feed, FORECAST_FILE) { it.groupValues[2] == TREND || it.groupValues[3] in offices }) {
                val (at, kind, office) = file.destructured
                if (kind == "VPWP50" && office != offices.first()) continue
                if (at > found[kind]?.groupValues?.get(1).orEmpty()) found[kind] = file
            }
        }
        val here = reportPlace(place)
        for ((kind, file) in found) apply(ReportNode.ofXml(text(file.value), DashboardReports.wanted(kind, here)))
    }

    /** What is in force of the reports that come only now and then. The other parts have found them in the feeds. */
    private suspend fun refillHazards(place: Region) {
        val prefecture = area(place).take(2)
        fun since(length: Duration) = FILE_TIME.format(clock().minus(length))
        val typhoons = since(Typhoon.LASTS)
        val rivers = since(RiverFlood.LASTS)
        val heat = since(HEAT_LASTS)
        val files = rare.filter {
            val (at, kind, office) = it.destructured
            when {
                kind.startsWith("VPT") -> at >= typhoons
                // Each river has its own number within the prefecture.
                kind.startsWith("VXKO") -> at >= rivers && office.take(2) == prefecture
                else -> at >= heat
            }
        }.distinctBy { it.value }.sortedBy { it.groupValues[1] }
        val (alerts, others) = files.partition { it.groupValues[2] == "VPFT50" }
        val last = others.groupBy { it.groupValues[2] to it.groupValues[3] }.values.map { it.last() }.takeLast(MAX_HAZARDS)
        val here = reportPlace(place)
        for (file in last) apply(ReportNode.ofXml(text(file.value), DashboardReports.wanted(file.groupValues[2], here)))
        // Only the report itself tells the prefecture if the name of the file has the office in Tokyo.
        val own = alerts.filter { it.groupValues[3].take(2) == prefecture }.ifEmpty { alerts.takeLast(MAX_ALERTS) }
        for (file in own.takeLast(MAX_ALERTS)) apply(ReportNode.ofXml(text(file.value)))
    }

    private suspend fun refillVolcanoes(place: Region) {
        val here = reportPlace(place)
        val now = clock()
        val quiet = volcanoes().filter { it.isNotBlank() }.map { it.split('\t') }.map {
            Volcanoes.Volcano(it[0], it[1], it[2], it[3].toDouble(), it[4].toDouble(), 1, it[5] == "1")
        }.map { it.copy(near = near(it, emptyList(), here, place)) }.toList()
        val inForce = DashboardReports.volcanoesInForce(text(VOLCANOES))
        val files = files(QUAKES_FEED, VOLCANO_FILE) { true }.distinctBy { it.value }.sortedBy { it.groupValues[1] }
        val (ash, eruptions) = files.partition { it.groupValues[2] !in ERUPTIONS }
        lock.withLock {
            val known = inForce.fold(Volcanoes(inForce.maxOfOrNull { it.reported } ?: now, quiet, mountains?.eruptions.orEmpty().filter { it.at > now.minus(WEEK) })) { all, state ->
                with(all, state, here, place)
            }
            if (region() == place) show(known)
        }
        eruptions.takeLast(MAX_ERUPTIONS).forEach { apply(ReportNode.ofXml(text(it.value))) }
        // Ash can come only from the few that are active. Their forecasts come together, every 3 hours.
        val active = lock.withLock { mountains?.all.orEmpty() }.any {
            it.level >= 2 && MapAreas.distanceKm(place.latitude, place.longitude, it.latitude, it.longitude) < ASH_KM
        }
        if (active) ash.takeLast(MAX_ASH).forEach { apply(ReportNode.ofXml(text(it.value))) }
    }

    private suspend fun refillWarnings(place: Region) {
        val home = area(place)
        var complete = false
        try {
            val near = near(place, NEAR_KM).mapNotNull(officeOf::get).distinct().take(MAX_OFFICES)
            // The last report on each kind of danger from each office.
            val (warnings, bulletins) = files(WARNINGS_FEED, WARNING_FILE) { it.groupValues[3] in near }.partition { it.groupValues[2].startsWith("VPWW") }
            warnings.groupBy { it.groupValues[2] to it.groupValues[3] }.values.map { files -> files.maxBy { it.groupValues[1] }.value }
                .forEach { apply(ReportNode.ofXml(text(it))) }
            complete = true
            // Later than this they are over.
            val recent = FILE_TIME.format(clock().minus(BULLETIN_LASTS))
            bulletins.filter { it.groupValues[3] == near.first() && it.groupValues[1] >= recent }.distinctBy { it.value }.sortedBy { it.groupValues[1] }
                .forEach { apply(ReportNode.ofXml(text(it.value))) }
        } finally {
            lock.withLock {
                if (region() == place) {
                    filled = home
                    if (complete || board[home] != null) show(place)
                }
            }
        }
    }

    private suspend fun refillQuakes(place: Region) {
        val since = quakesRead.value
        val files = files(QUAKES_FEED, QUAKE_FILE) { true }.distinctBy { it.value }.sortedBy { it.groupValues[1] }
        // Tsunami first. The last warnings are in force until others replace them, and one later report has the details.
        val warnings = files.lastOrNull { it.groupValues[2] in TSUNAMI_WARNINGS }
        val details = files.lastOrNull { it.groupValues[2] in TSUNAMI_REPORTS && it.groupValues[1] >= warnings?.groupValues?.get(1).orEmpty() }
        if (warnings == null && details == null) lock.withLock {
            if (region() == place) receive(reports.noTsunami(clock().truncatedTo(ChronoUnit.DAYS), place))
        }
        listOfNotNull(warnings, details).forEach { apply(ReportNode.ofXml(text(it.value))) }
        val full = files.lastOrNull { it.groupValues[2] == "VXSE53" }?.groupValues?.get(1).orEmpty()
        for (file in files) {
            val (at, kind) = file.destructured
            // The full report follows the first one, so that one matters only at the end.
            if (at <= since || kind != "VXSE53" && (kind != "VXSE51" || at < full)) continue
            apply(ReportNode.ofXml(text(file.value)))
            quakesRead.value = at
        }
        // The last of each, and how the last earthquakes shook high buildings.
        val great = files.filter { it.groupValues[2].startsWith("VYSE") }.groupBy { it.groupValues[2] }.values.map { it.last() }
        for (file in great + files.filter { it.groupValues[2] == "VXSE62" }.takeLast(MAX_LONG_SHAKING)) apply(ReportNode.ofXml(text(file.value)))
    }

    /** The files that a feed lists. It has several megabytes and one address in a line. */
    private suspend fun files(feed: String, form: Regex, wanted: (MatchResult) -> Boolean): List<MatchResult> {
        val found = mutableListOf<MatchResult>()
        lines(feed.toHttpUrl()) { line ->
            if ("<id>" !in line) return@lines
            form.find(line)?.takeIf(wanted)?.let(found::add)
            HAZARD_FILE.find(line)?.let(rare::add)
        }
        return found
    }

    private suspend fun text(address: String): String {
        val reply = get(address.toHttpUrl())
        if (reply.status != 200) throw IOException("HTTP ${reply.status}")
        return reply.body
    }

    companion object {
        const val OFFICES = "disaster/offices.tsv"
        private const val FEEDS = "https://www.data.jma.go.jp/developer/xml/feed/"
        /** Both hold about a week. */
        const val WARNINGS_FEED = FEEDS + "extra_l.xml"
        const val QUAKES_FEED = FEEDS + "eqvol_l.xml"
        const val FORECAST_FEED = FEEDS + "regular.xml"
        const val LONG_FORECAST_FEED = FEEDS + "regular_l.xml"
        const val VOLCANOES = "https://www.jma.go.jp/bosai/volcano/data/warning.json"
        const val VOLCANO_LIST = "disaster/volcanoes.tsv"
        private const val TREND = "VPCK70"
        private const val FILE = """https://www\.data\.jma\.go\.jp/developer/xml/data/(\d{14})_\d+_"""
        private val WARNING_FILE = Regex(FILE + """(VPWW(?:5[5-9]|6\d)|VPHW51|VPBS50)_(\d{6})\.xml""")
        private val QUAKE_FILE = Regex(FILE + """(VXSE5[13]|VTSE(?:4[12]|5[13])|VYSE(?:5[0-2]|60)|VXSE62)_\d{6}\.xml""")
        private val HAZARD_FILE = Regex(FILE + """(VPTW6\d|VPTA5\d|VXKO[5-8]\d|VPFT50)_(\d{6})\.xml""")
        private val TSUNAMI_WARNINGS = listOf("VTSE41", "VTSE42")
        private val TSUNAMI_REPORTS = listOf("VTSE51", "VTSE53")
        private val CODE = Regex("""_([A-Z]{4}\d\d)_""")
        private val OFFICE = Regex("""_[A-Z]{4}\d\d_(\d{6})""")
        private val LARGE = Regex("VPWP50|VPCK70|VPTA5\\d")
        private val LOCAL = Regex("VPWP50|VPFD[56]1|VPFW[56]0|VPHW51|VPBS50")
        private val USED = Regex("""VPWW(5[4-9]|6\d)|VXSE5[13]|VTSE(4[12]|5[13])|$LOCAL|$TREND|VFVO5[02-6]|VYSE(5[0-2]|60)|VXSE62|VPTW6\d|VPTA5\d|VXKO[5-8]\d|VPFT50""")
        private val OFFICIAL = listOf("jmx-meteorology", "jmx-seismology", "jmx-volcanology")
        private val FORECAST_OFFICES = mapOf("014030" to "014100", "460040" to "460100")
        private val FORECAST_FILE = Regex(FILE + """(VPWP50|VPFD[56]1|VPFW[56]0|VPCK70)_(\d{6})\.xml""")
        private val VOLCANO_FILE = Regex(FILE + """(VFVO5[2-6])_\d{6}\.xml""")
        private val ERUPTIONS = listOf("VFVO52", "VFVO56")
        /** The names of the files have UTC. */
        private val FILE_TIME = java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(java.time.ZoneOffset.UTC)
        private val BULLETIN_LASTS = Duration.ofHours(6)
        private val WEEK = Duration.ofDays(7)
        /** Kinds of reports in [FORECAST_FILE]. */
        private const val FORECASTS = 6
        private const val MAX_ERUPTIONS = 5
        private const val MAX_ASH = 6
        private const val MAX_LONG_SHAKING = 3
        private const val MAX_HAZARDS = 20
        private const val MAX_ALERTS = 60
        /** An alert comes at 17:00 of the day before at the earliest. */
        private val HEAT_LASTS = Duration.ofHours(31)
        /** A volcano this near concerns the user even if no city is named. */
        private const val VOLCANO_KM = 50.0
        private const val ASH_KM = 500.0
        private const val OLD_WARNINGS = "VPWW54"
        private const val MAX_UNNAMED = 500_000
        private const val MAX_OFFICES = 6
        private const val NEAR_KM = 120.0
        private const val AROUND_KM = 250.0
        /** Refills closer together than this wait. */
        val REFILL_GAP: Duration = Duration.ofMinutes(10)
    }
}
