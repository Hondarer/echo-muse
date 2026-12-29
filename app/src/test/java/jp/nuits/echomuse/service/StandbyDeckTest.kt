package jp.nuits.echomuse.service

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.drawable.Drawable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StandbyDeckTest {
    private class Picture(val name: String) : Drawable() {
        override fun draw(canvas: Canvas) = Unit
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = 0
    }

    private val state = MutableStateFlow(EchoMuseUiState(hasSdkToken = true, isPaired = true, standbyInFront = true, cards = CardSettings(enabled = true, seconds = 10)))
    private var there = listOf(CardKind.SUMMARY to "", CardKind.WEATHER to "")
    private var broken = emptySet<CardKind>()
    // The time stands still unless the test moves it on. Waiting for less than a turn takes no real time.
    @Volatile private var now = 0L
    private val deck = StandbyDeck(state, { kinds ->
        there.filter { it.first in kinds }.map { (kind, name) -> StandbyCard(kind, name) { check(kind !in broken); Picture(kind.key + name) } }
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
        // Hazards come between the others, and each has its own turn.
        there = listOf(CardKind.SUMMARY to "", CardKind.WEATHER to "", CardKind.HAZARDS to "warnings", CardKind.HAZARDS to "earthquake")
        assertEquals("hazardswarnings", after(10_000))
        assertEquals("hazardsearthquake", after(10_000))
        // When the last one is gone, it goes on behind it.
        there = listOf(CardKind.SUMMARY to "", CardKind.NEWS to "")
        assertEquals("news", after(10_000))
        assertEquals("summary", after(10_000))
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
        // A touch that opens nothing.
        deck.hold()
        assertEquals("summary", after(9_000))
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
}
