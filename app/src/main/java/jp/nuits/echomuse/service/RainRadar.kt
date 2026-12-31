package jp.nuits.echomuse.service

import android.graphics.BitmapFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

/** The steps of the rain radar of the weather agency, from [from] mm/h, with its colors. */
internal enum class RainLevel(val from: Int, val color: Int) {
    TRACE(0, 0xFFF2F2FF.toInt()), WEAK(1, 0xFFA0D2FF.toInt()), LIGHT(5, 0xFF218CFF.toInt()), MODERATE(10, 0xFF0041FF.toInt()),
    STRONG(20, 0xFFFAF500.toInt()), HEAVY(30, 0xFFFF9900.toInt()), VERY_HEAVY(50, 0xFFFF2800.toInt()), EXTREME(80, 0xFFB40068.toInt());

    val range: String get() = entries.getOrNull(ordinal + 1)?.let { "$from-${it.from}" } ?: "$from+"

    /** What a pixel of this color counts as, in mm/h: the middle of the step. */
    val typical: Double get() = entries.getOrNull(ordinal + 1)?.let { (from + it.from) / 2.0 } ?: from.toDouble()

    companion object {
        /** Less than this is dry, such as a single pixel with the weakest rain. */
        private const val DRY = 0.1

        /** Null if it is dry. */
        fun of(mmPerHour: Double): RainLevel? = if (mmPerHour < DRY) null else entries.last { it.from <= mmPerHour }

        /** Null for a pixel without rain. */
        fun of(pixel: Int): RainLevel? {
            if (pixel ushr 24 < 128) return null
            // The device is slow, and a wet day has more than a million pixels. All of them have one of these colors.
            for (level in entries) if (level.color == pixel) return level
            return entries.minBy { level -> far(pixel, level.color, 16) + far(pixel, level.color, 8) + far(pixel, level.color, 0) }
        }

        private fun far(a: Int, b: Int, shift: Int) = ((a shr shift and 0xFF) - (b shr shift and 0xFF)).let { it * it }
    }
}

/** Positions in the picture of the whole world that the tiles are cut from (Web Mercator). */
internal object RainTiles {
    /** The agency has only 4, 6, 8 and 10. For others, the server answers with empty tiles, which look like a day without rain. */
    const val ZOOM = 8
    const val SIZE = 256
    private const val WORLD = SIZE shl ZOOM

    fun x(longitude: Double): Double = (longitude + 180) / 360 * WORLD
    fun y(latitude: Double): Double = (1 - asinh(tan(Math.toRadians(latitude))) / PI) / 2 * WORLD
    fun longitude(x: Double): Double = x / WORLD * 360 - 180
    fun latitude(y: Double): Double = Math.toDegrees(atan(sinh(PI * (1 - 2 * y / WORLD))))
}

/**
 * The rain at one time. The tiles have one byte for each pixel: 0 without rain, otherwise the place in [RainLevel] plus 1.
 * They cover the [whole] map or only the place of the user.
 */
internal class RainFrame(val minutes: Int, val at: Instant, tiles: Map<Pair<Int, Int>, ByteArray>, val whole: Boolean = true) {
    // The map asks for each of its points, so finding a tile must not create objects.
    private val left = tiles.keys.minOfOrNull { it.first } ?: 0
    private val top = tiles.keys.minOfOrNull { it.second } ?: 0
    private val columns = (tiles.keys.maxOfOrNull { it.first } ?: -1) - left + 1
    private val rows = (tiles.keys.maxOfOrNull { it.second } ?: -1) - top + 1
    private val grid = Array(columns * rows) { tiles[left + it % columns to top + it / columns] }

    fun at(x: Int, y: Int): RainLevel? {
        val column = Math.floorDiv(x, RainTiles.SIZE) - left
        val row = Math.floorDiv(y, RainTiles.SIZE) - top
        if (column !in 0 until columns || row !in 0 until rows) return null
        val tile = grid[row * columns + column] ?: return null
        val level = tile[Math.floorMod(y, RainTiles.SIZE) * RainTiles.SIZE + Math.floorMod(x, RainTiles.SIZE)].toInt()
        return if (level > 0) RainLevel.entries[level - 1] else null
    }

    /**
     * The rain at a place, as the average of the pixels within about 1 km. A single pixel can be wrong,
     * the forecast is not that exact, and the place is only the middle of the city.
     */
    fun near(latitude: Double, longitude: Double): RainLevel? {
        val x = floor(RainTiles.x(longitude)).toInt()
        val y = floor(RainTiles.y(latitude)).toInt()
        return RainLevel.of(AROUND.map { (dx, dy) -> at(x + dx, y + dy)?.typical ?: 0.0 }.average())
    }

    private companion object {
        /** A pixel has about 0.5 km in Japan. */
        val AROUND = (-2..2).flatMap { dy -> (-2..2).map { it to dy } }.filter { (dx, dy) -> dx * dx + dy * dy <= 4 }
    }
}

/**
 * The rain around [region] now and in the next hour. At first only the frames of [RainRadar.MAPS] cover the whole map.
 * Without [maps] not even these do, so that only [home] can be used.
 */
internal class Rain(val region: Region, val frames: List<RainFrame>, val sample: Boolean = false, val maps: Boolean = true) {
    val time: Instant get() = frames.first().at
    val home: List<RainLevel?> = frames.map { it.near(region.latitude, region.longitude) }

    /** The map of that time, or the nearest one that has been read. */
    fun map(minutes: Int): RainFrame = frames.filter { it.whole }.ifEmpty { frames }.minBy { kotlin.math.abs(it.minutes - minutes) }

    /** The time without a map that [minutes] stands for, or null if there is nothing left to read. */
    fun lacks(minutes: Int): RainFrame? = frames.firstOrNull { it.minutes == minutes && !it.whole }

    /** The same with [frame] in the place of the one of its time. */
    fun with(frame: RainFrame) = Rain(region, frames.map { if (it.minutes == frame.minutes) frame else it }, sample, maps)

    /** When it begins to rain. Null if it rains already or stays dry. */
    val begins: RainFrame? = if (home[0] != null) null else frames.getOrNull(home.indexOfFirst { it != null })

    /** From when it is dry for the rest of the hour. Null if it does not rain now, or still does or does again at the end. */
    val ends: RainFrame? = if (home[0] == null) null else frames.getOrNull(home.indexOfLast { it != null } + 1)

    /** The distance and direction of the nearest rain on the map that is at least as strong as [from]. Null if there is none. */
    fun nearest(minutes: Int, from: RainLevel = RainLevel.WEAK): Pair<Double, String>? {
        val frame = map(minutes)
        val left = RainTiles.x(region.longitude - RainRadar.WIDTH / 2).toInt()
        val right = RainTiles.x(region.longitude + RainRadar.WIDTH / 2).toInt()
        val top = RainTiles.y(region.latitude + RainRadar.HEIGHT / 2).toInt()
        val bottom = RainTiles.y(region.latitude - RainRadar.HEIGHT / 2).toInt()
        val x = RainTiles.x(region.longitude)
        val y = RainTiles.y(region.latitude)
        var found: Pair<Double, Double>? = null
        for (py in top..bottom) for (px in left..right) {
            if ((frame.at(px, py) ?: continue) < from) continue
            val step = px + .5 - x to py + .5 - y
            if (found == null || hypot(step.first, step.second) < hypot(found.first, found.second)) found = step
        }
        val (dx, dy) = found ?: return null
        val km = MapAreas.distanceKm(region.latitude, region.longitude, RainTiles.latitude(y + dy), RainTiles.longitude(x + dx))
        return km to DIRECTIONS[Math.floorMod(Math.round(Math.toDegrees(kotlin.math.atan2(dx, -dy)) / 45).toInt(), 8)]
    }

    /** Without the steps that are over at [now]. Null if nothing is left. The map of the observation goes with its step. */
    fun from(now: Instant): Rain? = frames.filter { it.at.plusSeconds(RainRadar.STEP * 30L) > now }
        .let { left -> if (left.size == frames.size) this else if (left.isEmpty()) null else Rain(region, left, sample, maps = false) }

    val wet: Boolean get() = home.any { it != null }

    /** For Muse. */
    fun facts(): JSONObject {
        fun level(level: RainLevel?): Any = level?.range ?: 0
        val nearest = if (maps) nearest(0) else null
        return JSONObject().put("observed", DisasterFacts.time(time)).put("mm_per_hour_now", level(home[0]))
            .put("next_hour", JSONArray(frames.drop(1).mapIndexed { i, frame -> JSONObject().put("time", DisasterFacts.time(frame.at)).put("mm_per_hour", level(home[i + 1])) }))
            .put("nearest_rain_of_1_mm_per_hour", if (!maps) null else if (nearest == null) "none on the map" else JSONObject().put("km", Math.round(nearest.first)).put("direction", nearest.second))
            .put("sample", if (sample) "Made-up data for a test. Say so." else null)
    }

    private companion object {
        val DIRECTIONS = listOf("north", "northeast", "east", "southeast", "south", "southwest", "west", "northwest")
    }
}

/** Where the panels get the rain from. */
internal interface RainSource {
    /** What has been read in the last minutes, or null. It can lack the maps. */
    fun held(region: Region): Rain?
    /** Null if there is nothing that is new enough. Without [maps], only the rain at the place of the user is read. */
    suspend fun load(region: Region, maps: Boolean = true): Rain?
    /** With the maps and that of [minutes], which can be missing if it could not be read. */
    suspend fun load(region: Region, minutes: Int): Rain? = load(region)
}

/**
 * Reads the rain radar (雨雲の動き, 高解像度降水ナウキャスト) of the weather agency when somebody asks for it, or for the standby cards.
 * This address is not a documented interface, so [RainWatch] keeps the latter to a few files.
 */
internal class RainRadar(
    private val get: suspend (HttpUrl) -> ByteArray = WebText::bytes,
    private val pixels: (ByteArray) -> IntArray? = ::decode,
    private val clock: () -> Instant = Instant::now,
) : RainSource {
    private class Loaded(val rain: Rain, val at: Instant)

    private val lock = Mutex()
    @Volatile private var last: Loaded? = null

    override fun held(region: Region): Rain? = last?.takeIf { it.rain.region == region && Duration.between(it.at, clock()) < KEPT }?.rain

    /** The same data serve for a few minutes. */
    override suspend fun load(region: Region, maps: Boolean): Rain? = lock.withLock {
        held(region)?.takeIf { it.maps || !maps }?.let { return it }
        val fresh = try {
            withTimeoutOrNull(TIMEOUT_MS) { download(region, maps) }
        } catch (_: IOException) {
            null
        } catch (_: JSONException) {
            null
        }
        CallDiagnostics.record(OPERATION, if (fresh == null) "download_failed" else "received")
        if (fresh == null) return last?.rain?.takeIf { it.region == region && (it.maps || !maps) && Duration.between(it.time, clock()) < OLD }
        last = Loaded(fresh, clock())
        fresh
    }

    /** Most users never ask for the times between [MAPS], so these are read one by one. */
    override suspend fun load(region: Region, minutes: Int): Rain? {
        val rain = load(region) ?: return null
        if (rain.lacks(minutes) == null) return rain
        return lock.withLock {
            val held = last?.takeIf { it.rain.region == region && it.rain.maps } ?: return rain
            // Another touch can have read it meanwhile.
            val frame = held.rain.lacks(minutes) ?: return held.rain
            val tiles = try {
                withTimeoutOrNull(TIMEOUT_MS) { coroutineScope { tiles(STAMP.format(held.rain.time.atOffset(ZoneOffset.UTC)), STAMP.format(frame.at.atOffset(ZoneOffset.UTC)), around(region)).awaitAll().toMap() } }
            } catch (_: IOException) {
                null
            }
            if (tiles == null) CallDiagnostics.record(OPERATION, "download_failed")
            if (tiles == null) return held.rain
            held.rain.with(RainFrame(minutes, frame.at, tiles)).also { last = Loaded(it, held.at) }
        }
    }

    /** The tiles of the whole map. */
    private fun around(region: Region): List<Pair<Int, Int>> {
        val (left, top) = tile(region.latitude + HEIGHT / 2, region.longitude - WIDTH / 2)
        val (right, bottom) = tile(region.latitude - HEIGHT / 2, region.longitude + WIDTH / 2)
        return (left..right).flatMap { x -> (top..bottom).map { x to it } }
    }

    private fun CoroutineScope.tiles(base: String, valid: String, places: List<Pair<Int, Int>>) = places.map { (x, y) ->
        async { (x to y) to levels(get("$PLACE/$base/none/$valid/surf/hrpns/${RainTiles.ZOOM}/$x/$y.png".toHttpUrl())) }
    }

    private suspend fun download(region: Region, maps: Boolean): Rain = coroutineScope {
        // The forecast names the observation that it begins with, so both belong together.
        val list = JSONArray(get(TIMES).decodeToString())
        val times = (0 until list.length()).map { list.getJSONObject(it) }
        val base = times.maxOfOrNull { it.getString("basetime") } ?: throw IOException("No times")
        val start = LocalDateTime.parse(base, STAMP)
        val offered = times.filter { it.getString("basetime") == base }.map { it.getString("validtime") }.toSet() + base
        val home = tile(region.latitude, region.longitude)
        val all = around(region)
        val frames = STEPS.map { it to STAMP.format(start.plusMinutes(it.toLong())) }.filter { it.second in offered }.map { (minutes, valid) ->
            minutes to tiles(base, valid, if (maps && minutes in MAPS) all else listOf(home))
        }
        Rain(region, frames.map { (minutes, tiles) -> RainFrame(minutes, start.plusMinutes(minutes.toLong()).toInstant(ZoneOffset.UTC), tiles.awaitAll().toMap(), whole = maps && minutes in MAPS) }, maps = maps)
    }

    private fun levels(png: ByteArray): ByteArray {
        val pixels = pixels(png)?.takeIf { it.size == RainTiles.SIZE * RainTiles.SIZE } ?: throw IOException("Not a tile")
        return ByteArray(pixels.size) { i -> ((RainLevel.of(pixels[i])?.ordinal ?: -1) + 1).toByte() }
    }

    companion object {
        const val OPERATION = "rain"
        /** What the map shows, in degrees around the user. */
        const val WIDTH = 2.0
        const val HEIGHT = 1.6
        /** The minutes from now with a button, for which the map is read at once. */
        val MAPS = listOf(0, 30, 60)
        const val STEP = 10
        /** All minutes from now that the radar tells. */
        val STEPS = (0..60 step STEP).toList()
        private const val TIMEOUT_MS = 12_000L
        /** A new observation comes every 5 minutes. */
        private val KEPT: Duration = Duration.ofMinutes(5)
        private val OLD: Duration = Duration.ofMinutes(30)
        private const val PLACE = "https://www.jma.go.jp/bosai/jmatile/data/nowc"
        private val TIMES = "$PLACE/targetTimes_N2.json".toHttpUrl()
        private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")

        private fun tile(latitude: Double, longitude: Double) =
            floor(RainTiles.x(longitude) / RainTiles.SIZE).toInt() to floor(RainTiles.y(latitude) / RainTiles.SIZE).toInt()

        private fun decode(png: ByteArray): IntArray? {
            val bitmap = BitmapFactory.decodeByteArray(png, 0, png.size) ?: return null
            return IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }.also { bitmap.recycle() }
        }

        /** Made-up rain that comes from the west and reaches the user in about 20 minutes. */
        fun sample(region: Region, now: Instant): Rain = Rain(region, STEPS.map { sample(region, now, it, whole = it in MAPS) }, sample = true)

        /** One time of the sample that begins at [now]. */
        fun sample(region: Region, now: Instant, minutes: Int, whole: Boolean): RainFrame {
            val home = tile(region.latitude, region.longitude)
            val (x, y) = home
            val places = if (whole) (x - 1..x + 1).flatMap { tx -> (y - 1..y + 1).map { tx to it } } else listOf(home)
            return RainFrame(minutes, now.plus(Duration.ofMinutes(minutes.toLong())), places.associateWith { (tx, ty) ->
                cloudy(tx * RainTiles.SIZE - RainTiles.x(region.longitude) - minutes * 1.5, ty * RainTiles.SIZE - RainTiles.y(region.latitude) + minutes * .3)
            }, whole)
        }

        /** Place and size in pixels, and how strong the middle is. */
        private val CLOUDS = arrayOf(
            doubleArrayOf(-75.0, 5.0, 52.0, 7.6), doubleArrayOf(-45.0, -30.0, 26.0, 4.6), doubleArrayOf(-112.0, 48.0, 44.0, 5.6),
            doubleArrayOf(-150.0, -62.0, 40.0, 4.2), doubleArrayOf(18.0, -112.0, 26.0, 3.2),
        )

        /** One tile of the sample, from its corner as seen from the clouds. Works on blocks of 2 pixels, because the device is slow. */
        private fun cloudy(left: Double, top: Double): ByteArray {
            val tile = ByteArray(RainTiles.SIZE * RainTiles.SIZE)
            for (row in 0 until RainTiles.SIZE step 2) for (column in 0 until RainTiles.SIZE step 2) {
                val px = left + column
                val py = top + row
                var strongest = 0.0
                for (cloud in CLOUDS) {
                    val dx = px - cloud[0]
                    val dy = (py - cloud[1]) / .8
                    val far = sqrt(dx * dx + dy * dy) / cloud[2]
                    // The edges below move by a third at most.
                    if (far > 2) continue
                    // Uneven edges, so that it looks like rain.
                    val rough = 1 + .16 * sin(px / 7 + sin(py / 11) * 2) + .14 * sin(py / 6 + px / 17)
                    strongest = maxOf(strongest, cloud[3] * (1 - far * rough) + .6)
                }
                val level = strongest.toInt().coerceIn(0, 8).toByte()
                if (level > 0) for (at in intArrayOf(0, 1, RainTiles.SIZE, RainTiles.SIZE + 1)) tile[row * RainTiles.SIZE + column + at] = level
            }
            return tile
        }
    }
}
