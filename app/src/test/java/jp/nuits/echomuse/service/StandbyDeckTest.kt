package jp.nuits.echomuse.service

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.drawable.Drawable
import jp.nuits.echomuse.phone.PhoneCall
import jp.nuits.echomuse.phone.PhoneEnded
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch

class StandbyDeckTest {
    private class Card(name: String) : Picture(name), ExplainedPicture {
        override fun facts(japanese: Boolean) = JSONObject()
    }

    private open class Picture(val name: String) : Drawable() {
        override fun draw(canvas: Canvas) = Unit
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = 0
    }

    private val state = MutableStateFlow(EchoMuseUiState(hasSdkToken = true, isPaired = true, standbyInFront = true, cards = CardSettings(enabled = true, seconds = 10)))
    private var order = emptyMap<String, Long>()
    private var there = listOf(CardKind.SUMMARY to "", CardKind.WEATHER to "")
    private var broken = emptySet<CardKind>()
    // The time stands still unless the test moves it on. Waiting for less than a turn takes no real time.
    @Volatile private var now = 0L
    /** Runs before a card is drawn, on the thread that draws it. */
    @Volatile private var drawing: (CardKind) -> Unit = {}
    private val deck = StandbyDeck(state, { kinds ->
        there.filter { it.first in kinds }.map { (kind, name) -> StandbyCard(kind, name, order[name] ?: 0) { drawing(kind); check(kind !in broken); Picture(kind.key + name) } }
    }, { now })
    private val shown get() = (state.value.standbyCard as Picture?)?.name

    /** Runs the deck until it waits, with the clock [ms] later. */
    private suspend fun after(ms: Long): String? {
        now += ms
        // A new collector looks at the clock at once.
        lateinit var name: Array<String?>
        kotlinx.coroutines.coroutineScope {
            val running = launch { deck.run() }
            delay(30)
            name = arrayOf(shown)
            running.cancel()
        }
        return name[0]
    }

    @Test fun showsTheCardsInTurn() = runBlocking {
        assertNull(after(0))
        assertEquals("summary", after(30_000))
        assertEquals("summary", after(9_000))
        assertEquals("weather", after(1_000))
        // Bulletins come between the others, and each has its own turn.
        there = listOf(CardKind.SUMMARY to "", CardKind.WEATHER to "", CardKind.BULLETINS to "tornado", CardKind.BULLETINS to "rain")
        assertEquals("bulletinstornado", after(10_000))
        assertEquals("bulletinsrain", after(10_000))
        // When the last one is gone, it goes on behind it.
        there = listOf(CardKind.SUMMARY to "", CardKind.NEWS to "")
        assertEquals("news", after(10_000))
        assertEquals("summary", after(10_000))
    }

    @Test fun theNextPinnedCardFollowsOneThatIsGone() = runBlocking {
        order = mapOf("b" to 1, "a" to 2, "c" to 3)
        there = listOf(CardKind.PINNED to "b", CardKind.PINNED to "a", CardKind.PINNED to "c", CardKind.SUMMARY to "")
        assertNull(after(0))
        assertEquals("pinnedb", after(30_000))
        assertEquals("pinneda", after(10_000))
        there = listOf(CardKind.PINNED to "b", CardKind.PINNED to "c", CardKind.SUMMARY to "")
        // The user took it off, so nobody has to wait.
        deck.leaveCard()
        assertEquals("pinnedc", after(0))
        assertEquals("summary", after(10_000))
    }

    @Test fun aCardWhosePinTheUserTouchedStays() = runBlocking {
        there = listOf(CardKind.PINNED to "a", CardKind.SUMMARY to "")
        assertNull(after(0))
        assertEquals("pinneda", after(30_000))
        // Taken off 5 seconds later, and pinned again 20 seconds after that. Each touch counts from the start.
        now += 5_000
        deck.hold()
        there = listOf(CardKind.SUMMARY to "")
        assertEquals("pinneda", after(20_000))
        deck.hold()
        assertEquals("pinneda", after(29_000))
        assertEquals("summary", after(1_000))
        // With slow cards, it is twice the time of a card. It stays as well if it was the last one.
        state.update { it.copy(cards = it.cards.copy(seconds = 20)) }
        deck.hold()
        there = emptyList()
        assertEquals("summary", after(39_000))
        assertNull(after(1_000))
    }

    @Test fun everyCardStandsBelowItsParent() {
        assertEquals(CardKind.entries.size, CardKind.entries.map { it.key }.toSet().size)
        for (kind in CardKind.entries) {
            assertEquals(kind.name, kind.parent == null, kind.icon != 0)
            // Those of a summary are in one piece, and the parent comes first.
            if (kind.parent != null) assertTrue(kind.name, kind.parent!! < kind && CardKind.entries[kind.ordinal - 1].root == kind.root)
        }
    }

    @Test fun theSameCardIsThereAfterACallOfTheIphone() = runBlocking {
        assertNull(after(0))
        assertEquals("summary", after(30_000))
        // The call is still there after the turn of the card, and it ends while the deck waits.
        state.update { it.copy(phone = PhoneCall(PhoneCall.Stage.ACTIVE)) }
        assertEquals("summary", after(60_000))
        val running = launch { deck.run() }
        delay(30)
        now += 60_000
        state.update { it.copy(phone = null, phoneEnded = PhoneEnded("", "", 1)) }
        delay(30)
        state.update { it.copy(phoneEnded = null) }
        delay(30)
        running.cancel()
        assertEquals("summary", shown)
        assertEquals("summary", after(9_000))
        assertEquals("weather", after(1_000))
    }

    @Test fun leavesOutWhatIsOffOrFails() = runBlocking {
        broken = setOf(CardKind.SUMMARY)
        assertNull(after(0))
        assertEquals("weather", after(30_000))
        state.update { it.copy(cards = it.cards.copy(kinds = setOf(CardKind.SUMMARY))) }
        assertNull(after(10_000))
    }

    @Test fun whatTheUserOpensStaysLongerButKeepsTheOrder() = runBlocking {
        assertNull(after(0))
        assertEquals("summary", after(30_000))
        assertEquals("summary", after(9_000))
        // A touch that opens nothing keeps the card as long.
        deck.hold()
        assertEquals("summary", after(29_000))
        deck.hold()
        assertEquals("summary", after(29_000))
        // Even if it is the picture of a later card.
        deck.open(Picture("weather by hand"))
        assertEquals("weather by hand", after(29_000))
        deck.hold()
        assertEquals("weather by hand", after(29_000))
        assertEquals("weather", after(1_000))
        assertEquals("weather", after(9_000))
        assertEquals("summary", after(1_000))
        deck.open(Picture("not a card"))
        assertEquals("not a card", after(29_000))
        assertEquals("weather", after(1_000))
    }

    private suspend fun swipe(): Boolean {
        val from = state.value.standbyCard!!
        return deck.beside(from, onward = true)?.let { deck.goBeside(from, it) } == true
    }

    /** The screen without a card has no [from]. */
    private suspend fun swipeFromPlain(onward: Boolean) = deck.beside(null, onward)?.let { deck.goBeside(null, it) } == true

    @Test fun aSwipeLeadsToTheNextCard() = runBlocking {
        there = listOf(CardKind.SUMMARY to "", CardKind.WEATHER to "", CardKind.NEWS to "")
        broken = setOf(CardKind.WEATHER)
        assertNull(after(0))
        assertEquals("summary", after(30_000))
        assertTrue(swipe())
        assertEquals("what fails is left out", "news", shown)
        // It stays as long as a touched one, and the others follow it.
        assertEquals("news", after(29_000))
        assertEquals("summary", after(1_000))
        assertEquals("summary", after(9_000))
        broken = emptySet()
        assertEquals("weather", after(1_000))
        assertTrue(swipe())
        assertTrue(swipe())
        assertEquals("summary", shown)
        // What the user changed within the card does not count as another one.
        deck.open(Picture("summary later"), state.value.standbyCard)
        there = listOf(CardKind.SUMMARY to "")
        assertFalse(swipe())
        assertEquals("summary later", shown)
    }

    @Test fun aSwipeLeadsOnFromWhatArrived() = runBlocking {
        there = listOf(CardKind.SUMMARY to "")
        assertNull(after(0))
        assertEquals("summary", after(30_000))
        deck.arrive(Picture("news"))
        assertTrue(swipe())
        assertEquals("summary", shown)
        assertFalse(state.value.cardArrived)
        // Not while the cards are off.
        state.update { it.copy(cards = it.cards.copy(enabled = false)) }
        deck.arrive(Picture("news"))
        assertFalse(swipe())
        assertEquals("news", shown)
    }

    @Test fun aSwipeLeadsFromThePlainScreenToTheCards() = runBlocking {
        there = listOf(CardKind.SUMMARY to "", CardKind.WEATHER to "", CardKind.NEWS to "")
        assertNull(after(0))
        // The screen has just come, so nothing has had its turn.
        assertTrue(swipeFromPlain(onward = true))
        assertEquals("summary", after(29_000))
        assertEquals("weather", after(1_000))
        deck.putAway()
        assertNull(after(0))
        assertTrue(swipeFromPlain(onward = false))
        assertEquals("the last one is there again", "weather", after(29_000))
        assertFalse("there is a card", swipeFromPlain(onward = true))
        deck.putAway()
        assertTrue(swipeFromPlain(onward = true))
        assertEquals("news", after(29_000))
        assertEquals("summary", after(1_000))
        // Neither without a card, nor at night, in a call, or with the cards off.
        deck.putAway()
        val plain = state.value
        for (st in listOf(
            plain.copy(nightDimEnabled = true), plain.copy(cards = plain.cards.copy(enabled = false)), plain.copy(callPhase = CallPhase.LISTENING),
            plain.copy(phone = PhoneCall(PhoneCall.Stage.ACTIVE)), plain.copy(openNotice = notice), plain.copy(cards = plain.cards.copy(kinds = emptySet())),
        )) {
            state.value = st
            assertFalse(swipeFromPlain(onward = true))
            assertFalse(swipeFromPlain(onward = false))
            assertNull(shown)
        }
        // It begins while the finger is on the screen.
        for (st in listOf(
            plain.copy(nightDimEnabled = true), plain.copy(cards = plain.cards.copy(enabled = false)), plain.copy(callPhase = CallPhase.LISTENING),
            plain.copy(phone = PhoneCall(PhoneCall.Stage.ACTIVE)), plain.copy(openNotice = notice),
        )) {
            state.value = plain
            val to = deck.beside(null, onward = true)!!
            state.value = st
            assertFalse(deck.goBeside(null, to))
            assertNull(shown)
        }
        // A card that came meanwhile is not covered.
        state.value = plain
        val to = deck.beside(null, onward = true)!!
        deck.arrive(Picture("news"))
        assertFalse(deck.goBeside(null, to))
        assertEquals("news", shown)
    }

    /** A short flick asks for the next card, which takes long, and a swipe to the other side then brings the card before. */
    @Test fun aLookThatWasCalledOffLeavesTheCardOfTheNewerOne() = runBlocking {
        val started = CountDownLatch(1)
        val gate = CountDownLatch(1)
        drawing = { if (it == CardKind.SUMMARY) { started.countDown(); gate.await() } }
        val older = launch(Dispatchers.IO) { deck.beside(null, onward = true) }
        started.await()
        older.cancel()
        val to = deck.beside(null, onward = false)!!
        gate.countDown()
        older.join()
        assertTrue(deck.goBeside(null, to))
        assertEquals("weather", shown)
    }

    @Test fun aSwipeDoesNotLeadOnInACall() = runBlocking {
        assertNull(after(0))
        assertEquals("summary", after(30_000))
        val plain = state.value
        val from = plain.standbyCard!!
        for (call in listOf(
            plain.copy(callPhase = CallPhase.LISTENING), plain.copy(phone = PhoneCall(PhoneCall.Stage.RINGING)), plain.copy(phone = PhoneCall(PhoneCall.Stage.ACTIVE)),
            plain.copy(phoneEnded = PhoneEnded("", "", 1)), plain.copy(openNotice = notice),
        )) {
            state.value = plain
            val to = deck.beside(from, onward = true)!!
            // It begins while the finger is on the card, or was there before.
            state.value = call
            assertFalse(deck.goBeside(from, to))
            assertNull(deck.beside(from, onward = true))
            assertNull(deck.beside(from, onward = false))
            assertEquals("summary", shown)
        }
    }

    @Test fun aSwipeDoesNotCoverWhatHasComeMeanwhile() = runBlocking {
        assertNull(after(0))
        assertEquals("summary", after(30_000))
        val from = state.value.standbyCard!!
        val to = deck.beside(from, onward = true)!!
        deck.arrive(Picture("news"))
        assertFalse(deck.goBeside(from, to))
        assertEquals("news", shown)
        assertNull(deck.beside(from, onward = true))
    }

    @Test fun returnsToTheOnlyCard() = runBlocking {
        state.update { it.copy(cards = it.cards.copy(kinds = setOf(CardKind.SUMMARY))) }
        assertNull(after(0))
        assertEquals("summary", after(30_000))
        assertEquals("summary", after(10_000))
        deck.open(Picture("weather by hand"))
        assertEquals("weather by hand", after(29_000))
        assertEquals("summary", after(1_000))
        assertEquals("summary", after(10_000))
    }

    @Test fun restsForTwiceTheTimeOfACard() {
        assertEquals(listOf(30, 40, 60, 120), CardSettings.SECONDS.map { CardSettings(seconds = it).restSeconds })
    }

    @Test fun beginsAgainWithoutACard() = runBlocking {
        val away = listOf<Pair<(EchoMuseUiState) -> EchoMuseUiState, (EchoMuseUiState) -> EchoMuseUiState>>(
            { st: EchoMuseUiState -> st.copy(callPhase = CallPhase.LISTENING) } to { it.copy(callPhase = CallPhase.IDLE) },
            // The settings, or another app.
            { st: EchoMuseUiState -> st.copy(standbyInFront = false) } to { it.copy(standbyInFront = true) },
            { st: EchoMuseUiState -> st.copy(nightDimEnabled = true) } to { it.copy(nightDimEnabled = false) },
        )
        for ((leave, comeBack) in away) {
            assertNull(after(0))
            assertEquals("summary", after(30_000))
            assertEquals("weather", after(10_000))
            state.update(leave)
            assertNull(after(60_000))
            // What was asked for before comes too late.
            deck.open(Picture("late"))
            assertNull(shown)
            state.update(comeBack)
            assertNull(after(0))
            assertNull(after(29_000))
            assertEquals("summary", after(1_000))
            state.update(leave)
            after(0)
            state.update(comeBack)
        }
        state.update { it.copy(cards = CardSettings(enabled = false)) }
        assertNull(after(10_000))
    }

    private val notice = MuseNotice("1", "そろそろ出かける時間だよ。", java.time.LocalDateTime.of(2026, 12, 30, 9, 0))

    @Test fun anOpenNoticeStaysLikeACardOpenedByHand() = runBlocking {
        assertNull(after(0))
        assertEquals("summary", after(30_000))
        deck.read(notice)
        after(29_000)
        assertEquals(notice, state.value.openNotice)
        deck.hold()
        after(29_000)
        assertEquals(notice, state.value.openNotice)
        // The next card follows at once.
        assertEquals("weather", after(1_000))
        assertNull(state.value.openNotice)
        // So it does after the last one was confirmed.
        deck.read(notice)
        after(1_000)
        assertEquals(notice, state.value.openNotice)
        deck.endNotices()
        assertEquals("summary", after(0))
        assertNull(state.value.openNotice)
    }

    @Test fun backLeadsToWhatWasThereBefore() = runBlocking {
        // The screen without a card, for the time of a card.
        assertNull(after(0))
        assertNull(after(25_000))
        deck.read(notice)
        assertNull(after(20_000))
        // Another notice does not change where it leads.
        deck.read(notice.copy(id = "2"))
        assertNull(after(20_000))
        deck.leaveNotice()
        assertNull(state.value.openNotice)
        assertNull(after(9_000))
        assertEquals("summary", after(1_000))
        // A card, also if it is at its end.
        assertEquals("summary", after(9_000))
        deck.read(notice)
        assertEquals("summary", after(29_000))
        assertEquals(notice, state.value.openNotice)
        deck.leaveNotice()
        assertNull(state.value.openNotice)
        assertEquals("summary", after(9_000))
        assertEquals("weather", after(1_000))
        // What the user had opened from a card.
        deck.open(Picture("rain by hand"))
        deck.read(notice)
        after(1_000)
        deck.leaveNotice()
        assertEquals("rain by hand", after(9_000))
        assertEquals("summary", after(1_000))
        // Without cards, and at night.
        for (st in listOf(state.value.copy(cards = CardSettings(enabled = false)), state.value.copy(nightDimEnabled = true))) {
            state.value = st
            assertNull(after(0))
            deck.read(notice)
            after(1_000)
            deck.leaveNotice()
            assertNull(after(60_000))
            assertNull(state.value.openNotice)
        }
    }

    @Test fun theClockLeadsToTheScreenWithoutACard() = runBlocking {
        after(0)
        assertEquals("summary", after(30_000))
        now += 1_000
        // It is gone at once, for twice the time of a card but at least 30 seconds. The cards go on with the next one.
        deck.putAway()
        assertNull(shown)
        assertNull(after(29_000))
        assertEquals("weather", after(1_000))
        state.update { it.copy(cards = CardSettings(enabled = true, seconds = 60)) }
        deck.putAway()
        assertNull(after(119_000))
        assertEquals("summary", after(1_000))
        // The same with an open notice, which stays unread.
        deck.read(notice)
        deck.putAway()
        assertNull(state.value.openNotice)
        assertNull(after(119_000))
        assertEquals("weather", after(1_000))
    }

    @Test fun whatArrivesShowsAtOnceAndKeepsTheOrder() = runBlocking {
        assertNull(after(0))
        assertEquals("summary", after(30_000))
        assertEquals("summary", after(5_000))
        assertTrue(deck.arrive(Picture("news")))
        assertEquals("news", after(29_000))
        assertEquals("weather", after(1_000))
        // While the cards are off, the plain screen follows.
        state.update { it.copy(cards = CardSettings(enabled = false, seconds = 20)) }
        assertNull(after(0))
        assertTrue(deck.arrive(Picture("news")))
        assertEquals("news", after(0))
        assertTrue(StandbyDeck.visible(state.value))
        // An arrow of the card.
        deck.open(Picture("older news"))
        assertEquals("older news", after(39_000))
        assertNull(after(1_000))
        assertFalse(state.value.cardArrived)
        deck.arrive(Picture("news"))
        deck.putAway()
        assertNull(after(0))
        assertFalse(state.value.cardArrived)
    }

    @Test fun theCardOfACallStays() = runBlocking {
        val plain = state.value
        val off = plain.copy(cards = CardSettings(enabled = false, seconds = 10))
        for ((st, next) in listOf(plain to "summary", off to null, plain.copy(nightDimEnabled = true) to null)) {
            // Muse explains a report.
            state.value = st.copy(callPhase = CallPhase.SPEAKING, alertPanel = Card("quake"))
            assertNull(after(0))
            state.update { deck.keep(it.copy(callPhase = CallPhase.IDLE), Card("quake")) }
            assertTrue(StandbyDeck.visible(state.value))
            assertEquals("quake", after(0))
            // The user goes on to another card.
            deck.open(Card("summary of the call"))
            assertEquals("summary of the call", after(29_000))
            assertEquals(next, after(1_000))
            assertFalse(state.value.cardArrived)
        }
    }

    @Test fun whatWasPressedInTheCallFollows() = runBlocking {
        val card = Card("rain now")
        state.update { deck.keep(it, card) }
        assertEquals("rain now", after(0))
        assertTrue(deck.follow(card, Card("rain later")))
        assertEquals("rain later", after(29_000))
        // Another card has come, or none has stayed.
        assertFalse(deck.follow(card, Card("too late")))
        assertFalse(deck.follow(null, Card("too late")))
        assertEquals("rain later", after(0))
    }

    @Test fun aPhotoOfACallDoesNotStay() {
        assertEquals(state.value, deck.keep(state.value, Picture("photo")))
        assertEquals(state.value, deck.keep(state.value, null))
    }

    @Test fun whatArrivesDoesNotCoverWhatIsMoreImportant() = runBlocking {
        val plain = state.value
        for (st in listOf(plain.copy(nightDimEnabled = true), plain.copy(standbyInFront = false), plain.copy(callPhase = CallPhase.LISTENING), plain.copy(openNotice = notice))) {
            state.value = st
            assertFalse(deck.arrive(Picture("news")))
            assertNull(shown)
        }
        state.value = plain
        deck.arrive(Picture("news"))
        state.update { it.copy(nightDimEnabled = true) }
        assertFalse(StandbyDeck.visible(state.value))
        assertNull(after(0))
        assertFalse(state.value.cardArrived)
        assertTrue(deck.arrive(Picture("strong"), atNight = true))
        assertEquals("strong", after(29_000))
        assertTrue(StandbyDeck.visible(state.value))
        assertNull(after(1_000))
        assertFalse(StandbyDeck.visible(state.value))
    }

    @Test fun confirmingDoesNotWaitForTheEnd() = runBlocking {
        val running = launch { deck.run() }
        delay(30)
        deck.read(notice)
        delay(30)
        assertEquals(notice, state.value.openNotice)
        deck.endNotices()
        delay(30)
        assertNull(state.value.openNotice)
        assertEquals("summary", shown)
        running.cancel()
    }

    @Test fun withoutCardsANoticeLeadsBackToThePlainScreen() = runBlocking {
        for (st in listOf(state.value.copy(cards = CardSettings(enabled = false)), state.value.copy(nightDimEnabled = true))) {
            state.value = st
            assertNull(after(0))
            deck.read(notice)
            after(29_000)
            assertEquals(notice, state.value.openNotice)
            after(31_000)
            assertNull(state.value.openNotice)
            assertNull(shown)
        }
        // Also if there is no card to show.
        state.update { it.copy(nightDimEnabled = false, cards = CardSettings(enabled = true, seconds = 10)) }
        there = emptyList()
        deck.read(notice)
        assertNull(after(30_000))
        assertNull(state.value.openNotice)
    }

    @Test fun aCallClosesTheNotice() = runBlocking {
        deck.read(notice)
        after(1_000)
        state.update { it.copy(callPhase = CallPhase.LISTENING) }
        after(0)
        assertNull(state.value.openNotice)
    }

    @Test fun aLongNoticeStaysLonger() {
        val settings = CardSettings(seconds = 20)
        assertEquals(40_000, StandbyDeck.readingMs(notice, settings))
        assertEquals(60_000, StandbyDeck.readingMs(notice.copy(text = "あ".repeat(300)), settings))
        assertEquals(60_000, StandbyDeck.readingMs(notice.copy(text = "a".repeat(900)), settings))
    }

    @Test fun theNextNoticeFollowsAConfirmedOne() {
        val (a, b, c) = listOf("a", "b", "c").map { notice.copy(id = it) }
        assertEquals(b, StandbyDeck.after(a, listOf(a, b, c)))
        assertEquals(c, StandbyDeck.after(b, listOf(a, b, c)))
        assertEquals(b, StandbyDeck.after(c, listOf(a, b, c)))
        assertNull(StandbyDeck.after(a, listOf(a)))
        assertEquals(b, StandbyDeck.after(a, listOf(b, c)))
    }
}
