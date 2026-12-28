package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CallSilenceTimer
import jp.nuits.muse.protocol.CommandFailure
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class UnreadNoticesTest {
    private val state = MutableStateFlow(EchoMuseUiState())
    private val unread = UnreadNotices(state)
    private fun notice(id: String, text: String = id) = MuseNotice(id, text, LocalDateTime.of(2026, 12, 28, 13, 10))
    private val ids get() = state.value.notices.map { it.id }

    @Test fun theOldestComesFirstAndIsDroppedFirst() {
        repeat(MuseNotices.MAX_KEPT + 1) { unread.add(notice("$it")) }
        assertEquals("1", ids.first())
        assertEquals("${MuseNotices.MAX_KEPT}", ids.last())
        unread.remove(listOf("1"))
        assertEquals("2", ids.first())
    }

    @Test fun onlyWhatMuseWasToldBecomesRead() {
        listOf("a", "b").forEach { unread.add(notice(it)) }
        assertEquals("1. (2026-12-28 13:10) a\n2. (2026-12-28 13:10) b", UnreadNotices.lines(unread.tell()))
        unread.add(notice("c"))
        assertEquals(1, unread.markRead(2).getInt("unread"))
        assertEquals(listOf("c"), ids)
        for (count in listOf(0, 3)) assertThrows(CommandFailure::class.java) { unread.markRead(count) }
    }

    @Test fun theCountRefersToTheListEvenAfterAPartWasRead() {
        listOf("a", "b", "c").forEach { unread.add(notice(it)) }
        unread.tell()
        unread.markRead(1)
        assertEquals(listOf("b", "c"), ids)
        unread.markRead(3)
        assertTrue(ids.isEmpty())
    }

    @Test fun longNoticesAreToldInParts() {
        listOf("a", "b", "c").forEach { unread.add(notice(it, it.repeat(1_900))) }
        assertEquals(listOf("a", "b"), unread.tell().map { it.id })
    }

    private val moment = QuietMoment()
    private fun quietAfter(fromMs: Long, st: EchoMuseUiState = call()): Long =
        (fromMs..fromMs + 20_000 step 100).first { moment.tick(st, it) } - fromMs
    private fun call(phase: CallPhase = CallPhase.LISTENING, rms: Int = 30) = EchoMuseUiState(callPhase = phase, micRms = rms)

    @Test fun asksSoonIfNobodySpeaks() {
        assertFalse(moment.tick(call(CallPhase.CONNECTING), 0))
        assertEquals(2_500L, quietAfter(0))
    }

    @Test fun asksAfterMuseHasAnsweredTheUser() {
        for (t in 0L..1_000 step 100) assertFalse(moment.tick(call(rms = 300), t))
        for (t in 1_100L..5_000 step 100) assertFalse(moment.tick(call(), t))
        for (t in 5_100L..8_000 step 100) assertFalse(moment.tick(call(CallPhase.SPEAKING), t))
        assertEquals(3_000L, quietAfter(8_000))
        assertFalse(moment.museSpokeUnasked)
    }

    @Test fun noticesThatTheCallReadsTheReplyItself() {
        moment.tick(call(CallPhase.SPEAKING), 0)
        moment.restart()
        assertFalse(moment.museSpokeUnasked)
        moment.tick(call(CallPhase.SPEAKING), 100)
        assertTrue(moment.museSpokeUnasked)
    }

    @Test fun doesNotWaitForeverForAnAnswerToNoise() {
        for (t in 0L..1_000 step 100) moment.tick(call(rms = 300), t)
        assertEquals(6_000L, quietAfter(1_000))
    }

    /** Runs the question in a quiet call and returns what happened. */
    private fun offer(whileAsking: () -> Unit = {}): List<String> = runBlocking {
        val log = mutableListOf<String>()
        state.update { it.copy(callPhase = CallPhase.LISTENING) }
        NoticeOffer(
            state, unread, CallSilenceTimer {},
            ask = { notices ->
                log += "ask " + notices.joinToString { it.id }
                whileAsking()
                delay(300)
                ReplyLine("r", "聞きますか?", done = true)
            },
            load = { MuseSpeech.Clip(ByteArray(1), null) },
            play = { line, _ ->
                log += "play ${line.id}"
                // Muse answers at once, so that the test does not wait for the user.
                state.update { it.copy(callPhase = CallPhase.SPEAKING) }
            },
        ).run()
        log
    }

    @Test fun asksOnceAndKeepsTheNoticesUnread() {
        listOf("a", "b").forEach { unread.add(notice(it)) }
        assertEquals(listOf("ask a, b", "play r"), offer())
        assertEquals(listOf("a", "b"), ids)
    }

    @Test fun doesNotAskWithoutNotices() = assertEquals(emptyList<String>(), offer())

    @Test fun staysSilentIfTheNoticesWereReadMeanwhile() {
        unread.add(notice("a"))
        assertEquals(listOf("ask a"), offer { unread.markRead(1) })
    }
}
