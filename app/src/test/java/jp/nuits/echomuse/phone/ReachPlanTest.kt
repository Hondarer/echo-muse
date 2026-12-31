package jp.nuits.echomuse.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReachPlanTest {
    private val plan = ReachPlan()

    @Test
    fun triesSoonAndThenEveryMinuteUntilThePhoneIsHere() {
        assertNull("not known yet", plan.due(on = true))
        assertTrue(plan.follow(false))
        assertEquals(ReachPlan.FIRST_MS, plan.due(on = true))
        plan.tried()
        assertEquals(ReachPlan.EVERY_MS, plan.due(on = true))
        assertTrue(plan.follow(true))
        assertNull(plan.due(on = true))
        assertTrue(plan.follow(false))
        assertEquals("a new absence starts over", ReachPlan.FIRST_MS, plan.due(on = true))
    }

    @Test
    fun doesNothingWhenTurnedOff() {
        plan.follow(false)
        assertNull(plan.due(on = false))
    }

    @Test
    fun startsBluetoothOverOnceWhenThePhoneHasGone() {
        plan.follow(false)
        assertFalse("nothing to clear at the start", plan.stale)
        plan.follow(true)
        assertFalse(plan.stale)
        plan.follow(false)
        assertTrue(plan.stale)
        plan.startedOver()
        plan.follow(false)
        assertFalse(plan.stale)
        plan.follow(true)
        plan.follow(false)
        plan.follow(true)
        assertFalse("never while the phone is here", plan.stale)
    }

    @Test
    fun theSameStateAgainDoesNotStartOver() {
        plan.follow(false)
        plan.tried()
        assertFalse(plan.follow(false))
        assertEquals(ReachPlan.EVERY_MS, plan.due(on = true))
    }

    @Test
    fun contactsThatAreStuckStartBluetoothOverButNotAgainAndAgain() {
        val book = StuckBook()
        assertFalse(book.due(ending = true, now = 0))
        assertFalse("it ended in time", book.due(ending = false, now = 20_000))
        assertFalse(book.due(ending = true, now = 40_000))
        assertFalse(book.due(ending = true, now = 99_000))
        assertTrue(book.due(ending = true, now = 100_000))
        assertTrue("still so after a call", book.due(ending = true, now = 900_000))
        book.startedOver(900_000)
        assertFalse(book.due(ending = true, now = 920_000))
        assertFalse(book.due(ending = true, now = 2_600_000))
        assertTrue(book.due(ending = true, now = 2_700_000))
    }
}
