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
        repeat(MuseNotices.MAX_KEPT + 1) { unread.put(notice("$it")) }
        assertEquals("1", ids.first())
        assertEquals("${MuseNotices.MAX_KEPT}", ids.last())
        unread.remove(listOf("1"))
        assertEquals("2", ids.first())
    }

    @Test fun onlyWhatMuseWasToldBecomesRead() {
        listOf("a", "b").forEach { unread.put(notice(it)) }
        assertEquals("1. (2026-12-28 13:10) a\n2. (2026-12-28 13:10) b", UnreadNotices.lines(unread.tell()))
        unread.put(notice("c"))
        assertEquals(1, unread.markRead(2).getInt("unread"))
        assertEquals(listOf("c"), ids)
        for (count in listOf(0, 3)) assertThrows(CommandFailure::class.java) { unread.markRead(count) }
    }

    @Test fun theCountRefersToTheListEvenAfterAPartWasRead() {
        listOf("a", "b", "c").forEach { unread.put(notice(it)) }
        unread.tell()
        unread.markRead(1)
        assertEquals(listOf("b", "c"), ids)
        unread.markRead(3)
        assertTrue(ids.isEmpty())
    }

    @Test fun longNoticesAreToldInParts() {
        listOf("a", "b", "c").forEach { unread.put(notice(it, it.repeat(1_900))) }
        assertEquals(listOf("a", "b"), unread.tell().map { it.id })
    }

    @Test fun picturesThatFollowDoNotBringAReadNoticeBack() {
        assertTrue(unread.put(notice("a")))
        val more = notice("a").copy(pictures = listOf(ChatPicture("a", "x.png", web = false)))
        assertFalse(unread.put(more))
        assertEquals(1, state.value.notices.single().pictures.size)
        // The device has not loaded the picture, so Muse is not told that it appears by itself.
        assertEquals("1. (2026-12-28 13:10) a", UnreadNotices.lines(unread.tell()) { "[$it]" })
        unread.remove(listOf("a"))
        assertFalse(unread.put(more))
        assertTrue(ids.isEmpty())
    }

    @Test fun picturesAppearWhenMuseReadsTheirNotice() {
        fun pictures(id: String) = listOf(ChatPicture(id, "$id.png", web = false))
        val told = listOf(
            notice("a", "お茶の時間です。"), notice("b", "さっきのプリンが忘れられなくて、一枚作ってみたよ🍮").copy(pictures = pictures("b")),
            notice("c", "画像が 1 枚届いています。").copy(pictures = pictures("c")), notice("d", "画像が 1 枚届いています。").copy(pictures = pictures("d")),
            notice("e", "I have drawn a lake for you.").copy(pictures = pictures("e")),
        )
        val shown = mutableListOf<String>()
        val reading = NoticeReading({ told }) { shown += it.single().address }
        listOf("お茶の時間です。", "写真はどれも美味しそうだね", "Did I tell you that I have a dog?").forEach(reading::words)
        assertTrue(shown.isEmpty())
        reading.words("1件目。さっきのプリンが忘")
        assertEquals(listOf("b.png"), shown)
        reading.words("1件目。さっきのプリンが忘れられなくて、一枚作ってみたよ")
        assertEquals(1, shown.size)
        reading.words("次は、画像が1枚届いています")
        assertEquals(listOf("b.png", "c.png"), shown)
        reading.words("I have drawn a lake")
        assertEquals("e.png", shown.last())
    }

    private fun confirm(count: Int = 1) = runBlocking { unread.confirm(count) }

    @Test fun aGuidedCallGoesOnOnlyAfterEachAnswer() {
        listOf("a", "b").forEach { unread.put(notice(it)) }
        unread.forgetTold(guide = true)
        assertEquals(listOf("a"), unread.tell().map { it.id })
        assertEquals("The same one until it is confirmed", listOf("a"), unread.tell().map { it.id })
        unread.heard("before")
        unread.awaitAnswer()
        unread.heard("before")
        assertEquals("no_answer", confirm().getString("reason"))
        assertEquals(listOf("a", "b"), ids)
        unread.heard("yes")
        val next = confirm()
        assertEquals("b", next.getJSONObject("next").getString("text"))
        assertTrue(next.getString("do"), "I got the message" in next.getString("do"))
        assertEquals(listOf("b"), ids)
        assertFalse("One answer confirms one notice", confirm().getBoolean("marked"))
        unread.heard("yes again")
        val last = confirm()
        assertEquals(0, last.getInt("unread"))
        assertFalse(last.has("next"))
        for (result in listOf(next, last)) assertTrue("Do not end the call" in result.getString("do"))
        assertTrue(ids.isEmpty())
    }

    @Test fun pickingAnOptionConfirmsTheNotice() {
        listOf("Tea or coffee?", "b").forEach { unread.put(notice(it)) }
        unread.forgetTold(guide = true)
        assertTrue("picks any of the options, call ${UnreadNotices.MARK_READ}" in list().getString("do"))
        unread.awaitAnswer()
        unread.heard("coffee")
        val next = confirm()
        assertEquals(listOf("b"), ids)
        assertTrue("What was picked comes before the next one", next.getString("do").startsWith("If the user picked an option"))
        unread.heard("ok")
        assertTrue("Also after the last one", confirm().getString("do").startsWith("If the user picked an option"))
    }

    @Test fun aNoticeThatArrivesWhileTheCallConnectsHasItsTurn() {
        listOf("a", "b").forEach { unread.put(notice(it)) }
        unread.forgetTold(guide = true)
        unread.put(notice("c"))
        val read = mutableListOf(unread.tell().single().text)
        repeat(2) {
            unread.awaitAnswer()
            unread.heard("answer $it")
            read += confirm().getJSONObject("next").getString("text")
        }
        assertEquals(listOf("a", "b", "c"), read)
    }

    private fun list() = unread.listed()

    @Test fun theNumberIsSaidOnlyForSeveralNotices() {
        assertFalse(list().has("opening"))
        unread.put(notice("a"))
        assertTrue("Do not say the number" in list().getString("opening"))
        listOf("b", "c").forEach { unread.put(notice(it)) }
        assertTrue("there are 3 messages" in list().getString("opening"))
        unread.forgetTold(guide = true)
        assertFalse("Its first message has said it", list().has("opening"))
    }

    @Test fun aNoticeThatWasNotConfirmedComesAfterTheNewOnes() {
        unread.put(notice("a"))
        unread.forgetTold(guide = true)
        unread.tell()
        unread.put(notice("b"))
        unread.forgetTold(guide = true)
        assertEquals(listOf("b"), unread.tell().map { it.id })
        unread.heard("ok")
        assertEquals("a", confirm().getJSONObject("next").getString("text"))
        unread.forgetTold()
        assertEquals("A normal call has all", listOf("a"), unread.tell().map { it.id })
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
    private fun offer(approval: () -> Boolean = { false }, whileAsking: () -> Unit = {}): List<String> = runBlocking {
        val log = mutableListOf<String>()
        state.update { it.copy(callPhase = CallPhase.LISTENING) }
        NoticeOffer(
            state, unread, CallSilence(CallSilenceTimer {}),
            ask = { notices, open ->
                log += "ask " + (notices.map { it.id } + listOfNotNull("approval".takeIf { open })).joinToString()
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
            approvalDue = approval,
            approvalTold = { log += "told" },
        ).run()
        log
    }

    /** Runs the start of a call that the device started for the notices. */
    private fun openStartedCall(reply: ReplyLine? = ReplyLine("r", "聞きますか?", done = true)): List<String> = runBlocking {
        val log = mutableListOf<String>()
        state.update { it.copy(callPhase = CallPhase.LISTENING) }
        val began = SpokenReply.now()
        NoticeOffer(
            state, unread, CallSilence(CallSilenceTimer {}),
            ask = { _, _ -> reply.also { log += if (SpokenReply.now() - began < 1_000) "ask at once" else "ask late" } },
            load = { MuseSpeech.Clip(ByteArray(1), null) },
            play = { line, _ ->
                log += "play ${line.id}"
                state.update { it.copy(callPhase = CallPhase.SPEAKING) }
            },
            first = MuseFirst(NoticeOffer.OPERATION, 5_000, { log += if (it) "closed" else "open" }, { log += "ready" }),
        ).run()
        log
    }

    @Test fun aCallForTheNoticesAsksWithoutWaitingForTheUser() {
        unread.put(notice("a"))
        assertEquals(listOf("closed", "ask at once", "play r", "open", "ready"), openStartedCall())
    }

    @Test fun aCallForTheNoticesLetsTheUserTalkIfThereIsNoQuestion() {
        unread.put(notice("a"))
        assertEquals(listOf("closed", "ask at once", "open", "ready"), openStartedCall(reply = null))
        unread.remove(listOf("a"))
        assertEquals("Closed while the call connected", listOf("closed", "open", "ready"), openStartedCall())
    }

    /** Runs the start of a call that the user started with unread notices. Muse needs [replyMs] to reply. */
    private fun openAskedCall(replyMs: Long, reply: ReplyLine? = ReplyLine("r", "聞きますか?", done = true), limitMs: Long = 1_000): List<String> = runBlocking {
        val log = java.util.Collections.synchronizedList(mutableListOf<String>())
        state.update { it.copy(callPhase = CallPhase.THINKING) }
        NoticeOffer(
            state, unread, CallSilence(CallSilenceTimer {}),
            ask = { _, _ ->
                delay(replyMs)
                reply
            },
            load = { MuseSpeech.Clip(ByteArray(1), null) },
            play = { line, _ ->
                log += "play ${line.id}"
                // Longer than the limit, which must not cut the question off.
                delay(1_200)
                state.update { it.copy(callPhase = CallPhase.SPEAKING) }
            },
            first = MuseFirst(NoticeOffer.OPERATION, limitMs, { log += if (it) "closed" else "open" }, { log += "ready" }),
        ).run()
        log.toList()
    }

    @Test fun theUserTalksAfterTheQuestion() {
        unread.put(notice("a"))
        assertEquals(listOf("closed", "play r", "open", "ready"), openAskedCall(replyMs = 100))
        assertEquals(listOf("a"), ids)
    }

    @Test fun theUserTalksIfTheQuestionDoesNotCome() {
        unread.put(notice("a"))
        assertEquals("Too late", listOf("closed", "open", "ready"), openAskedCall(replyMs = 5_000, limitMs = 300))
        assertEquals("No reply", listOf("closed", "open", "ready"), openAskedCall(replyMs = 0, reply = null))
        assertEquals("Muse asks again in the next call", listOf("a"), ids)
    }

    @Test fun asksOnceAndKeepsTheNoticesUnread() {
        listOf("a", "b").forEach { unread.put(notice(it)) }
        assertEquals(listOf("ask a, b", "play r"), offer())
        assertEquals(listOf("a", "b"), ids)
    }

    @Test fun doesNotAskWithoutNotices() = assertEquals(emptyList<String>(), offer())

    @Test fun tellsAboutAnOpenApproval() {
        assertEquals(listOf("ask approval", "told", "play r"), offer({ true }))
        unread.put(notice("a"))
        assertEquals(listOf("ask a, approval", "told", "play r"), offer({ true }))
    }

    @Test fun staysSilentIfTheNoticesWereReadMeanwhile() {
        unread.put(notice("a"))
        assertEquals(listOf("ask a"), offer { unread.markRead(1) })
    }
}
