package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.ZoneId

class RoomHistoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val start = Instant.parse("2026-12-28T15:00:00Z")
    private val file by lazy { File(folder.root, RoomHistory.FILE) }
    private fun history() = RoomHistory({ file }, { tokyo })
    private fun reading(median: Int, max: Int, loudMs: Int) = RoomNoise.Reading(loudMs == 0, 30, median, max, loudMs, emptyList())

    private fun RoomHistory.run(minutes: Int, from: Instant = start, lux: (Int) -> Float?, sound: (Int) -> RoomNoise.Reading?) {
        for (i in 0 until minutes * 2) sample(from.plusSeconds(i * 30L), lux(i / 2), sound(i / 2))
    }

    @Test fun keepsOneRecordForFiveMinutes() {
        val history = history()
        history.run(11, lux = { if (it < 5) 100f else 0f }, sound = { if (it < 5) reading(30, 900, 3_000) else null })
        assertEquals(2, file.readLines().size)
        val points = history.trend(start.plusSeconds(660), 1).points
        assertEquals(listOf(100.0, 0.0, 0.0), points.map { it.lux })
        assertEquals(10.0, points[0].noisePercent!!, 0.0)
        assertNull(points[1].noisePercent)
    }

    @Test fun survivesARestartAndABrokenLine() {
        history().run(11, lux = { 7f }, sound = { reading(30, 40, 0) })
        file.appendText("17668")
        val again = history()
        assertEquals(start.epochSecond, again.since())
        again.run(6, start.plusSeconds(3_600), lux = { 9f }, sound = { null })
        assertEquals(listOf(7.0, 7.0, 9.0), history().trend(start.plusSeconds(7_200), 2).points.map { it.lux })
    }

    @Test fun aLongerTimeHasLongerSteps() {
        val history = history()
        history.run(120, lux = { it.toFloat() }, sound = { reading(30, 40, 0) })
        val now = start.plusSeconds(7_200)
        assertEquals(listOf(300L, 300L, 900L, 1_800L), listOf(2, 8, 24, 48).map { history.trend(now, it).stepSeconds })
        val day = history.trend(now, 24)
        assertEquals(8, day.points.size)
        assertEquals(start.epochSecond, day.points.first().at)
        assertTrue(RoomHistory.describe(day, history.since(), tokyo).getJSONArray("points").getJSONArray(0).getString(0) == "2026-12-29T00:00")
    }

    @Test fun forgetsAfterTwoDays() {
        val history = history()
        history.run(6, lux = { 1f }, sound = { null })
        val later = start.plusSeconds((RoomHistory.KEEP_HOURS + 1) * 3_600L)
        history.run(6, later, lux = { 2f }, sound = { null })
        assertEquals(later.epochSecond, history.since())
    }

    @Test fun missingValuesStayMissing() {
        val record = RoomHistory.Record(300, null, null, null, 30, 500, 1_000, 60_000)
        assertEquals(record, RoomHistory.parse(RoomHistory.line(record)))
        assertNull(RoomHistory.parse("300,1.0,1.0"))
        val json = RoomHistory.describe(RoomHistory.Trend(0, 600, 300, listOf(record)), 300, tokyo)
        assertTrue(json.getJSONArray("points").getJSONArray(0).isNull(1))
        val lit = RoomHistory.describe(RoomHistory.Trend(0, 600, 300, listOf(record.copy(lux = 43.0, luxMin = 0.0, luxMax = 500.0))), 300, tokyo)
        assertEquals(listOf(41, 0, 67), (1..3).map(lit.getJSONArray("points").getJSONArray(0)::getInt))
        assertEquals("Nothing", RoomHistory.describe(RoomHistory.Trend(0, 600, 300, emptyList()), null, tokyo).getString("note").take(7))
    }
}
