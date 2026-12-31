package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.LinkOutcome
import org.junit.Assert.assertEquals
import org.junit.Test

class ControlReconnectBackoffTest {
    private val backoff = ControlReconnectBackoff()
    private fun ended(outcome: LinkOutcome, registeredMs: Long = 0L) = backoff.onSessionEnded(outcome, registeredMs)

    @Test fun waitsLongerAfterEachFailureUpToOneMinute() {
        assertEquals(listOf(2, 4, 8, 16, 32, 60, 60).map { it * 1_000L }, List(7) { ended(LinkOutcome.UNREACHABLE) })
        backoff.reset()
        assertEquals(2_000L, ended(LinkOutcome.UNREACHABLE))
    }

    @Test fun onlyALinkThatLastedStartsOver() {
        repeat(4) { ended(LinkOutcome.UNREACHABLE) }
        assertEquals(32_000L, ended(LinkOutcome.CLOSED, 29_999L))
        assertEquals(1_000L, ended(LinkOutcome.CLOSED, 30_000L))
        assertEquals(2_000L, ended(LinkOutcome.UNREACHABLE))
    }

    @Test fun aRefusalKeepsTheWaitAtFifteenSecondsUntilALinkLasts() {
        assertEquals(15_000L, ended(LinkOutcome.FORBIDDEN))
        assertEquals(15_000L, ended(LinkOutcome.UNREACHABLE))
        ended(LinkOutcome.CLOSED, 30_000L)
        assertEquals(2_000L, ended(LinkOutcome.UNREACHABLE))
    }
}
