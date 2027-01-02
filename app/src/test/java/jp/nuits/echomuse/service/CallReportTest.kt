package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallReportTest {
    private var now = 0L
    private val report = CallReport("薬の時間", null, clock = { now })

    @Test fun tellsThatNobodyAnswered() {
        assertEquals("in_call", report.describe().getString("result"))
        now = 42_500L
        report.ended("idle_timeout", userSpoke = false, museSpoke = true)
        val result = report.describe()
        assertEquals("no_answer", result.getString("result"))
        assertEquals(42, result.getInt("seconds"))
        assertFalse(result.getBoolean("user_spoke"))
        assertTrue(result.getBoolean("you_spoke"))
        assertFalse(report.status().getBoolean("reported"))
    }

    @Test fun theFirstReasonCounts() {
        report.ended("phone_call", userSpoke = true, museSpoke = true)
        report.ended("failed", userSpoke = false, museSpoke = false)
        assertEquals("phone_call", report.describe().getString("result"))
        assertTrue(report.describe().getBoolean("user_spoke"))
    }

    @Test fun everyReasonHasAMeaning() {
        for ((reason, result) in mapOf(
            "user_hangup" to "user_hung_up", "back_button" to "user_hung_up", "farewell" to "ended_by_talking", "remote_end" to "ended_by_muse",
            "muse_end" to "ended_by_muse",
            "idle_timeout" to "silence", "overall_timeout" to "time_limit", "media_lost" to "connection_lost", "failed" to "connection_lost",
        )) {
            assertEquals(result, CallReport.resultOf(reason, userSpoke = true, museSpoke = true))
            assertTrue(result in CallReport.MEANINGS)
        }
        assertEquals("no_answer", CallReport.resultOf("overall_timeout", userSpoke = false, museSpoke = true))
        for (reason in listOf("idle_timeout", "overall_timeout")) assertEquals("not_spoken", CallReport.resultOf(reason, userSpoke = false, museSpoke = false))
        assertTrue("not_spoken" in CallReport.MEANINGS)
    }
}
