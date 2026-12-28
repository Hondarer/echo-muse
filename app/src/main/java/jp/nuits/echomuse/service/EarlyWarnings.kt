package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.pow

/** The intensity that is expected in an area. [to] is null if there is no upper limit. */
data class ExpectedShaking(val from: Shaking, val to: Shaking?) {
    /** What decides whether to warn. */
    val strongest get() = maxOf(from, to ?: from)
}

/** One report of an earthquake early warning (緊急地震速報). Later reports on the same earthquake correct it. */
data class EarlyWarning(
    val id: String,
    val reported: Instant,
    val occurred: Instant?,
    val place: String,
    val latitude: Double?,
    val longitude: Double?,
    /** In the words of the source, such as "10km". */
    val depth: String,
    val magnitude: Double?,
    /** Of the whole country. */
    val strongest: Shaking?,
    /** By the code of the area. It lists only areas from intensity 4, and only if one of them is expected. */
    val areas: Map<String, ExpectedShaking>,
    val cancelled: Boolean = false,
    val sample: Boolean = false,
) {
    /**
     * How strong it may be at the place of the user, whose area is [home]. For less than 4 the source gives no areas. Then
     * this is the strongest shaking expected anywhere, if the place is near enough to feel it.
     */
    fun strength(home: String, region: Region): Shaking? {
        areas[home]?.let { return it.strongest }
        val far = MapAreas.distanceKm(latitude ?: return null, longitude ?: return null, region.latitude, region.longitude)
        val shaking = strongest?.coerceAtMost(Shaking.THREE) ?: return null
        return shaking.takeIf { far <= reachKm(it) } ?: Shaking.TWO.takeIf { it <= shaking && far <= reachKm(it) }
    }

    /** About how far an earthquake of this magnitude shakes with 2 or 3. Only a rough rule. */
    private fun reachKm(shaking: Shaking): Double =
        (100 * 2.0.pow((magnitude ?: 5.0) - 5)).coerceIn(30.0, 800.0) * if (shaking >= Shaking.THREE) 0.7 else 1.0

    companion object {
        /** Null if the message has another form, which can change without notice while the channel is experimental, or is a drill. */
        fun of(message: JSONObject): EarlyWarning? {
            val flags = message.optJSONObject("Flag")
            // Without the flags a drill could pass for a real warning.
            if (flags == null || !flags.has("is_training") || flags.optBoolean("is_training", true)) return null
            val source = message.optJSONObject("Hypocenter")
            val position = source?.optJSONArray("Coordinate")
            val areas = message.optJSONArray("Forecast") ?: JSONArray()
            return EarlyWarning(
                id = message.optString("EventID").ifEmpty { return null },
                reported = time(message.optString("ReportDateTime")) ?: return null,
                occurred = time(message.optString("OriginDateTime")),
                place = source?.optString("Name").orEmpty(),
                longitude = position?.optDouble(0)?.takeIf { it.isFinite() },
                latitude = position?.optDouble(1)?.takeIf { it.isFinite() },
                depth = source?.optString("Depth").orEmpty(),
                magnitude = message.optString("Magnitude").toDoubleOrNull()?.takeIf { it.isFinite() },
                strongest = shaking(message.optString("Intensity")),
                areas = (0 until areas.length()).mapNotNull(areas::optJSONObject).mapNotNull { area ->
                    val expected = area.optJSONObject("Intensity") ?: return@mapNotNull null
                    val to = shaking(expected.optString("To"))
                    val from = shaking(expected.optString("From")) ?: to ?: return@mapNotNull null
                    area.optString("Code") to ExpectedShaking(from, to)
                }.toMap(),
                cancelled = flags.optBoolean("is_cancel"),
            )
        }

        private fun shaking(text: String) = Shaking.entries.firstOrNull { it.english == text }

        private fun time(text: String): Instant? = runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
    }
}

/** What the screen shows of a warning. The waves spread from [x] and [y] on the picture. */
class EarlyWarningScreen(val warning: EarlyWarning, val picture: Drawable, val x: Float, val y: Float, val pixelsPerKm: Float)

/**
 * Covers the screen and sounds an alarm at once, also at night. It is the only one that interrupts a call. Unlike the other reports, these are neither
 * stored nor explained by Muse, because they are worth something only for seconds.
 */
internal class EarlyWarnings(
    private val state: MutableStateFlow<EchoMuseUiState>,
    private val region: () -> Region?,
    private val areas: () -> MapAreas,
    private val draw: (EarlyWarning, Region, home: String) -> EarlyWarningScreen,
    private val actions: Actions,
    private val clock: () -> Instant = Instant::now,
    private val timing: Timing = Timing(),
) {
    interface Actions {
        fun wakeScreen()
        fun alarm()
    }

    class Timing(val shownMs: Long = 60_000L, val cancelledMs: Long = 10_000L)

    private var last: EarlyWarning? = null
    /** The strength that the alarm has sounded for, by earthquake. */
    private val alarmed = mutableMapOf<String, Shaking>()
    private var home: Pair<Region, String>? = null

    private fun home(region: Region): String = home?.takeIf { it.first == region }?.second
        ?: areas().at(region.latitude, region.longitude).code.also { home = region to it }

    /** Reads what takes time before the first warning comes. */
    @Synchronized
    fun prepare() {
        region()?.let(::home)
    }

    @Synchronized
    fun receive(warning: EarlyWarning) {
        val now = clock()
        if (Duration.between(warning.reported, now) > FRESH) return record("late")
        // The two kinds of warnings count their reports apart, so only the time tells which one is newer.
        if (last?.let { it.id == warning.id && (it.reported > warning.reported || it.cancelled) } == true) return
        val place = region() ?: return record("no_region")
        last = warning
        val shown = state.value.earlyWarning?.warning?.id == warning.id
        if (warning.cancelled) {
            if (shown) show(warning, place)
            return record(if (shown) "cancelled" else "skipped")
        }
        val strength = warning.strength(home(place), place)
        val before = alarmed[warning.id]
        // It sounds again only when it becomes dangerous.
        val alarm = strength != null && strength >= state.value.earlyWarningFrom &&
            (before == null || strength > before && strength >= Shaking.FIVE_LOW)
        if (alarm) {
            if (alarmed.size >= MAX_KEPT) alarmed.clear()
            alarmed[warning.id] = requireNotNull(strength)
            // Before the picture, which takes a moment to draw.
            if (state.value.earlyWarningSound) actions.alarm()
            actions.wakeScreen()
        }
        if (alarm || shown) show(warning, place)
        record(if (alarm) "shown" else if (shown) "updated" else "skipped")
    }

    private fun show(warning: EarlyWarning, region: Region) {
        val screen = draw(warning, region, home(region))
        state.update { it.copy(earlyWarning = screen) }
    }

    /** Made up around the region of the user. */
    fun sample(region: Region, place: String) {
        val now = clock()
        val latitude = region.latitude - 0.3
        val longitude = region.longitude + 1.1
        val far = MapAreas.distanceKm(latitude, longitude, region.latitude, region.longitude)
        receive(EarlyWarning(
            "sample-${now.toEpochMilli()}", now, now.minusSeconds(8), place, latitude, longitude, "40km", 6.4, Shaking.FIVE_HIGH,
            areas().all.mapNotNull { area ->
                val km = MapAreas.distanceKm(latitude, longitude, area.middle.first, area.middle.second)
                val shaking = if (area.code == home(region) || km < far) Shaking.FIVE_LOW else if (km < far * 1.8) Shaking.FOUR else return@mapNotNull null
                area.code to ExpectedShaking(shaking, shaking)
            }.toMap(),
            sample = true,
        ))
    }

    fun dismiss() = state.update { it.copy(earlyWarning = null) }

    /** Takes old warnings off the screen. Runs until cancelled. */
    suspend fun run() = state.map { it.earlyWarning }.distinctUntilChanged().collectLatest { screen ->
        if (screen == null) return@collectLatest
        delay(if (screen.warning.cancelled) timing.cancelledMs else timing.shownMs)
        state.update { if (it.earlyWarning === screen) it.copy(earlyWarning = null) else it }
    }

    private fun record(result: String) = CallDiagnostics.record(OPERATION, result)

    companion object {
        const val OPERATION = "disaster.early"
        /** The least shaking to warn of that the user can choose. */
        val CHOICES = listOf(Shaking.TWO, Shaking.THREE, Shaking.FOUR, Shaking.FIVE_LOW, Shaking.FIVE_HIGH, Shaking.SIX_LOW)
        val DEFAULT = Shaking.FOUR
        /** After this the shaking is over. */
        private val FRESH = Duration.ofMinutes(1)
        private const val MAX_KEPT = 50
    }
}
