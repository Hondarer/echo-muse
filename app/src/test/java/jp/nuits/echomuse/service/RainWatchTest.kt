package jp.nuits.echomuse.service

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import kotlin.math.floor

class RainWatchTest {
    private val tokyo = Region("1000001", "東京都", "千代田区", "Tokyo", "Chiyoda", 35.694, 139.762)
    private var now = Instant.parse("2026-12-29T03:00:00Z")
    /** The minutes from now with rain, or null if the radar cannot be read. */
    private var wet: IntRange? = IntRange.EMPTY
    private val asked = mutableListOf<Boolean>()
    private val tile = floor(RainTiles.x(tokyo.longitude) / RainTiles.SIZE).toInt() to floor(RainTiles.y(tokyo.latitude) / RainTiles.SIZE).toInt()
    private val watch = RainWatch(object : RainSource {
        override fun held(region: Region): Rain? = null
        override suspend fun load(region: Region, maps: Boolean): Rain? {
            asked += maps
            val rain = wet ?: return null
            return Rain(region, (0..60 step 10).map { RainFrame(it, now.plusSeconds(it * 60L), if (it in rain) mapOf(tile to ByteArray(RainTiles.SIZE * RainTiles.SIZE) { 3 }) else emptyMap()) }, maps = maps)
        }
    }) { now }

    /** What was asked of the radar in the next minutes, as the time and whether it was with the maps. */
    private fun during(minutes: Int, maps: Boolean = true): List<Pair<Int, Boolean>> = runBlocking {
        (0 until minutes).flatMap { minute ->
            asked.clear()
            watch.update(tokyo, maps)
            now = now.plusSeconds(60)
            asked.map { minute to it }
        }
    }

    @Test fun readsLittleOnADryDay() {
        assertEquals(listOf(0 to false, 30 to false), during(60))
        assertNull(watch.map(tokyo))
        assertEquals(false, watch.now(tokyo)?.wet)
        // Half of the forecast is over by then.
        assertEquals(30, watch.now(tokyo)?.frames?.first()?.minutes)
        assertNull(watch.now(tokyo.copy(postalCode = "0600001")))
    }

    @Test fun readsTheMapsWhileItRains() {
        wet = 40..60
        assertEquals(listOf(0 to false, 0 to true, 10 to true), during(20))
        assertNotNull(watch.map(tokyo))
        // The rain has passed.
        wet = IntRange.EMPTY
        assertEquals(listOf(0 to true, 30 to false), during(31))
        assertNull(watch.map(tokyo))
    }

    @Test fun needsNoMapsWithoutTheCard() {
        wet = 0..60
        assertEquals(listOf(0 to false, 10 to false), during(20, maps = false))
        assertNull(watch.map(tokyo))
    }

    @Test fun triesAgainAfterAFailure() {
        wet = null
        assertEquals(listOf(0 to false, 10 to false), during(20))
        assertNull(watch.now(tokyo))
    }
}
