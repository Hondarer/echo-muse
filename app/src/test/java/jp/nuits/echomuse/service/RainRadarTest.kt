package jp.nuits.echomuse.service

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Duration
import java.time.Instant

class RainRadarTest {
    private val tokyo = Region("1000001", "東京都", "千代田区", "Tokyo", "Chiyoda", 35.694, 139.762)
    private var now = Instant.parse("2026-12-29T04:07:00Z")
    private val asked = mutableListOf<HttpUrl>()
    private var online = true
    /** The rain of a time, by pixels to the east and south of the user. */
    private var rain: (String, Int, Int) -> RainLevel? = { _, _, _ -> null }
    private var times = (1..12).joinToString(",", "[", "]") {
        """{"basetime": "20261229040000", "validtime": "202612290${if (it == 12) "50000" else "4%02d00".format(it * 5)}", "elements": ["hrpns"]}"""
    }

    private val radar = RainRadar(
        get = { url ->
            asked += url
            if (!online) throw IOException("offline")
            if (url.encodedPath.endsWith(".json")) times.toByteArray() else url.encodedPath.toByteArray()
        },
        // The address stands for the picture.
        pixels = { body, into ->
            val parts = body.decodeToString().removeSuffix(".png").split('/')
            val valid = parts[7]
            val x = parts[parts.size - 2].toInt() * 256 - RainTiles.x(tokyo.longitude).toInt()
            val y = parts.last().toInt() * 256 - RainTiles.y(tokyo.latitude).toInt()
            for (i in into.indices) into[i] = rain(valid, x + i % 256, y + i / 256)?.color ?: 0x00FFFFFF
            true
        },
        clock = { now },
    )

    private fun load() = runBlocking { radar.load(tokyo) }

    @Test fun readsTheColorsOfTheAgency() {
        for (level in RainLevel.entries) assertEquals(level, RainLevel.of(level.color))
        assertNull(RainLevel.of(0x00FFFFFF))
        assertNull(RainLevel.of(0))
        assertEquals("0-1", RainLevel.TRACE.range)
        assertEquals("80+", RainLevel.EXTREME.range)
    }

    @Test fun findsTheTile() {
        assertEquals(227, (RainTiles.x(139.762) / 256).toInt())
        assertEquals(100, (RainTiles.y(35.694) / 256).toInt())
        assertEquals(35.694, RainTiles.latitude(RainTiles.y(35.694)), 1e-9)
        assertEquals(139.762, RainTiles.longitude(RainTiles.x(139.762)), 1e-9)
    }

    @Test fun tellsWhenRainBegins() {
        rain = { valid, x, y -> if (valid >= "20261229042000" && x in -5..5 && y in -5..5) RainLevel.STRONG else if (x in 60..70 && y in -3..3) RainLevel.WEAK else null }
        val rain = requireNotNull(load())
        assertEquals(listOf(0, 10, 20, 30, 40, 50, 60), rain.frames.map { it.minutes })
        assertEquals(Instant.parse("2026-12-29T04:00:00Z"), rain.time)
        assertNull(rain.home[0])
        assertEquals(RainLevel.STRONG, rain.home[2])
        assertEquals(20, rain.begins?.minutes)
        assertNull(rain.ends)
        val (km, direction) = requireNotNull(rain.nearest(0))
        assertEquals("east", direction)
        // A pixel has about 0.5 km here.
        assertEquals(30.0, km, 1.5)
        val facts = rain.facts()
        assertEquals(0, facts.get("mm_per_hour_now"))
        assertEquals("20-30", facts.getJSONArray("next_hour").getJSONObject(1).getString("mm_per_hour"))
        assertEquals("2026-12-29 13:20", facts.getJSONArray("next_hour").getJSONObject(1).getString("time"))
        // Only what is needed: a list, three maps, and one tile for each of the other times.
        assertTrue("${asked.size}", asked.size <= 1 + 3 * 9 + 4)
        assertTrue(asked.drop(1).all { "/surf/hrpns/8/" in it.encodedPath })
    }

    @Test fun tellsWhenRainEnds() {
        rain = { valid, _, _ -> RainLevel.LIGHT.takeIf { valid < "20261229043000" } }
        assertEquals(30, load()?.ends?.minutes)
        assertNull(load()?.begins)
        assertNull(load()?.nearest(30))
    }

    @Test fun averagesTheRainAroundTheUser() {
        fun home(level: (Int, Int) -> RainLevel?): RainLevel? {
            rain = { _, x, y -> level(x, y) }
            now = now.plus(Duration.ofMinutes(6))
            return requireNotNull(load()).home[0]
        }
        for (level in RainLevel.entries) assertEquals(level, home { _, _ -> level })
        // One of 13 pixels: 65 / 13 mm/h, and next to nothing.
        assertEquals(RainLevel.LIGHT, home { x, y -> RainLevel.VERY_HEAVY.takeIf { x == 0 && y == 0 } })
        assertNull(home { x, y -> RainLevel.TRACE.takeIf { x == 0 && y == 0 } })
        // A gap above the user in the middle of rain is not a dry place.
        assertEquals(RainLevel.LIGHT, home { x, y -> RainLevel.LIGHT.takeIf { x != 0 || y != 0 } })
        assertNull(home { x, _ -> RainLevel.EXTREME.takeIf { x > 3 } })
    }

    @Test fun aPauseIsNotTheEnd() {
        rain = { valid, _, _ -> RainLevel.TRACE.takeIf { valid != "20261229045000" } }
        val rain = requireNotNull(load())
        assertNull(rain.ends)
        assertNull(rain.home[5])
        // Too weak to tell Muse about, but there is something on the map.
        assertNull(rain.nearest(0))
        assertNotNull(rain.nearest(0, RainLevel.TRACE))
    }

    @Test fun readsLessForTheSummary() = runBlocking {
        rain = { valid, _, _ -> RainLevel.WEAK.takeIf { valid >= "20261229043000" } }
        assertNull(radar.held(tokyo))
        val short = requireNotNull(radar.load(tokyo, maps = false))
        assertEquals(8, asked.size)
        assertEquals(30, short.begins?.minutes)
        assertTrue(!short.facts().has("nearest_rain_of_1_mm_per_hour"))
        assertSame(short, radar.held(tokyo))
        // The maps have to be read, and serve for both.
        val whole = requireNotNull(radar.load(tokyo))
        assertTrue(whole.maps)
        assertSame(whole, radar.load(tokyo, maps = false))
    }

    @Test fun readsTheOtherMapsWhenAsked() = runBlocking {
        // Far enough away to be on the map only.
        rain = { valid, x, y -> RainLevel.HEAVY.takeIf { valid == "20261229042000" && x in 60..70 && y in -3..3 } }
        val first = requireNotNull(load())
        assertEquals(listOf(0, 30, 60), first.frames.filter { it.whole }.map { it.minutes })
        val before = asked.size
        val more = requireNotNull(radar.load(tokyo, 20))
        assertEquals(20, more.map(20).minutes)
        assertNotNull(more.nearest(20))
        assertTrue(asked.drop(before).all { "/20261229040000/none/20261229042000/" in it.encodedPath })
        assertTrue(asked.size - before <= 9)
        // Once is enough, and the others are still there.
        val after = asked.size
        assertSame(more, radar.load(tokyo, 20))
        assertSame(more, radar.load(tokyo, 60))
        assertSame(more, load())
        assertEquals(after, asked.size)
        // Without it, the nearest map stays.
        online = false
        assertSame(more, radar.load(tokyo, 50))
        assertEquals(60, more.map(50).minutes)
    }

    @Test fun whoWaitsGetsTheLastMaps() = runBlocking {
        val first = requireNotNull(load())
        now = now.plus(Duration.ofMinutes(9))
        val requests = asked.size
        assertSame(first, radar.load(tokyo, 30))
        assertEquals(requests, asked.size)
        // A map that is missing belongs to the same observation.
        val more = requireNotNull(radar.load(tokyo, 10))
        assertEquals(first.time, more.time)
        assertTrue(asked.drop(requests).all { "/20261229040000/none/20261229041000/" in it.encodedPath })
        radar.fill(tokyo)
        assertTrue(requireNotNull(radar.load(tokyo, 0)).frames.all { it.whole })
        // But not for too long.
        now = now.plus(Duration.ofMinutes(30))
        online = false
        assertNull(radar.load(tokyo, 30))
    }

    @Test fun findsRainOnTheMap() {
        val dry = requireNotNull(load())
        assertTrue(RainRadar.MAPS.all(dry::clear))
        now = now.plus(Duration.ofMinutes(6))
        rain = { valid, x, y -> RainLevel.TRACE.takeIf { valid == "20261229043000" && x == -100 && y == 100 } }
        val wet = requireNotNull(load())
        assertTrue(wet.clear(0) && !wet.clear(30) && wet.clear(60))
        assertEquals("southwest", wet.nearest(30, RainLevel.TRACE)?.second)
    }

    @Test fun keepsTheDataForAWhile() {
        val first = requireNotNull(load())
        val requests = asked.size
        now = now.plus(Duration.ofMinutes(4))
        assertSame(first, load())
        assertEquals(requests, asked.size)
        now = now.plus(Duration.ofMinutes(2))
        online = false
        // A little old is better than nothing, but not for long.
        assertSame(first, load())
        assertTrue(asked.size > requests)
        now = now.plus(Duration.ofMinutes(30))
        assertNull(load())
        online = true
        assertNotNull(load())
    }

    @Test fun anAnswerThatIsNoTileIsNotADryDay() {
        val broken = RainRadar(get = { if (it.encodedPath.endsWith(".json")) times.toByteArray() else ByteArray(0) }, pixels = { _, _ -> false }, clock = { now })
        assertNull(runBlocking { broken.load(tokyo) })
        times = "<html>"
        assertNull(load())
        times = "[]"
        assertNull(load())
    }

    @Test fun showsTheSampleComing() {
        val sample = RainRadar.sample(tokyo, now)
        assertNull(sample.home[0])
        assertTrue(sample.begins != null && sample.home.filterNotNull().max() >= RainLevel.HEAVY)
        assertTrue(sample.facts().has("sample"))
        val more = sample.with(RainRadar.sample(tokyo, now, 20, whole = true))
        assertEquals(sample.home, more.home)
        assertEquals(sample.frames.map { it.at }, more.frames.map { it.at })
        assertEquals(20, more.map(20).minutes)
    }
}
