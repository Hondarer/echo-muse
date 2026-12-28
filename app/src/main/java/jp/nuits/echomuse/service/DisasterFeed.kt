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
    private val region: () -> Region?,
    private val receive: (DisasterEvent) -> Unit,
    /** The time of the last earthquake report that a refill has read. It outlives the app. */
    private val quakesRead: Mark,
    private val get: suspend (HttpUrl) -> WebText.Reply = WebText::get,
    private val lines: suspend (HttpUrl, (String) -> Unit) -> Unit = WebText::lines,
    private val clock: () -> Instant = Instant::now,
) {
    interface Mark { var value: String }

    private class Entry(val reported: Instant, val warnings: List<Warning>)

    private val reports by lazy { JmaReports(areas(), cities()) }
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

    /** Returns what the message was, or null for one that the device does not use. True means that a refill is needed. */
    suspend fun message(text: String): Pair<String, Boolean>? {
        val json = JSONObject(text)
        val channel = json.optString("channel")
        // Other channels have formats of their own. An early warning or news must not pass for an observed event.
        if (channel != "jmx-meteorology" && channel != "jmx-seismology") return null
        val report = ReportNode.ofJson(json.optJSONObject("message") ?: return null)
        val title = JmaReports.title(report)
        if (apply(report)) {
            if (channel == "jmx-meteorology") presentFormat = true
            return title to false
        }
        val home = region()?.let(::area) ?: return null
        return if (!presentFormat && home in JmaReports.oldWarningAreas(report)) title to true else null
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
        reports.quake(report, place ?: return false)?.let(receive) ?: return false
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
        val since = quakesRead.value
        for (file in files(QUAKES_FEED, QUAKE_FILE) { it.groupValues[1] > since }.distinctBy { it.value }.sortedBy { it.groupValues[1] }) {
            apply(ReportNode.ofXml(text(file.value)))
            quakesRead.value = file.groupValues[1]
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
        private val QUAKE_FILE = Regex(FILE + """VXSE53_\d{6}\.xml""")
        private const val MAX_OFFICES = 6
        private const val NEAR_KM = 120.0
        private const val AROUND_KM = 250.0
        /** Refills closer together than this wait. */
        val REFILL_GAP: Duration = Duration.ofMinutes(10)
    }
}
