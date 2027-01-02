package jp.nuits.echomuse.service

import android.content.SharedPreferences
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import jp.nuits.echomuse.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The kinds of cards on the standby screen, in the order of their turns and of the settings. A card stands below its [parent], the card that its arrow leads to.
 * [title] is that of the card itself, and [shown] tells when there is something to show. The [key] is saved, so it never changes. Only a card without a parent needs an [icon].
 */
enum class CardKind(val key: String, val title: Int, val parent: CardKind? = null, val shown: Int = R.string.cards_always, val icon: Int = 0, val startsOn: Boolean = true) {
    PINNED("pinned", R.string.pinned_title, shown = R.string.cards_pinned, icon = R.drawable.ic_pin),
    SUMMARY("summary", R.string.disaster_summary, icon = R.drawable.ic_cloud),
    WEATHER("weather", R.string.disaster_forecast, SUMMARY),
    RAIN("rain", R.string.rain_title, SUMMARY, R.string.cards_rain),
    TSUNAMI("tsunami", R.string.disaster_tsunami_title, SUMMARY, R.string.cards_tsunami),
    GREAT_QUAKE("great_quake", R.string.cards_great_quake_title, SUMMARY, R.string.cards_great_quake),
    WARNINGS("warnings", R.string.disaster_warnings, SUMMARY, R.string.cards_warnings),
    OUTLOOK("outlook", R.string.disaster_outlook, WARNINGS, R.string.cards_warnings, startsOn = false),
    BULLETINS("bulletins", R.string.disaster_bulletin, SUMMARY, R.string.cards_bulletins),
    FLOOD("flood", R.string.disaster_flood, SUMMARY, R.string.cards_flood),
    TYPHOON("typhoon", R.string.cards_typhoon_title, SUMMARY, R.string.cards_typhoon),
    VOLCANO("volcano", R.string.disaster_volcano_title, SUMMARY, R.string.cards_volcano),
    QUAKE("quake", R.string.disaster_quake, SUMMARY, R.string.cards_quake),
    DEVICE("device", R.string.resource_title, icon = R.drawable.ic_device),
    MEMORY("device_memory", R.string.resource_memory, DEVICE, startsOn = false),
    CPU("device_cpu", R.string.resource_cpu_title, DEVICE, startsOn = false),
    THREADS("device_threads", R.string.resource_threads_title, DEVICE, startsOn = false),
    SPACE("device_space", R.string.resource_device, DEVICE, startsOn = false),
    ROOM("room", R.string.room_title, DEVICE),
    IPHONE("iphone", R.string.iphone_summary, shown = R.string.cards_iphone, icon = R.drawable.ic_handset),
    IPHONE_NOTICES("iphone_notices", R.string.iphone_notices, IPHONE, R.string.cards_iphone_notices, startsOn = false),
    IPHONE_CALLS("iphone_calls", R.string.iphone_calls, IPHONE, R.string.cards_iphone_calls, startsOn = false),
    IPHONE_MESSAGES("iphone_messages", R.string.iphone_messages, IPHONE, R.string.cards_iphone_messages, startsOn = false),
    NEWS("news", R.string.disaster_news, shown = R.string.cards_news, icon = R.drawable.ic_info);

    /** How many cards are above it, up to the one without a parent. */
    val level: Int get() = parent?.let { it.level + 1 } ?: 0
    val root: CardKind get() = parent?.root ?: this
}

/** What the user chose for the standby cards. It has no effect on warnings that open the screen by themselves. */
data class CardSettings(val enabled: Boolean = false, val seconds: Int = 20, val kinds: Set<CardKind> = START) {
    /** How long the screen stays that the user returned to, touched or opened by hand. */
    val restSeconds get() = maxOf(30, 2 * seconds)

    fun save(saved: SharedPreferences) = saved.edit().putBoolean("cards", enabled).putInt("card_seconds", seconds)
        // Only what differs from the start, so that a kind of a later version begins as it should.
        .putStringSet("cards_off", (START - kinds).map { it.key }.toSet())
        .putStringSet("cards_on", (kinds - START).map { it.key }.toSet()).apply()

    companion object {
        val SECONDS = listOf(10, 20, 30, 60)
        private val START = CardKind.entries.filter { it.startsOn }.toSet()
        /** They had one key in common, which can still be saved as off. */
        private const val HAZARDS = "hazards"
        private val OF_HAZARDS = setOf(
            CardKind.TSUNAMI, CardKind.GREAT_QUAKE, CardKind.WARNINGS, CardKind.BULLETINS, CardKind.FLOOD, CardKind.TYPHOON, CardKind.VOLCANO, CardKind.QUAKE,
        )

        fun load(saved: SharedPreferences): CardSettings {
            val off = saved.getStringSet("cards_off", null).orEmpty()
            val on = saved.getStringSet("cards_on", null).orEmpty()
            return CardSettings(
                saved.getBoolean("cards", false), saved.getInt("card_seconds", 20).takeIf { it in SECONDS } ?: 20,
                CardKind.entries.filter { if (it.startsOn) it.key !in off && !(HAZARDS in off && it in OF_HAZARDS) else it.key in on }.toSet(),
            )
        }
    }
}

/** One card that can be shown now. [name] tells several cards of a kind apart. With an [order], the next one follows also when this one is gone. */
internal class StandbyCard(val kind: CardKind, val name: String = "", val order: Long = 0, val draw: () -> Drawable)

/** Shows the cards of the standby screen one after another. Whenever the user returns to that screen, it first has no card for a while. */
internal class StandbyDeck(
    private val state: MutableStateFlow<EchoMuseUiState>,
    /** All cards that there are now, in the order of [CardKind]. */
    private val cards: (Set<CardKind>) -> List<StandbyCard>,
    private val clock: () -> Long,
) {
    /** Without [cards], only a notice is there. */
    private data class Turn(val settings: CardSettings, val region: Region?, val cards: Boolean)

    private var last: StandbyCard? = null
    @Volatile private var until = 0L
    /** The card on the screen if it came in its turn, also while the user is on a page that they opened from it. Null for a card that has no turn, and its pages. */
    private var current: StandbyCard? = null
    /** What [beside] has drawn last. */
    @Volatile private var ahead: Pair<StandbyCard, Drawable>? = null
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
            if (state.value.phoneCard) {
                state.first { !it.phoneCard }
                // The card that was there before the call is there again, and the user should see it.
                until = maxOf(until, clock() + state.value.cards.seconds * 1_000L)
            }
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
        return take(card, picture, settings)
    }

    /** The [card] has its turn now. The time and the swipes of the user come from different threads. */
    @Synchronized private fun take(card: StandbyCard, picture: Drawable, settings: CardSettings): Boolean {
        // Drawing takes a moment, and the user may have touched the card before.
        if (clock() < until) return true
        last = card
        until = clock() + settings.seconds * 1_000L
        current = card
        state.update { if (shown(it)) it.copy(standbyCard = picture, openNotice = null, cardArrived = false) else it }
        return true
    }

    /** All cards, beginning with the one after the last. If that is gone, with the next kind. */
    private fun after(all: List<StandbyCard>): List<StandbyCard> {
        val last = last ?: return all
        val at = all.indexOfFirst { it.kind == last.kind && it.name == last.name }
        val next = if (at >= 0) at + 1 else all.indexOfFirst { it.kind > last.kind || it.kind == last.kind && it.order > last.order }.coerceAtLeast(0)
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

    /** How long what is shown still stays. */
    val leftMs get() = until - clock()

    /**
     * Draws the card whose turn is next for a finger that moves to the left on [from], or the one before if it is not [onward]. On a page that the user opened, they are those beside the card
     * from which it was opened. Beside a card that has no turn are the last one that came in its turn and the one after that. Null if that would be the present card again, or the one from which the user opened the page.
     */
    suspend fun beside(from: Drawable, onward: Boolean): Drawable? {
        val st = state.value
        if (!leadsOn(st, from)) return null
        val here = current
        // The last one is at the end.
        val order = after(cards(st.cards.kinds)).let { if (onward) it else it.reversed() }
        return order.filterNot { it.kind == here?.kind && it.name == here.name }
            .firstNotNullOfOrNull { card -> draw(card)?.takeIf { !looksLike(it, from) }?.let { card to it } }.also { ahead = it }?.second
    }

    /** Never in a call with Muse or on the iPhone, also if it has just begun. */
    private fun leadsOn(st: EchoMuseUiState, from: Drawable) = st.standbyCard === from && shown(st) && front(st) && !st.phoneCard && st.openNotice == null

    /** The user can have opened the page whose turn is next, or it has just arrived. Nothing would seem to happen then. */
    private fun looksLike(card: Drawable, other: Drawable) = card is BitmapDrawable && other is BitmapDrawable && card.javaClass == other.javaClass && card.bitmap.sameAs(other.bitmap)

    /** The user went from the card [from] to [to], which [beside] has drawn. It stays as long as one that was opened by hand, and the others follow it. Returns false if another card has come meanwhile. */
    @Synchronized fun goBeside(from: Drawable, to: Drawable): Boolean {
        val card = ahead?.takeIf { it.second === to }?.first ?: return false
        val st = state.value
        if (!leadsOn(st, from)) return false
        ahead = null
        until = clock()
        take(card, to, st.cards)
        hold()
        return state.value.standbyCard === to
    }

    /**
     * The user wants the cards while there is none: the one whose turn is next, or the last one that came in its turn if it is not [onward]. It stays as long as one that was opened by hand.
     * Returns false if there is none to show, or something else has come meanwhile.
     */
    suspend fun enter(onward: Boolean): Boolean {
        val st = state.value
        if (!plain(st)) return false
        val order = after(cards(st.cards.kinds)).let { if (onward) it else it.reversed() }
        val (card, picture) = order.firstNotNullOfOrNull { card -> draw(card)?.let { card to it } } ?: return false
        return synchronized(this) {
            val now = state.value
            if (!plain(now)) return@synchronized false
            until = clock()
            take(card, picture, now.cards)
            hold()
            state.value.standbyCard === picture
        }
    }

    private fun plain(st: EchoMuseUiState) = st.standbyCard == null && shown(st) && front(st) && !st.phoneCard && st.openNotice == null

    /** The user touched the card, so it stays as long as one that was opened by hand, also if the touch opens nothing. */
    fun hold() {
        val st = state.value
        if (st.openNotice != null) until = clock() + readingMs(st.openNotice, st.cards)
        else if (st.standbyCard != null) until = clock() + st.cards.restSeconds * 1_000L
    }

    /** Shows what the user opened by pressing a part of the card [from]. The next card is still the one after the last that came by itself. */
    fun open(picture: Drawable, from: Drawable? = null) {
        hold()
        if (from != null) (picture as? PagePicture)?.openedFrom(from)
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
        if (shown) current = null
        return shown
    }

    /**
     * The user ended a call with the button, or it ended by itself, while it showed [picture]. If that is a card, it stays on the standby screen as long as one that was opened by hand,
     * also while the cards are off or at night. [ended] is the state after the call, and the card is in it from the start, so that the plain screen does not flash up.
     * The report that led to the call would cover it, so that one goes.
     */
    fun keep(ended: EchoMuseUiState, picture: Drawable?): EchoMuseUiState {
        // A photo opens in the same place, but it is not a card.
        if (picture !is ExplainedPicture) return ended
        until = clock() + ended.cards.restSeconds * 1_000L
        current = null
        return ended.copy(alertPanel = null, standbyCard = picture, openNotice = null, cardArrived = true, cardAtNight = ended.nightDimEnabled)
    }

    /**
     * The user pressed a part of [pressed] in a call, and the call ended before the [picture] for it was there.
     * It follows if that card has stayed, see [keep]. Returns false if not.
     */
    fun follow(pressed: Drawable?, picture: Drawable): Boolean {
        if (pressed == null || state.value.standbyCard !== pressed) return false
        open(picture, pressed)
        return true
    }

    /** The card on the screen no longer exists, so the next one comes at once, or the screen without one. */
    fun leaveCard() {
        until = clock()
        leave.trySend(Unit)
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
