package jp.nuits.echomuse.service

import jp.nuits.echomuse.phone.PhoneCall
import jp.nuits.echomuse.phone.PhoneCall.Stage
import jp.nuits.echomuse.service.PhoneRing.Due
import jp.nuits.echomuse.service.PhoneRing.Muse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class PhoneRingTest {
    private val ring = PhoneRing()
    private val ringing = PhoneCall(Stage.RINGING, "090-0000-0000")

    /** Like the service, which follows each state before it asks. The ringing starts at 0 ms. */
    private fun due(call: PhoneCall?, disaster: Boolean = false, state: EchoMuseUiState = EchoMuseUiState(), muse: Muse = Muse(), nowMs: Long = 0L): Due {
        ring.follow(call, nowMs)
        return ring.due(state.copy(phone = call), disaster, muse, nowMs)
    }

    private fun rings(call: PhoneCall?, disaster: Boolean = false, state: EchoMuseUiState = EchoMuseUiState()) =
        due(call, disaster, state) == Due.RING

    @Test fun aCallRingsUntilItEnds() {
        assertEquals(Due.SILENT, due(null))
        assertTrue(rings(ringing))
        assertTrue(rings(ringing.copy(name = "Hanako Yamada")))
        // The caller gives up, or the phone disconnects.
        assertEquals(Due.SILENT, due(null))
    }

    @Test fun theSoundOfTheIphoneDoesNotMakeItStop() = assertTrue(rings(ringing.copy(soundHere = true)))

    @Test fun anAnswerStopsItBeforeTheIphoneFollows() {
        assertTrue(rings(ringing))
        ring.press()
        assertEquals(Due.SILENT, due(ringing))
        assertEquals(Due.SILENT, due(ringing.copy(stage = Stage.ACTIVE, soundHere = true)))
    }

    @Test fun aCallAnsweredOnTheIphoneStops() {
        assertTrue(rings(ringing))
        assertEquals(Due.SILENT, due(ringing.copy(stage = Stage.ACTIVE)))
    }

    @Test fun aDeclineThatFailsLeavesTheCallSilent() {
        assertTrue(rings(ringing))
        ring.press()
        assertEquals(Due.SILENT, due(ringing))
        assertEquals(Due.SILENT, due(ringing))
    }

    @Test fun aNewCallRingsAfterADeclinedOne() {
        assertTrue(rings(ringing))
        ring.press()
        assertEquals(Due.SILENT, due(null))
        assertTrue(rings(ringing))
    }

    @Test fun aNewCallRingsAfterAnAnsweredOne() {
        ring.press()
        assertEquals(Due.SILENT, due(ringing.copy(stage = Stage.ACTIVE)))
        assertEquals(Due.SILENT, due(null))
        assertTrue(rings(ringing))
    }

    @Test fun aSecondCallDuringAnActiveOneDoesNotRing() {
        val (_, stage) = checkNotNull(PhoneCall.chosen(listOf(PhoneCall.INCOMING, PhoneCall.ACTIVE)))
        assertEquals(Due.SILENT, due(ringing.copy(stage = stage)))
    }

    @Test fun aCallThatTheUserMakesDoesNotRing() = assertEquals(Due.SILENT, due(ringing.copy(stage = Stage.DIALING, soundHere = true)))

    @Test fun nightModeSilencesItAndFollowsTheChange() {
        val night = EchoMuseUiState(nightDimEnabled = true)
        assertEquals(Due.WAIT, due(ringing, state = night))
        assertTrue(rings(ringing))
        assertEquals(Due.WAIT, due(ringing, state = night))
    }

    @Test fun aDisasterSoundGoesFirst() {
        assertTrue(rings(ringing))
        assertEquals(Due.WAIT, due(ringing, disaster = true))
        assertTrue(rings(ringing))
    }

    @Test fun itWaitsWhileTheCallOfMuseIsStillHangingUp() {
        val hanging = Muse(listens = true, closing = true, lowered = true)
        assertEquals(Due.WAIT, due(ringing, muse = hanging))
        assertEquals(Due.WAIT, due(ringing, muse = hanging, nowMs = 1_000))
    }

    @Test fun itWaitsForTheChimeThatEndsTheCallOfMuse() {
        assertEquals(Due.WAIT, due(ringing, muse = Muse(chimeMs = 200)))
        assertEquals(Due.WAIT, due(ringing, muse = Muse(chimeMs = 200), nowMs = 5_000))
        assertEquals(Due.RING, due(ringing, nowMs = 5_000))
    }

    @Test fun itWaitsForTheUsualVolume() {
        assertEquals(Due.WAIT, due(ringing, muse = Muse(lowered = true)))
        assertEquals(Due.RING, due(ringing, nowMs = 100))
    }

    @Test fun aSlowCloseWaitsNoLongerThan3SecondsOnceTheMicrophoneIsClosed() {
        val slow = Muse(closing = true)
        assertEquals(Due.WAIT, due(ringing, muse = slow))
        assertEquals(Due.WAIT, due(ringing, muse = slow, nowMs = PhoneRing.MUSE_MS - 1))
        assertEquals(Due.RING, due(ringing, muse = slow, nowMs = PhoneRing.MUSE_MS))
    }

    @Test fun itNeverRingsWhileTheMicrophoneStillGoesToMuse() {
        val open = Muse(listens = true, closing = true)
        assertEquals(Due.WAIT, due(ringing, muse = open, nowMs = PhoneRing.MUSE_MS))
        assertEquals(Due.WAIT, due(ringing, muse = open, nowMs = 60_000))
        assertEquals(Due.RING, due(ringing, muse = Muse(closing = true), nowMs = 60_000))
    }

    @Test fun theThreeSecondsCountFromTheStartOfTheRinging() {
        assertEquals(Due.WAIT, due(ringing, muse = Muse(listens = true), nowMs = 10_000))
        assertEquals(Due.WAIT, due(ringing, muse = Muse(closing = true), nowMs = 12_000))
        assertEquals(Due.RING, due(ringing, muse = Muse(closing = true), nowMs = 13_000))
        // The next call counts anew.
        due(null, nowMs = 14_000)
        assertEquals(Due.WAIT, due(ringing, muse = Muse(closing = true), nowMs = 15_000))
    }

    @Test fun hushReturnsOnceTheRingHasStoppedInTheMiddle() {
        val on = AtomicBoolean(true)
        val begun = CountDownLatch(1)
        val ended = AtomicBoolean()
        val ringer = Ringer(due = { if (on.get()) Due.RING else Due.SILENT }, prepare = {}, ownSound = {}, play = { wanted ->
            begun.countDown()
            while (wanted()) Thread.sleep(1)
            ended.set(true)
        })
        ringer.changed()
        assertTrue(begun.await(2, TimeUnit.SECONDS))
        on.set(false)
        ringer.hush()
        assertTrue(ended.get())
    }

    @Test fun itLooksAgainWhileItWaitsWithoutBeingTold() {
        val due = AtomicReference(Due.WAIT)
        val begun = CountDownLatch(1)
        val ringer = Ringer(due = { due.get() }, prepare = {}, ownSound = {}, play = { begun.countDown() })
        ringer.changed()
        assertFalse(begun.await(500, TimeUnit.MILLISECONDS))
        // Such as the end of a call of Muse, which nothing reports.
        due.set(Due.RING)
        assertTrue(begun.await(1, TimeUnit.SECONDS))
        ringer.close()
    }
}
