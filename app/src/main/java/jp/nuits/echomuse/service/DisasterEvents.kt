package jp.nuits.echomuse.service

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The Japanese seismic intensity scale. [code] sorts by strength and is what the store keeps. */
enum class Shaking(val code: Int, val japanese: String, val english: String) {
    ONE(10, "1", "1"),
    TWO(20, "2", "2"),
    THREE(30, "3", "3"),
    FOUR(40, "4", "4"),
    FIVE_LOW(45, "5弱", "5-"),
    FIVE_HIGH(50, "5強", "5+"),
    SIX_LOW(55, "6弱", "6-"),
    SIX_HIGH(60, "6強", "6+"),
    SEVEN(70, "7", "7");

    fun label(inJapanese: Boolean) = if (inJapanese) japanese else english

    companion object {
        fun of(code: Int): Shaking? = entries.firstOrNull { it.code == code }
    }
}

/** News about a disaster. An event is one report. A later report on the same [subject] takes its place. */
sealed interface DisasterEvent {
    /** The same for the same report, whichever source and however often it arrives. */
    val key: String
    val subject: String
    val reported: Instant
    /** Made up for a test. It must never pass for a real disaster. */
    val sample: Boolean

    fun toJson(): JSONObject
}

/** One warning or advisory. [level] is 2 for an advisory, 3 warning, 4 danger warning and 5 emergency warning. */
data class Warning(val name: String, val level: Int) {
    /** What it warns of. The official name changes with the level, for example from レベル３高潮警報 to レベル４高潮危険警報. */
    val danger get() = name.replace(LEVELS, "")

    private companion object {
        val LEVELS = Regex("^レベル.|(特別警報|危険警報|警報|注意報)$")
    }
}

/** All that is in force in the region of the user. An empty list means that everything was lifted. */
data class RegionWarnings(
    /** The place these warnings are for, by the code of its area on the map. */
    val area: String,
    override val reported: Instant,
    val warnings: List<Warning>,
    /** When to be careful, in words. */
    val period: String = "",
    /** Highest level in each area around, by area code. */
    val around: Map<String, Int> = emptyMap(),
    override val sample: Boolean = false,
) : DisasterEvent {
    override val subject get() = "warnings:$area"
    override val key get() = "$subject:${reported.toEpochMilli()}:${warnings.sortedBy { it.name }.hashCode()}"
    val level get() = warnings.maxOfOrNull { it.level } ?: 0

    override fun toJson(): JSONObject = JSONObject()
        .put("area", area).put("reported", reported.toEpochMilli()).put("period", period).put("sample", sample)
        .put("warnings", JSONArray(warnings.map { JSONObject().put("name", it.name).put("level", it.level) }))
        .put("around", JSONObject(around))

    companion object {
        fun fromJson(json: JSONObject) = RegionWarnings(
            json.getString("area"), Instant.ofEpochMilli(json.getLong("reported")),
            json.getJSONArray("warnings").objects().map { Warning(it.getString("name"), it.getInt("level")) },
            json.optString("period"),
            json.getJSONObject("around").let { around -> around.keys().asSequence().associateWith(around::getInt) },
            json.optBoolean("sample"),
        )
    }
}

data class ShakenPlace(val name: String, val latitude: Double, val longitude: Double, val shaking: Shaking)

data class Quake(
    val id: String,
    val occurred: Instant,
    override val reported: Instant,
    val place: String,
    val latitude: Double,
    val longitude: Double,
    /** Null when not known. */
    val magnitude: Double?,
    val depthKm: Int?,
    val strongest: Shaking,
    /** In the region of the user. Null when it was not felt there. */
    val home: Shaking?,
    val places: List<ShakenPlace> = emptyList(),
    /** What the source says about a tsunami, in words. */
    val tsunami: String = "",
    override val sample: Boolean = false,
) : DisasterEvent {
    override val subject get() = "quake:$id"
    override val key get() = "$subject:${reported.toEpochMilli()}"

    override fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("occurred", occurred.toEpochMilli()).put("reported", reported.toEpochMilli())
        .put("place", place).put("latitude", latitude).put("longitude", longitude)
        .put("magnitude", magnitude).put("depth", depthKm)
        .put("strongest", strongest.code).put("home", home?.code).put("tsunami", tsunami).put("sample", sample)
        .put("places", JSONArray(places.map {
            JSONObject().put("name", it.name).put("latitude", it.latitude).put("longitude", it.longitude).put("shaking", it.shaking.code)
        }))

    companion object {
        fun fromJson(json: JSONObject) = Quake(
            json.getString("id"), Instant.ofEpochMilli(json.getLong("occurred")), Instant.ofEpochMilli(json.getLong("reported")),
            json.getString("place"), json.getDouble("latitude"), json.getDouble("longitude"),
            if (json.has("magnitude")) json.getDouble("magnitude") else null,
            if (json.has("depth")) json.getInt("depth") else null,
            requireNotNull(Shaking.of(json.getInt("strongest"))), Shaking.of(json.optInt("home")),
            json.getJSONArray("places").objects().mapNotNull { place ->
                Shaking.of(place.getInt("shaking"))?.let {
                    ShakenPlace(place.getString("name"), place.getDouble("latitude"), place.getDouble("longitude"), it)
                }
            },
            json.optString("tsunami"), json.optBoolean("sample"),
        )
    }
}

private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)

/** What the device does when a report arrives. */
internal enum class DisasterReaction { NONE, SCREEN, ANNOUNCE }

internal object DisasterRules {
    /** A report older than this comes from filling a gap, for example after a power cut. */
    const val FRESH_MS = 10 * 60_000L

    /** Important enough to disturb the user in night mode and in a call. */
    fun severe(event: DisasterEvent) = when (event) {
        is RegionWarnings -> event.level >= 4
        is Quake -> (event.home?.code ?: 0) >= Shaking.FIVE_LOW.code
    }

    /**
     * [previous] is the last report on the same subject. Something that was already announced opens the screen
     * again only when it has become worse. Old quakes stay silent, but warnings that are still in force do not.
     */
    fun react(event: DisasterEvent, previous: DisasterEvent?, now: Instant, night: Boolean): DisasterReaction {
        val open = when (event) {
            is RegionWarnings -> {
                val before = (previous as? RegionWarnings)?.warnings.orEmpty().groupBy({ it.danger }, { it.level }).mapValues { it.value.max() }
                event.warnings.any { it.level >= 3 && it.level > (before[it.danger] ?: 0) }
            }
            is Quake -> {
                val before = (previous as? Quake)?.home?.code ?: 0
                val home = event.home?.code ?: 0
                now.toEpochMilli() - event.reported.toEpochMilli() < FRESH_MS && home >= Shaking.THREE.code && home > before
            }
        }
        return when {
            !open -> DisasterReaction.NONE
            night && !severe(event) -> DisasterReaction.SCREEN
            else -> DisasterReaction.ANNOUNCE
        }
    }
}

/** The facts for Muse, which puts them into words. */
internal object DisasterFacts {
    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private val JAPAN = ZoneId.of("Asia/Tokyo")

    fun time(at: Instant): String = TIME.format(at.atZone(JAPAN))

    fun of(event: DisasterEvent, region: Region, japanese: Boolean): JSONObject = when (event) {
        is RegionWarnings -> JSONObject().put("type", "weather_warnings").put("region", region.fullName(japanese))
            .put("in_force", JSONArray(event.warnings.sortedByDescending { it.level }.map { it.name }))
            .put("careful_period", event.period.ifEmpty { null })
        is Quake -> JSONObject().put("type", "earthquake").put("occurred", time(event.occurred))
            .put("epicenter", event.place).put("magnitude", event.magnitude).put("depth_km", event.depthKm)
            .put("max_intensity", event.strongest.label(japanese))
            .put("region", region.fullName(japanese))
            .put("intensity_in_region", event.home?.label(japanese) ?: "not felt")
            .put("tsunami", event.tsunami.ifEmpty { null })
    }.put("reported", time(event.reported)).apply { if (event.sample) put("sample", SAMPLE) }

    const val SAMPLE = "Made-up data for a test. Say first that this is a sample and not a real disaster."
}
