package jp.nuits.echomuse.service

import android.app.ApplicationExitInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.ZoneId

class ResourceHistoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val start = Instant.parse("2026-12-28T15:00:00Z").epochSecond
    private val file by lazy { File(folder.root, ResourceHistory.FILE) }
    private fun history() = ResourceHistory({ file }, { ZoneId.of("Asia/Tokyo") })

    /** One record for every 5 minutes. [own] gets the hour. */
    private fun ResourceHistory.run(hours: Int, from: Long = start, busy: (Double) -> Boolean = { false }, own: (Double) -> Double) {
        for (i in 0 until hours * 12) (i / 12.0).let { add(ResourceHistory.Record(from + i * 300L, from, own = (own(it) * 1024).toLong(), threads = 70, files = 200, busy = busy(it))) }
    }

    @Test fun findsMemoryThatGrowsAllTheTime() {
        val history = history()
        history.run(30) { 90 + it * 1.5 }
        val verdict = history.verdict()!!
        assertEquals(setOf(ResourceHistory.Measure.MEMORY), verdict.rising)
        assertEquals(27.0, verdict.growth.getValue(ResourceHistory.Measure.MEMORY) / 1024, 0.5)
        assertEquals(1, history.events().count { Regex("rising memory=\\+\\d+MB").matches(it.text) })
    }

    @Test fun whatComesAndGoesIsNoGrowth() {
        val steady = history()
        steady.run(30, busy = { it % 5 < 1 }) { if (it % 5 < 1) 90 + it * 2 else 90.0 }
        assertTrue(steady.verdict()!!.known)
        assertTrue(steady.verdict()!!.rising.isEmpty())
        // More than the limit, but it went down once.
        assertTrue(history().apply { run(30, from = start + 200_000) { if (it in 14.0..20.0) 80.0 else 90 + it * 2 } }.verdict()!!.rising.isEmpty())
    }

    @Test fun saysHowLongItTakesUntilThereIsAnAnswer() {
        val history = history()
        history.run(5) { 90 + it * 10 }
        val verdict = history.verdict()!!
        assertFalse(verdict.known)
        assertEquals(20 * 3_600L + 300, verdict.wait)
        assertTrue(history().apply { run(30, from = start + 200_000, busy = { it > 20 }) { 90.0 } }.verdict()!!.let { !it.known && it.wait == 0L })
    }

    @Test fun anotherStartBeginsAnew() {
        history().run(30) { 90 + it * 1.5 }
        val again = history()
        again.note(start + 30 * 3_600, "start installed=2026-12-30T06:00 after=app_update memory=135MB")
        again.run(2, from = start + 30 * 3_600) { 90.0 }
        assertFalse(again.verdict()!!.known)
        val trend = again.trend(Instant.ofEpochSecond(start + 32 * 3_600), 24)
        assertEquals(listOf(start + 30 * 3_600), trend.starts)
        assertEquals(96, trend.points.size)
    }

    @Test fun keepsTwoWeeksAndSkipsABrokenLine() {
        history().run(2) { 90.0 }
        file.appendText("17668,12")
        val later = start + 15 * 86_400L
        history().run(1, from = later) { 91.0 }
        assertEquals(12, file.readLines().size)
        val trend = history().trend(Instant.ofEpochSecond(later + 3_600), ResourceHistory.MAX_HOURS)
        assertEquals(14_400L, trend.stepSeconds)
        assertEquals(91 * 1024L, trend.points.single().own)
    }

    @Test fun aRecordSurvivesTheFile() {
        val full = ResourceHistory.Record(1, 2, 3, 4, 5, 6, 7, 8, 9.5, 10, 11, 52.1, true)
        assertEquals(full, ResourceHistory.parse(ResourceHistory.line(full)))
        val empty = ResourceHistory.Record(1, 2)
        assertEquals(empty, ResourceHistory.parse(ResourceHistory.line(empty)))
        assertNull(ResourceHistory.parse("event,1,start"))
    }

    @Test fun tellsAnUpdateFromACrash() {
        assertEquals("app_update", ResourceMeter.reason(ApplicationExitInfo.REASON_USER_REQUESTED, "stop jp.nuits.echomuse due to installPackageLI"))
        assertEquals("low_memory", ResourceMeter.reason(ApplicationExitInfo.REASON_LOW_MEMORY, null))
        assertEquals("native_crash", ResourceMeter.reason(ApplicationExitInfo.REASON_CRASH_NATIVE, "crash"))
    }
}
