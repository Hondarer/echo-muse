package jp.nuits.echomuse.phone

import jp.nuits.echomuse.phone.PastCall.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class EndedCallsTest {
    private val watch = CallWatch()
    private fun at(second: Long) = Instant.ofEpochSecond(second)
    private fun live(id: String, state: Int, raw: String = "0529511611", outgoing: Boolean = false) = LiveCall(id, raw, outgoing, state)
    private fun past(raw: String, kind: Kind, second: Long) = PastCall("", raw, kind, at(second), raw)

    @Test fun anAnsweredCallIsNotedOnceItIsOver() {
        assertTrue(watch.follow(listOf(live("a", PhoneCall.INCOMING, raw = "")), at(1)).isEmpty())
        assertTrue(watch.follow(listOf(live("a", PhoneCall.ACTIVE)), at(9)).isEmpty())
        assertEquals(listOf(past("0529511611", Kind.INCOMING, 1)), watch.follow(emptyList(), at(60)))
        assertTrue(watch.follow(emptyList(), at(61)).isEmpty())
    }

    @Test fun knowsMissedAndOutgoingCalls() {
        watch.follow(listOf(live("a", PhoneCall.INCOMING)), at(1))
        assertEquals(Kind.MISSED, watch.follow(listOf(live("a", PhoneCall.ENDED)), at(5)).single().kind)
        watch.follow(listOf(live("b", PhoneCall.DIALING, outgoing = true)), at(10))
        assertEquals(Kind.OUTGOING, watch.follow(emptyList(), at(12)).single().kind)
    }

    @Test fun aSecondCallDoesNotEndTheOneOnHold() {
        watch.follow(listOf(live("a", PhoneCall.ACTIVE)), at(1))
        assertTrue(watch.follow(listOf(live("a", PhoneCall.HELD), live("b", PhoneCall.ACTIVE, "117")), at(5)).isEmpty())
        assertEquals(listOf(past("117", Kind.INCOMING, 5)), watch.follow(listOf(live("a", PhoneCall.ACTIVE)), at(9)))
        assertEquals(listOf(past("0529511611", Kind.INCOMING, 1)), watch.follow(emptyList(), at(20)))
    }

    @Test fun showsACallOnceAlsoAfterAndroidHasCopiedIt() {
        val ended = EndedCalls()
        val old = past("0312345678", Kind.MISSED, 100)
        ended.add(past("0529511611", Kind.INCOMING, 1_000))
        assertEquals(listOf(1_000L, 100L), ended.with(listOf(old)).map { it.time.epochSecond })
        val copy = past("+81529511611", Kind.INCOMING, 1_012)
        assertEquals(listOf(copy, old), ended.with(listOf(copy, old)))
        // Called back, which is another call.
        assertEquals(2, ended.with(listOf(copy.copy(kind = Kind.OUTGOING))).size)
        assertEquals(2, ended.with(listOf(past("0529511611", Kind.INCOMING, 2_000))).size)
        ended.clear()
        assertEquals(listOf(old), ended.with(listOf(old)))
    }

    @Test fun whatTheIphoneHasToldIsNotNeededTwice() {
        val ended = EndedCalls()
        ended.add(past("1", Kind.INCOMING, 1), at(100))
        ended.add(past("2", Kind.INCOMING, 300), at(400))
        ended.drop(at(200))
        assertEquals(listOf("2"), ended.with(emptyList()).map { it.raw })
    }

    @Test fun aMissedCallInTwoListsCountsOnce() {
        val missed = past("1", Kind.MISSED, 5)
        val answered = past("2", Kind.INCOMING, 9)
        assertEquals(listOf(answered, missed), CallLists.joined(listOf(listOf(missed), listOf(missed.copy(kind = Kind.INCOMING), answered), emptyList())))
    }

    @Test fun readsAgainOnlyWhenItIsTime() {
        val plan = RefreshPlan()
        assertTrue(plan.due(60_000, 0))
        plan.done(0)
        assertFalse(plan.due(60_000, 59_000))
        assertTrue("after a call", plan.due(5_000, 10_000))
        plan.failed(100_000)
        assertFalse(plan.due(300_000, 140_000))
        assertTrue(plan.due(60_000, 160_000))
    }

    @Test fun doesNotPrintTheNumber() {
        assertFalse("052" in live("a", PhoneCall.ACTIVE).toString())
    }
}
