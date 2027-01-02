package jp.nuits.echomuse.ui

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class UsageTest {
    private val now = ZonedDateTime.parse("2027-01-02T07:21+09:00[Asia/Tokyo]")
    private fun usage(fields: String, now: ZonedDateTime = this.now) = Usage.of(JSONObject("""{"items":[{"name":"a",$fields}]}"""), "parts[0]", now).single()

    @Test fun countsTheTargetBackFromTheReset() {
        assertEquals(72.2, usage(""""used":80,"period":"week","resets":"2027-01-04T06:00"""").target!!, .1)
        assertEquals(20.3, usage(""""used":2,"period":"5h","resets":"2027-01-02T11:20"""").target!!, .1)
        // The same moment in another time zone.
        assertEquals(72.2, usage(""""used":80,"period":"week","resets":"2027-01-03T21:00:00Z"""").target!!, .1)
        // February has 28 days: 14 of them are over.
        val february = ZonedDateTime.parse("2027-02-15T00:00+09:00[Asia/Tokyo]")
        assertEquals(50.0, usage(""""used":1,"period":"month","resets":"2027-03-01T00:00"""", february).target!!, .001)
        // A month of 28 days whose reset is only known as "in 31 days".
        val late = ZonedDateTime.parse("2027-01-31T00:00+09:00[Asia/Tokyo]")
        assertEquals(0.0, usage(""""used":1,"period":"month","resets":"2027-03-03T00:00"""", late).target!!, .0)
        assertNull(usage(""""used":1,"period":"5h"""").target)
        assertNull(usage(""""used":1,"period":"5h","resets":null""").target)
        // A period that has just begun, by a clock that is a little ahead.
        assertEquals(0.0, usage(""""used":1,"period":"5h","resets":"2027-01-02T12:23"""").target!!, .0)
    }

    @Test fun whatOnlyExpiresHasNoTargetAndNoWarningForIt() {
        for (expires in listOf("", ""","expires":"2027-01-31T23:59"""", ""","expires":"2029-06-30T00:00"""")) {
            val bonus = usage(""""used":68,"period":"once"$expires""")
            assertNull(bonus.target)
            assertEquals(Usage.GRAY, bonus.color)
            assertNull(Usage.hint(listOf(bonus)))
        }
        assertEquals(listOf(false, true), listOf(99, 100).map { usage(""""used":$it,"period":"once"""").gone })
        assertFalse(usage(""""used":100,"period":"month"""").gone)
    }

    @Test fun isUnusedOnlyWithoutUseAndReset() {
        assertTrue(usage(""""left":100,"period":"5h"""").unused)
        assertFalse(usage(""""used":0.2,"period":"5h"""").unused)
        assertFalse(usage(""""used":0,"period":"week","resets":"2027-01-04T06:00"""").unused)
        assertFalse(usage(""""used":0,"period":"once"""").unused)
        // Provisional times, a whole period from now, some minutes after Muse has looked.
        for (fields in listOf(""""period":"5h","resets":"2027-01-02T12:10"""", """"period":"week","resets":"2027-01-09T07:21"""", """"period":"month","resets":"2027-02-02T07:20"""")) {
            val row = usage(""""used":0,$fields""")
            assertTrue(fields, row.unused)
            assertNull(row.end)
            assertNull(row.target)
            assertNull(Usage.hint(listOf(row)))
            assertTrue(row.facts().getBoolean("unused"))
            assertFalse(usage(""""used":1,$fields""").unused)
        }
        assertFalse(usage(""""used":0,"period":"5h","resets":"2027-01-02T12:00"""").unused)
        assertTrue("Never make up" in Usage.hint(listOf(usage(""""used":0,"period":"5h"""")))!!)
    }

    @Test fun turnsEveryFormIntoWhatIsUsed() {
        assertEquals(25.0, usage(""""left":75,"period":"week"""").used, .001)
        val money = usage(""""used":120.5,"limit":500,"unit":"$","period":"week"""")
        assertEquals(24.1, money.used, .001)
        assertEquals("$120.5 / $500", money.amount)
        assertEquals("700 / 1,000 回", usage(""""left":300,"limit":1000,"unit":" 回","period":"month"""").amount)
        assertEquals(listOf(0, 99, 100, 120), listOf(.2, 99.9, 100.0, 120.0).map(Usage::percent))
    }

    @Test fun warnsAboveTheTargetAndAtTheLimit() {
        fun level(used: Int, reset: String = ""","resets":"2027-01-04T06:00"""") = usage(""""used":$used,"period":"week"$reset""").color
        assertEquals(listOf("a", "caution", "bad").map { SlideColors.of(it, "") }, listOf(level(71), level(73), level(100)))
        assertEquals(SERIES[0], level(90, ""))
    }
}
