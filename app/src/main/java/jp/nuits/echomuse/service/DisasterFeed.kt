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
    /** AXIS sends the present format. If it does not, each old report tells when to look at the feeds. */
    @Volatile private var presentFormat = false

    /** What a message was. If [refill] is set, the feeds have something that the message lacks. */
    data class Received(val kind: String, val used: Boolean = false, val refill: Boolean = false)

    suspend fun message(text: String): Received {
        // Some reports have megabytes. Reading them only to drop them would take most of the memory of the device.
        val code = code(text)
        if (if (code == null) text.length > MAX_UNNAMED else !USED.matches(code) || code == OLD_WARNINGS && presentFormat) return Received(code ?: "large")
        val json = JSONObject(text)
        val channel = json.optString("channel")
        if (channel == "eew") {
            val warning = json.optJSONObject("message")?.let(EarlyWarning::of) ?: return Received(channel)
            // Without the lock, because it cannot wait.
            warn(warning)
            return Received(channel, used = true)
        }
        // Other channels have formats of their own. An early warning or news must not pass for an observed event.
        if (channel != "jmx-meteorology" && channel != "jmx-seismology") return Received(channel.take(40).ifEmpty { "other" })
        val report = ReportNode.ofJson(json.optJSONObject("message") ?: return Received(channel))
        val title = JmaReports.title(report)
        if (apply(report)) {
            if (channel == "jmx-meteorology") presentFormat = true
            return Received(title, used = true)
        }
        val home = region()?.let(::area)
        val refill = !presentFormat && home != null && home in JmaReports.oldWarningAreas(report)
        return Received(title, used = refill, refill = refill)
    }

    /** The kind of a report of the agency, such as VXSE53. AXIS puts it into the name of the report. */
    private fun code(text: String): String? {
        val name = text.lastIndexOf("\"uuid_\"")
        return if (name < 0) null else CODE.find(text.substring(name, minOf(text.length, name + 80)))?.groupValues?.get(1)
    }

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
        reports.withdrawal(report)?.let(withdraw)
            ?: (reports.quake(report, place) ?: reports.earlyQuake(report, place) ?: reports.tsunami(report, place))?.let(receive)
            ?: return false
        true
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
        // The rest is tried all the same if this fails.
        val failure = try {
            refillQuakes(place)
            null
        } catch (e: IOException) {
            e
        }
        refillWarnings(place)
        failure?.let { throw it }
    }

    private suspend fun refillWarnings(place: Region) {
        val home = area(place)
        var complete = false
        try {
            val officeOf = offices().filter { it.isNotBlank() }.associate { it.substringBefore('\t') to it.substringAfter('\t') }
            val near = near(place, NEAR_KM).mapNotNull(officeOf::get).distinct().take(MAX_OFFICES)
            // The last report on each kind of danger from each office.
            files(WARNINGS_FEED, WARNING_FILE) { it.groupValues[3] in near }
                .groupBy { it.groupValues[2] to it.groupValues[3] }.values.map { files -> files.maxBy { it.groupValues[1] }.value }
                .forEach { apply(ReportNode.ofXml(text(it))) }
            complete = true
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
    }

    /** The files that a feed lists. It has several megabytes and one address in a line. */
    private suspend fun files(feed: String, form: Regex, wanted: (MatchResult) -> Boolean): List<MatchResult> {
        val found = mutableListOf<MatchResult>()
        lines(feed.toHttpUrl()) { line -> if ("<id>" in line) form.find(line)?.takeIf(wanted)?.let(found::add) }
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
        private const val FILE = """https://www\.data\.jma\.go\.jp/developer/xml/data/(\d{14})_\d+_"""
        private val WARNING_FILE = Regex(FILE + """(VPWW(?:5[5-9]|6\d))_(\d{6})\.xml""")
        private val QUAKE_FILE = Regex(FILE + """(VXSE5[13]|VTSE(?:4[12]|5[13]))_\d{6}\.xml""")
        private val TSUNAMI_WARNINGS = listOf("VTSE41", "VTSE42")
        private val TSUNAMI_REPORTS = listOf("VTSE51", "VTSE53")
        private val CODE = Regex("""_([A-Z]{4}\d\d)_""")
        private val USED = Regex("""VPWW(5[4-9]|6\d)|VXSE5[13]|VTSE(4[12]|5[13])""")
        private const val OLD_WARNINGS = "VPWW54"
        private const val MAX_UNNAMED = 500_000
        private const val MAX_OFFICES = 6
        private const val NEAR_KM = 120.0
        private const val AROUND_KM = 250.0
        /** Refills closer together than this wait. */
        val REFILL_GAP: Duration = Duration.ofMinutes(10)
    }
}
