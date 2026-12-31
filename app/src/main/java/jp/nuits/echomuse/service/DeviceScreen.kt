package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
import android.os.Environment
import android.os.StatFs
import jp.nuits.echomuse.ui.DevicePage
import jp.nuits.echomuse.ui.DevicePages
import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import org.json.JSONArray
import org.json.JSONObject
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** What the pages about the device are made from. Each graph is read only once. */
internal class DeviceData(private val resources: ResourceHistory, private val room: RoomHistory, private val until: Instant, val zone: ZoneId, /** The size in KB. */ val storage: Long) {
    /** Null until something is measured, less than a minute after the app has started. */
    val latest = resources.latest()
    val verdict = resources.verdict()
    private val trends = mutableMapOf<Int, ResourceHistory.Trend>()
    private val rooms = mutableMapOf<Int, RoomHistory.Trend>()

    fun trend(hours: Int) = trends.getOrPut(hours) { resources.trend(until, hours) }
    fun room(hours: Int) = rooms.getOrPut(hours) { room.trend(until, hours) }

    fun local(at: Long) = LocalDateTime.ofInstant(Instant.ofEpochSecond(at), zone).truncatedTo(ChronoUnit.MINUTES).toString()

    /** Whether something keeps growing, as Muse gets it, with memory in MB. */
    fun growth(): JSONObject {
        val result = JSONObject()
        val now = latest ?: return result
        val verdict = verdict ?: return result
        result.put("measured", local(now.at)).put("app_running_since", local(now.started)).put("growth", when {
            verdict.rising.isNotEmpty() -> "suspected"
            verdict.known -> "none"
            else -> "not_known_yet"
        })
        if (verdict.known) result.put("change_in_24_hours", JSONObject().apply { verdict.growth.forEach { (measure, value) -> put(KEYS.getValue(measure), Math.round(if (measure.memory) value / 1024 else value)) } })
        else if (verdict.wait > 0) result.put("known_in_minutes", (verdict.wait + 59) / 60)
        else result.put("reason", "In the last 24 hours, the device was not idle for long enough: calls and music do not count.")
        if (verdict.rising.isNotEmpty()) result.put("growing", JSONArray(verdict.rising.map(KEYS::getValue)))
        return result
    }

    private companion object {
        val KEYS = mapOf(
            ResourceHistory.Measure.MEMORY to "app_memory_mb", ResourceHistory.Measure.GRAPHICS to "graphics_memory_mb",
            ResourceHistory.Measure.THREADS to "threads", ResourceHistory.Measure.FILES to "open_files",
        )
    }
}

/** The status of the device: a summary that leads to all [pages], and the command of Muse for them. */
internal class DeviceScreen(
    private val resources: ResourceHistory,
    private val room: RoomHistory,
    /** Draws a page over a number of hours, or the summary without a page. */
    private val panel: (DevicePage?, DeviceData, Int) -> Drawable,
    private val pages: List<DevicePage> = DevicePages.ALL,
    private val clock: () -> Instant = Instant::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    /** The size of the storage that apps use, in KB. */
    private val storage: () -> Long = { StatFs(Environment.getDataDirectory().path).totalBytes / 1024 },
) : CardGroup {
    override val kinds = setOf(CardKind.DEVICE) + pages.map { it.card }

    private fun data(until: Instant = clock()) = DeviceData(resources, room, until, zone(), storage())

    override fun cards(wanted: Set<CardKind>): List<StandbyCard> {
        if (kinds.none { it in wanted }) return emptyList()
        val data = data()
        val summary = if (CardKind.DEVICE in wanted && data.latest != null) listOf(StandbyCard(CardKind.DEVICE) { panel(null, data, DAY) }) else emptyList()
        return summary + pages.filter { it.card in wanted && it.known(data) }.map { StandbyCard(it.card) { panel(it, data, DAY) } }
    }

    override fun has(view: String) = view.startsWith(VIEW)

    override suspend fun browse(view: String, show: (Drawable) -> Boolean) {
        val data = data()
        if (view == SUMMARY) {
            if (data.latest != null) show(panel(null, data, DAY))
            return
        }
        val name = view.removePrefix(VIEW)
        val page = pages.firstOrNull { it.id == name.substringBeforeLast('_') } ?: return
        val hours = name.substringAfterLast('_').toIntOrNull()?.takeIf { it in page.spans } ?: return
        show(panel(page, data, hours))
    }

    fun show(view: String, hours: Int, until: String, show: (Drawable) -> Boolean): JSONObject {
        val wanted = view.trim().lowercase().ifEmpty { "portal" }
        val page = pages.firstOrNull { it.id == wanted }
        if (page == null && wanted != "portal") throw CommandFailure("bad_params", "view must be one of portal, ${pages.joinToString { it.id }}")
        val now = clock()
        val end = try {
            until.trim().ifEmpty { null }?.let { LocalDateTime.parse(it).atZone(zone()).toInstant() }?.coerceAtMost(now) ?: now
        } catch (_: DateTimeException) {
            throw CommandFailure("bad_params", "until must be a local time such as \"2026-01-31T21:30\"")
        }
        val data = data(if (page == null) now else end)
        if (if (page == null) data.latest == null else !page.known(data)) return JSONObject().put("shown", false)
            .put("message", "Nothing is measured yet, because the app has only just started. Try again in a minute.")
        val length = if (page == null) DAY else hours.coerceIn(1, page.maxHours)
        return (page?.facts(data, length) ?: DevicePages.summary(data, pages)).put("shown", show(panel(page, data, length)))
    }

    fun command(allowed: () -> Unit, show: (Drawable) -> Boolean) = Command(
        COMMAND,
        "Show the status of this device (Echo の状態ポータル, Echo ポータル, also called 本体の状態, 本体ポータル) on its screen and return it: the memory (メモリ), the CPU, the threads and open files of the app, the free memory, storage and temperature of the device, and the light and noise around it. " +
            "Always call it when the user asks for example \"Echo ポータルを出して\", \"Echo の状態を見せて\", \"本体の状態は?\", \"メモリは増え続けてない?\", \"メモリリークしてない?\", \"Echo は熱くない?\" or \"is the memory growing?\", also in the middle of a call. " +
            "The name need not match exactly: show it also for the まとめ or 一覧 of the Echo or 本体. " +
            MEANING + " With \"not_known_yet\", say that it cannot be told yet and in how many hours it can, and never that there is no problem. " +
            "\"suspected\" is not certain either. Tell the user the result and what stands out in one to three short sentences, not the list.",
        optional = mapOf(
            "view" to Parameter(JsonType.STRING, "\"portal\" for everything (default), or the course over time of ${pages.joinToString { "\"${it.id}\" (${it.help})" }}"),
            "hours" to Parameter(JsonType.INTEGER, "Not for the portal: how many hours back from until, from 1 to ${pages.joinToString { "${it.maxHours} for ${it.id}" }}. $DAY if left out."),
            "until" to Parameter(JsonType.STRING, "Not for the portal: end of the time, in the local time of the device, such as \"2026-01-31T21:30\". Now if left out."),
        ),
    ) { args ->
        allowed()
        answerCommand(COMMAND) { show(args.optString("view"), args.optInt("hours", DAY), args.optString("until"), show) }
    }

    companion object {
        const val COMMAND = "echo_muse.device_status.show"
        /** The start of the names of the views, followed by the page and the hours. */
        const val VIEW = "device_"
        const val SUMMARY = VIEW + "portal"
        const val DAY = 24

        fun name(page: DevicePage, hours: Int = DAY) = "$VIEW${page.id}_$hours"

        const val MEANING = "growth tells whether something of the app Echo Muse grew all the time for 24 hours while the device was idle: \"suspected\", \"none\", or \"not_known_yet\". " +
            "app_memory_mb is the memory that only the app uses. app_cpu_percent is the share of all cores. null means not measured."
    }
}
