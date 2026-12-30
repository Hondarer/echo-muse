package jp.nuits.echomuse.service

import android.content.SharedPreferences
import android.graphics.drawable.Drawable
import jp.nuits.echomuse.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** The kinds of cards on the standby screen, in their order, with the [label] of the settings. The [key] is saved, so it never changes. Those that are not [always] there appear only when there is something to show. */
enum class CardKind(val key: String, val always: Boolean, val label: Int) {
    SUMMARY("summary", true, R.string.card_summary), WEATHER("weather", true, R.string.settings_group_weather),
    DEVICE("device", true, R.string.card_device), ROOM("room", true, R.string.card_room),
    IPHONE("iphone", false, R.string.iphone_summary), RAIN("rain", false, R.string.rain_field), HAZARDS("hazards", false, R.string.card_hazards), NEWS("news", false, R.string.disaster_news),
}

/** What the user chose for the standby cards. It has no effect on warnings that open the screen by themselves. */
data class CardSettings(val enabled: Boolean = false, val seconds: Int = 20, val kinds: Set<CardKind> = CardKind.entries.toSet()) {
    /** How long the screen stays that the user returned to, touched or opened by hand. */
    val restSeconds get() = maxOf(30, 2 * seconds)

    fun save(saved: SharedPreferences) = saved.edit().putBoolean("cards", enabled).putInt("card_seconds", seconds)
        // What is off, so that a kind of a later version starts as on.
        .putStringSet("cards_off", CardKind.entries.filter { it !in kinds }.map { it.key }.toSet()).apply()

    companion object {
        val SECONDS = listOf(10, 20, 30, 60)

        fun load(saved: SharedPreferences): CardSettings {
            val off = saved.getStringSet("cards_off", null).orEmpty()
            return CardSettings(
                saved.getBoolean("cards", false), saved.getInt("card_seconds", 20).takeIf { it in SECONDS } ?: 20,
                CardKind.entries.filter { it.key !in off }.toSet(),
            )
        }
    }
}

/** One card that can be shown now. [name] tells several cards of a kind apart. */
internal class StandbyCard(val kind: CardKind, val name: String = "", val draw: () -> Drawable)

/** Shows the cards of the standby screen one after another. Whenever the user returns to that screen, it first has no card for a while. */
internal class StandbyDeck(
    private val state: MutableStateFlow<EchoMuseUiState>,
    /** All cards that there are now, in the order of [CardKind]. */
    private val cards: (Set<CardKind>) -> List<StandbyCard>,
    private val clock: () -> Long,
) {
    /** Without [cards], only a notice is there. */
    private data class Turn(val settings: CardSettings, val region: Region?, val cards: Boolean)

    private var last: Pair<CardKind, String>? = null
    @Volatile private var until = 0L
    /** The user has just returned, so the screen without a card comes first. */
    private var returned = true
    /** The user goes on to the next card. */
    private val leave = Channel<Unit>(Channel.CONFLATED)

    /** Runs until cancelled. */
    suspend fun run() = state.map { turn(it) }.distinctUntilChanged().collectLatest { turn ->
        if (turn == null) {
            returned = true
            last = null
            state.update { it.copy(standbyCard = null, openNotice = null, cardArrived = false) }
        } else if (!turn.cards) {
            returned = true
            state.update { if (it.cardArrived) it else it.copy(standbyCard = null) }
            rest()
            state.update { it.copy(standbyCard = null, openNotice = null, cardArrived = false) }
        } else {
            if (returned && state.value.let { it.openNotice == null && !it.cardArrived }) until = clock() + turn.settings.restSeconds * 1_000L
            returned = false
            while (true) {
                rest()
                if (!show(turn.settings)) withTimeoutOrNull(EMPTY_MS) { leave.receive() }
            }
        }
    }

    /** Waits for the end of what is shown. A touch in the meantime can move it. */
    private suspend fun rest() {
        while (true) {
            val left = until - clock()
            if (left <= 0) return
            withTimeoutOrNull(left) { leave.receive() }
        }
    }

    /** Null while there are neither cards nor something that was opened or has arrived, or something else is on the screen. */
    private fun turn(st: EchoMuseUiState) =
        if ((visible(st) || st.openNotice != null) && front(st))
            Turn(st.cards, st.weather.region, shown(st)) else null

    private fun front(st: EchoMuseUiState) = st.standbyInFront && st.effectiveStage == ScreenStage.STANDBY && st.suspendedVmId == null

    private suspend fun show(settings: CardSettings): Boolean {
        val all = cards(settings.kinds)
        val (card, picture) = after(all).firstNotNullOfOrNull { card -> draw(card)?.let { card to it } } ?: run {
            if (state.value.let { it.openNotice != null || it.cardArrived } && clock() < until) return true
            state.update { it.copy(standbyCard = null, openNotice = null, cardArrived = false) }
            return false
        }
        currentCoroutineContext().ensureActive()
        // Drawing takes a moment, and the user may have touched the card before.
        if (clock() < until) return true
        last = card.kind to card.name
        until = clock() + settings.seconds * 1_000L
        state.update { if (shown(it)) it.copy(standbyCard = picture, openNotice = null, cardArrived = false) else it }
        return true
    }

    /** All cards, beginning with the one after the last. If that is gone, with the next kind. */
    private fun after(all: List<StandbyCard>): List<StandbyCard> {
        val (kind, name) = last ?: return all
        val at = all.indexOfFirst { it.kind == kind && it.name == name }
        val next = if (at >= 0) at + 1 else all.indexOfFirst { it.kind > kind }.coerceAtLeast(0)
        return all.drop(next) + all.take(next)
    }

    private fun draw(card: StandbyCard): Drawable? = try {
        card.draw()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        CallDiagnostics.record(OPERATION, "failed")
        null
    }

    /** The user touched the card, so it stays as long as one that was opened by hand, also if the touch opens nothing. */
    fun hold() {
        val st = state.value
        if (st.openNotice != null) until = clock() + readingMs(st.openNotice, st.cards)
        else if (st.standbyCard != null) until = clock() + st.cards.restSeconds * 1_000L
    }

    /** Shows what the user opened from a card. The next card is still the one after the last that came by itself. */
    fun open(picture: Drawable) {
        hold()
        state.update { if (it.standbyCard != null) it.copy(standbyCard = picture) else it }
    }

    /** The user wants the screen without a card. It stays as long as whenever they return to it, and then the next card follows. */
    fun putAway() {
        until = clock() + state.value.cards.restSeconds * 1_000L
        state.update { it.copy(standbyCard = null, openNotice = null, cardArrived = false) }
        leave.trySend(Unit)
    }

    /**
     * Shows a card at once that is not in its turn, also while the cards are off, as long as one that was opened by hand.
     * The next card is still the one after the last that came by itself. Returns false if the standby screen is not there or it is night, unless the card is important enough [atNight].
     */
    fun arrive(picture: Drawable, atNight: Boolean = false): Boolean {
        val fits = { st: EchoMuseUiState -> front(st) && (atNight || !st.nightDimEnabled) && st.openNotice == null }
        if (!fits(state.value)) return false
        until = clock() + state.value.cards.restSeconds * 1_000L
        var shown = false
        state.update { st -> fits(st).let { shown = it; if (it) st.copy(standbyCard = picture, cardArrived = true, cardAtNight = atNight) else st } }
        return shown
    }

    /** Shows the whole [notice] in the place of a card, also while the cards are off or at night. */
    fun read(notice: MuseNotice) {
        until = clock() + readingMs(notice, state.value.cards)
        state.update { it.copy(openNotice = notice) }
    }

    /** Returns from the notice to what was there before it, for the time of a card that came by itself. The notice stays unread. */
    fun leaveNotice() {
        val st = state.value
        if (st.openNotice == null) return
        until = clock() + st.cards.seconds * 1_000L
        // The card behind the notice is still the same.
        state.update { it.copy(openNotice = null) }
        leave.trySend(Unit)
    }

    /** Goes on from the last notice to the next card, or to the screen without one. */
    fun endNotices() {
        if (state.value.openNotice == null) return
        until = clock()
        leave.trySend(Unit)
    }

    companion object {
        const val OPERATION = "standby_card"
        /** How many Latin letters are read in a second. A Japanese character takes as long as three of them. */
        private const val LETTERS = 15

        /** As long as a card that was opened by hand, or longer for a long text. */
        internal fun readingMs(notice: MuseNotice, settings: CardSettings) =
            maxOf(settings.restSeconds, notice.text.sumOf { if (it.code < 0x2E80) 1L else 3L }.toInt() / LETTERS) * 1_000L

        private const val EMPTY_MS = 10_000L

        /** What to read once [notice] is done, of all that [wait]. */
        internal fun after(notice: MuseNotice, wait: List<MuseNotice>): MuseNotice? {
            val at = wait.indexOfFirst { it.id == notice.id }
            return if (at < 0) wait.firstOrNull() else wait.getOrNull(at + 1) ?: wait.getOrNull(at - 1)
        }

        /** At night, the large clock takes the place of the cards. */
        fun shown(st: EchoMuseUiState) = st.cards.enabled && !st.nightDimEnabled

        /** Whether the screen has [EchoMuseUiState.standbyCard] on it. */
        fun visible(st: EchoMuseUiState) = shown(st) || st.cardArrived && (st.cardAtNight || !st.nightDimEnabled)
    }
}
