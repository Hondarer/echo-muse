package jp.nuits.echomuse.ui

import android.graphics.drawable.Drawable
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.CallCard
import jp.nuits.echomuse.service.CardKind
import jp.nuits.echomuse.service.DeviceData
import jp.nuits.echomuse.service.DeviceScreen
import jp.nuits.echomuse.service.ResourceHistory
import jp.nuits.echomuse.service.ResourceHistory.Measure
import jp.nuits.echomuse.service.ResourceHistory.Record
import jp.nuits.echomuse.service.RoomHistory
import jp.nuits.echomuse.service.RoomSensors
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/** All pages behind the summary of the device, in their order. A page that is added here gets its field there, its way back, and its place in the command of Muse. */
internal object DevicePages {
    val ALL = listOf(MemoryPage, CpuPage, ThreadsPage, SpacePage, RoomPage)

    /** What the summary shows, for Muse. */
    fun summary(data: DeviceData, pages: List<DevicePage>): JSONObject = data.growth().put("type", "device_status").put("view", "summary").put("meaning", DeviceScreen.MEANING)
        .put("now", JSONObject().apply { for (page in pages) page.now(data).forEach { (name, value) -> put(name, value ?: JSONObject.NULL) } })
}

/** One line of a graph. A step of [points] without a value is a gap. */
internal class Curve(val title: String, val color: Int, val from: Long, val until: Long, val step: Long, val points: List<Pair<Long, Double?>>,
    /** The upper end of the scale. If null, it comes from the highest value. */
    val top: Double? = null,
)

/** One value in a box. [marked] if it keeps growing. */
internal class Figure(val name: String, val value: String, val marked: Boolean = false)

/** What the summary has about a page. */
internal class Field(val title: String, val value: String, val note: String, val curve: Curve? = null, val marked: Boolean = false)

internal abstract class DevicePage(
    /** The name for Muse and for what leads here. */
    val id: String,
    /** For Muse, what it shows. */
    val help: String,
    /** Its turn on the standby screen, with its title. */
    val card: CardKind,
    val icon: Int,
    val maxHours: Int = ResourceHistory.MAX_HOURS,
    /** The hours that its buttons offer. */
    val spans: List<Int> = listOf(DeviceScreen.DAY, 7 * DeviceScreen.DAY, ResourceHistory.MAX_HOURS),
) {
    val title get() = card.title

    /** Whether there is something to show. */
    open fun known(data: DeviceData) = data.latest != null

    abstract fun field(data: DeviceData, w: DeviceWords): Field

    /** The present values for Muse. */
    abstract fun now(data: DeviceData): Map<String, Any?>

    abstract fun facts(data: DeviceData, hours: Int): JSONObject

    abstract fun draw(panel: DevicePanel, data: DeviceData, hours: Int): Drawable
}

/** A page of what [ResourceHistory] keeps: one or two charts above the present values. */
internal abstract class ResourcePage(
    id: String, help: String, card: CardKind, icon: Int,
    /** The names and values for Muse. */
    private val values: Map<String, (Record) -> Any?>,
) : DevicePage(id, help, card, icon) {
    /** Whose lowest values are drawn into the first chart. */
    open val lows: Measure? = null

    abstract fun curves(data: DeviceData, trend: ResourceHistory.Trend, w: DeviceWords): List<Curve>
    abstract fun figures(data: DeviceData, trend: ResourceHistory.Trend, w: DeviceWords): List<Figure>

    override fun now(data: DeviceData) = values.mapValues { (_, of) -> data.latest?.let(of) }

    override fun facts(data: DeviceData, hours: Int): JSONObject {
        val trend = data.trend(hours)
        return data.growth().put("type", "device_status").put("view", id).put("meaning", DeviceScreen.MEANING)
            .put("now", JSONObject().apply { now(data).forEach { (name, value) -> put(name, value ?: JSONObject.NULL) } })
            .put("from", data.local(trend.from)).put("until", data.local(trend.until)).put("step_minutes", trend.stepSeconds / 60)
            .put("app_starts", JSONArray(trend.starts.takeLast(MAX_STARTS).map(data::local)))
            .put("columns", JSONArray(listOf("start") + values.keys))
            .put("points", JSONArray(trend.points.map { p -> JSONArray(listOf(data.local(p.at)) + values.values.map { of -> of(p) ?: JSONObject.NULL }) }))
    }

    override fun draw(panel: DevicePanel, data: DeviceData, hours: Int) = panel.charts(this, data, hours)

    protected fun rising(data: DeviceData, vararg measures: Measure) = data.verdict?.rising.orEmpty().any { it in measures }

    protected fun ResourceHistory.Trend.curve(title: String, color: Int, top: Double? = null, of: (Record) -> Double?) =
        Curve(title, color, from, until, stepSeconds, points.map { it.at to of(it) }, top)

    private companion object {
        const val MAX_STARTS = 20
    }
}

private fun mb(kb: Long?) = kb?.let { it / 1024.0 }

internal object MemoryPage : ResourcePage(
    "memory", "memory of the app", CardKind.MEMORY, R.drawable.ic_memory,
    mapOf(
        "app_memory_mb" to { mb(it.own)?.roundToInt() }, "java_memory_mb" to { mb(it.java)?.roundToInt() },
        "native_memory_mb" to { mb(it.native)?.roundToInt() }, "graphics_memory_mb" to { mb(it.graphics)?.roundToInt() },
    ),
) {
    private const val COLOR = 0xFFC98500.toInt()
    override val lows = Measure.MEMORY

    override fun field(data: DeviceData, w: DeviceWords) = Field(
        w(title), w.mb(data.latest?.own), w.changed(data.verdict, Measure.MEMORY), curves(data, data.trend(DeviceScreen.DAY), w).single(), rising(data, Measure.MEMORY, Measure.GRAPHICS),
    )
    override fun curves(data: DeviceData, trend: ResourceHistory.Trend, w: DeviceWords) = listOf(trend.curve(w(R.string.resource_unit_memory, w(title)), COLOR) { mb(it.own) })
    override fun figures(data: DeviceData, trend: ResourceHistory.Trend, w: DeviceWords) = listOf(
        Figure(w(R.string.resource_java), w.mb(data.latest?.java)), Figure(w(R.string.resource_native), w.mb(data.latest?.native)),
        Figure(w(R.string.resource_drawing), w.mb(data.latest?.graphics), rising(data, Measure.GRAPHICS)),
    )
}

internal object CpuPage : ResourcePage(
    "cpu", "CPU of the app and temperature of the device", CardKind.CPU, R.drawable.ic_cpu,
    mapOf("app_cpu_percent" to { it.cpu?.roundToInt() }, "cpu_celsius" to { it.celsius?.roundToInt() }),
) {
    private const val COLOR = 0xFF3987E5.toInt()
    private val cores = Runtime.getRuntime().availableProcessors()

    override fun field(data: DeviceData, w: DeviceWords) = Field(
        w(R.string.resource_cpu_field), "${w.percent(data.latest?.cpu)} / ${w.celsius(data.latest?.celsius)}", w(R.string.resource_cores, cores), curves(data, data.trend(DeviceScreen.DAY), w).first(),
    )
    override fun curves(data: DeviceData, trend: ResourceHistory.Trend, w: DeviceWords) = listOf(
        trend.curve(w(R.string.resource_unit_cpu, w(R.string.resource_cpu)), COLOR) { it.cpu },
        trend.curve(w(R.string.resource_unit_celsius, w(R.string.resource_temperature)), 0xFFE0705A.toInt()) { it.celsius },
    )
    override fun figures(data: DeviceData, trend: ResourceHistory.Trend, w: DeviceWords) = listOf(
        Figure(w(R.string.resource_cpu), w.percent(data.latest?.cpu)), Figure(w(R.string.resource_cpu_mean), w.percent(trend.points.mapNotNull { it.cpu }.takeIf { it.isNotEmpty() }?.average())),
        Figure(w(R.string.resource_temperature), w.celsius(data.latest?.celsius)),
    )
}

internal object ThreadsPage : ResourcePage(
    "threads", "threads and open files of the app", CardKind.THREADS, R.drawable.ic_threads,
    mapOf("threads" to { it.threads }, "open_files" to { it.files }),
) {
    override fun field(data: DeviceData, w: DeviceWords): Field {
        val change = w.change(data.verdict, Measure.THREADS)?.let { a -> w.change(data.verdict, Measure.FILES)?.let { b -> w(R.string.resource_change, "$a / $b") } }
        return Field(
            w(R.string.resource_threads_files), "${w.count(data.latest?.threads)} / ${w.count(data.latest?.files)}", change ?: w(R.string.resource_too_few),
            marked = rising(data, Measure.THREADS, Measure.FILES),
        )
    }
    override fun curves(data: DeviceData, trend: ResourceHistory.Trend, w: DeviceWords) = listOf(
        trend.curve(w(R.string.resource_threads), 0xFFA78BFA.toInt()) { it.threads?.toDouble() }, trend.curve(w(R.string.resource_files), 0xFF3987E5.toInt()) { it.files?.toDouble() },
    )
    override fun figures(data: DeviceData, trend: ResourceHistory.Trend, w: DeviceWords) = listOf(
        Figure(w(R.string.resource_threads), w.count(data.latest?.threads), rising(data, Measure.THREADS)),
        Figure(w(R.string.resource_files), w.count(data.latest?.files), rising(data, Measure.FILES)),
    )
}

internal object SpacePage : ResourcePage(
    "device", "free memory and used storage of the device", CardKind.SPACE, R.drawable.ic_device,
    mapOf("free_memory_mb" to { mb(it.free)?.roundToInt() }, "free_storage_mb" to { mb(it.storage)?.roundToInt() }),
) {
    /** The size of the storage never changes, so only what is free has a record. */
    private fun used(data: DeviceData, free: Long?) = free?.let { 100.0 * (data.storage - it) / data.storage }?.takeIf { data.storage > 0 }

    override fun now(data: DeviceData) = super.now(data) + ("used_storage_percent" to used(data, data.latest?.storage)?.roundToInt())

    override fun field(data: DeviceData, w: DeviceWords) =
        Field(w(R.string.resource_space), "${w.mb(data.latest?.free)} / ${w.percent(used(data, data.latest?.storage))}", w(R.string.resource_storage_note, w.storage(data.latest?.storage)))
    override fun curves(data: DeviceData, trend: ResourceHistory.Trend, w: DeviceWords) = listOf(
        trend.curve(w(R.string.resource_unit_memory, w(R.string.resource_free_memory)), 0xFF2FB39A.toInt()) { mb(it.free) },
        trend.curve(w(R.string.resource_unit_cpu, w(R.string.resource_storage_used)), 0xFFA78BFA.toInt(), 100.0) { used(data, it.storage) },
    )
    override fun figures(data: DeviceData, trend: ResourceHistory.Trend, w: DeviceWords) = listOf(
        Figure(w(R.string.resource_free_memory), w.mb(data.latest?.free)), Figure(w(R.string.resource_storage_used_short), w.percent(used(data, data.latest?.storage))),
        Figure(w(R.string.resource_storage), w.storage(data.latest?.storage)),
    )
}

/** The light and the noise around the device. It has records of its own, and also takes a turn on the standby screen. */
internal object RoomPage : DevicePage(
    "room", "light and noise around the device", CardKind.ROOM, R.drawable.ic_room, RoomHistory.KEEP_HOURS, listOf(DeviceScreen.DAY),
) {
    override fun known(data: DeviceData) = data.room(DeviceScreen.DAY).points.isNotEmpty()

    override fun field(data: DeviceData, w: DeviceWords): Field {
        val trend = data.room(DeviceScreen.DAY)
        val last = trend.points.lastOrNull()
        val light = trend.points.map { p -> p.at to p.lux?.let(RoomSensors::level) }
        return Field(
            w(R.string.resource_room), "${w.count(last?.lux?.let { RoomSensors.level(it).roundToInt() })} / ${w.percent(last?.noisePercent)}", w(R.string.resource_room_note),
            Curve("", RoomChart.LIGHT, trend.from, trend.until, trend.stepSeconds, light),
        )
    }

    override fun now(data: DeviceData) = data.room(DeviceScreen.DAY).points.lastOrNull().let { mapOf("light_level" to it?.lux?.let { lux -> RoomSensors.level(lux).roundToInt() }, "noise_percent" to it?.noisePercent?.roundToInt()) }

    override fun facts(data: DeviceData, hours: Int) = CallCard.facts(data.room(hours), data.zone)

    override fun draw(panel: DevicePanel, data: DeviceData, hours: Int) = RoomChart(panel.context, data.zone).draw(data.room(hours))
}
