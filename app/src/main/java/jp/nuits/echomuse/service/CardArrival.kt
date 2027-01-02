package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
import jp.nuits.echomuse.audio.DisasterSound
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference

/**
 * Shows a card, such as that of a news flash or an earthquake, as soon as what it is about arrives, whatever the settings for the standby cards are,
 * but in night mode only what is important enough. Where a notice would start a call, so does this, and Muse tells what has arrived. See [NoticeAnnouncer].
 * A card that Muse pins or only shows comes the same way, but it never starts a call. See [pinned] and [once].
 */
internal class CardArrival(
    private val state: StateFlow<EchoMuseUiState>,
    private val inCall: () -> Boolean,
    /** Whether it has been quiet around the device. */
    private val roomQuiet: () -> Boolean,
    /** Shows it on the standby screen, also in night mode if the second value is true. Returns false if that is not possible. */
    private val show: (Drawable, Boolean) -> Boolean,
    private val actions: Actions,
    /** Records why there was a call or not. */
    private val note: (String) -> Unit = {},
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** How long the card on the standby screen still stays. */
    private val leftMs: () -> Long = { 0 },
    private val timing: Timing = Timing(),
) {
    /** What can arrive. Several of one kind get one card and at most one call. */
    class Kind(
        /** For the log. */
        val name: String,
        /** If several kinds wait, the highest comes first. */
        val rank: Int,
        /** For all that arrived. */
        val sound: (List<DisasterEvent>) -> DisasterSound,
        /** Draws the card for all that arrived, or gives null if there is nothing to show any more. */
        val card: (List<DisasterEvent>) -> Drawable?,
        /** What to ask of Muse, given all that arrived, the newest first. Text from outside has to be data in it, and never instructions. */
        val request: (List<DisasterEvent>) -> String,
    )

    /** The last card that Muse has pinned and that was not shown yet. The others only take their turns. */
    private val pinned = AtomicReference<(() -> Drawable?)?>()

    private class Once(val from: Long, val card: () -> Drawable?)

    /** The cards that Muse shows outside a call without a pin. They take no turns, so each has to have its time. */
    private val once = ConcurrentLinkedQueue<Once>()
    /** The last card that has arrived was one of these. */
    private var wasOnce = false

    /** When a card of [once] appears. */
    enum class Appears(val value: String) {
        NOW("now"),
        /** After the cards that came before it. */
        NEXT("after_other_cards"),
        /** After a call, a report on a disaster or the settings. */
        LATER("later"),
        /** Never, because it is night. */
        NIGHT("night_mode"),
        /** Never, because too many wait. */
        TOO_MANY("too_many"),
    }

    interface Actions {
        fun wakeScreen()
        suspend fun chime(sound: DisasterSound)
        /** The sound of a picture that Muse shows. */
        fun pictureSound() = Unit
        /** Gets the words of Muse before the call. Never fails. */
        suspend fun prepare(briefing: DisasterBriefing): CallBriefing.Voice?
        /** Returns false if no call can be started now. */
        fun call(briefing: DisasterBriefing): Boolean
    }

    class Timing(val gatherMs: Long = 2_000L, val afterCallMs: Long = 1_500L)

    /** [late] means that it came while another one was handled or during a call, and then it only has its card. */
    private class Item(val kind: Kind, val event: DisasterEvent, val late: Boolean, val atNight: Boolean)

    private val waiting = ArrayDeque<Item>()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var busy = false

    /** In night mode, nothing happens without [atNight]. With it, all is as by day. */
    fun arrived(kind: Kind, event: DisasterEvent, atNight: Boolean = false) {
        if (state.value.nightDimEnabled && !atNight) return CallDiagnostics.record(OPERATION, "silent")
        synchronized(waiting) {
            if (waiting.size == MAX_WAITING) waiting.removeFirst()
            waiting.addLast(Item(kind, event, busy || inCall() || !state.value.noCall, atNight))
        }
        CallDiagnostics.record(OPERATION, "received")
        signal.trySend(Unit)
    }

    /** Muse has pinned a card, and [card] draws it, or gives null if it is gone by then. In night mode, it only takes its turn later. */
    fun pinned(card: () -> Drawable?) {
        if (state.value.nightDimEnabled) return CallDiagnostics.record(OPERATION, "silent")
        pinned.set(card)
        CallDiagnostics.record(OPERATION, "received")
        signal.trySend(Unit)
    }

    /** Muse shows a card that is not pinned, and [card] draws it, or gives null if it is gone by then. It appears once, after those that came before it. */
    fun once(card: () -> Drawable?): Appears {
        val st = state.value
        val appears = when {
            st.nightDimEnabled -> return Appears.NIGHT.also { CallDiagnostics.record(OPERATION, "silent") }
            once.size >= MAX_WAITING -> return Appears.TOO_MANY.also { CallDiagnostics.record(OPERATION, "too_many") }
            !st.standbyInFront || !idle() -> Appears.LATER
            held() || once.isNotEmpty() || pinned.get() != null || next() != null -> Appears.NEXT
            else -> Appears.NOW
        }
        once.add(Once(clock(), card))
        CallDiagnostics.record(OPERATION, "received")
        signal.trySend(Unit)
        return appears
    }

    /** Forgets the samples that wait. */
    fun clearSamples() {
        synchronized(waiting) { waiting.removeAll { it.event.sample } }
    }

    /** Runs until cancelled. */
    suspend fun run() {
        for (arrival in signal) {
            try {
                // Several can arrive together.
                delay(timing.gatherMs)
                while (true) {
                    val kind = next()
                    if (kind != null) handle(kind)
                    else if (held() && (wasOnce || pinned.get() == null) && (pinned.get() != null || once.isNotEmpty())) {
                        // Something more important can come meanwhile.
                        if (withTimeoutOrNull(CHECK_MS) { signal.receive() } != null) delay(timing.gatherMs)
                    } else if (pinned.get() != null) showPinned()
                    else if (once.isNotEmpty()) showOnce()
                    else break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                CallDiagnostics.record(OPERATION, "failed")
            }
        }
    }

    private fun next() = synchronized(waiting) { waiting.maxByOrNull { it.kind.rank }?.kind }

    /** A card that has arrived is still there. The next one comes a moment before its time is over, so that no other card flashes up between them. */
    private fun held() = state.value.cardArrived && leftMs() > LEAD_MS

    private suspend fun showOnce() {
        val first = once.peek() ?: return
        var waits = false
        try {
            val panel = appear({ false }, first.from) {
                waits = next() != null || pinned.get() != null || held()
                if (waits) null else first.card()
            } ?: return
            wasOnce = state.value.standbyCard === panel
            actions.pictureSound()
        } finally {
            if (!waits) once.remove(first)
        }
    }

    private suspend fun showPinned() {
        var last: (() -> Drawable?)? = null
        val panel = appear({ false }) {
            // Another one can come while this one waits.
            pinned.getAndSet(null)?.let { last = it }
            val reported = next() != null || state.value.let { it.cardArrived && it.standbyCard is DisasterPicture }
            // A report that has just arrived stays. The pinned card then only takes its turn.
            if (reported) null else last?.invoke()
        }
        if (panel != null) actions.pictureSound().also { wasOnce = false } else pinned.set(null)
    }

    private suspend fun handle(kind: Kind) {
        val panel = appear({ events(kind, take = false).any { it.atNight } }) { kind.card(events(kind, take = false).events()) }
        val items = events(kind, take = true)
        if (panel == null || items.isEmpty()) return
        wasOnce = false
        // Before the chime, which the microphone hears, too.
        val quiet = roomQuiet()
        val atNight = items.any { it.atNight }
        val calls = items.any { !it.late } && state.value.mayCallForNotice(atNight) && quiet
        note("${kind.name}_call " + if (calls) "yes" else "no " + (if (items.all { it.late }) "arrived_during_call" else AutoCalls.noticeBlocks(state.value, quiet).filter { it != "night_mode" || !atNight }.joinToString(",").ifEmpty { "other" }))
        val briefing = DisasterBriefing(panel, kind.request(items.events()))
        var called = false
        busy = true
        try {
            coroutineScope {
                val voice = if (calls) async { actions.prepare(briefing) } else null
                briefing.early = voice
                actions.chime(kind.sound(items.events()))
                // The user may have touched the card or started a call, or a report on a disaster may have arrived.
                if (calls && idle() && state.value.mayCallForNotice(atNight) && state.value.standbyCard === panel) {
                    called = actions.call(briefing)
                    if (!called) CallDiagnostics.record(OPERATION, "unavailable")
                    while (inCall()) delay(CHECK_MS)
                }
                voice?.cancel()
            }
        } finally {
            busy = false
        }
        // Without the voice, the card has to do. After the button or a timeout, it is still there.
        if (called && !briefing.heard && !state.value.cardArrived) appear({ atNight }) { kind.card(items.events()) }
    }

    private fun events(kind: Kind, take: Boolean): List<Item> = synchronized(waiting) { waiting.filter { it.kind === kind }.also { if (take) waiting.removeAll(it) } }

    private fun List<Item>.events() = map { it.event }.sortedByDescending { it.reported }

    /** Shows the card once nothing more important is there. Returns null if it is no longer wanted then. */
    private suspend fun appear(mayAtNight: () -> Boolean, from: Long = clock(), card: () -> Drawable?): Drawable? {
        var awake = false
        while (true) {
            while (!free(state.value) || inCall()) {
                state.first(::free)
                // Leaves room for the chime that ends the call.
                delay(timing.afterCallMs)
            }
            val atNight = mayAtNight()
            if (state.value.nightDimEnabled && !atNight || clock() - from > LATEST_MS) {
                CallDiagnostics.record(OPERATION, "skipped")
                return null
            }
            if (!awake) actions.wakeScreen()
            awake = true
            // The settings can be over it.
            if (!state.value.standbyInFront) {
                state.first { it.standbyInFront || !free(it) }
                continue
            }
            val panel = card() ?: return null
            if (show(panel, atNight)) return panel.also { CallDiagnostics.record(OPERATION, "shown") }
            delay(CHECK_MS)
        }
    }

    /** A call, a report on a disaster, a notice that is about to be told or is being read, and the camera come first. */
    private fun free(st: EchoMuseUiState) = st.noCall && !st.wakeTuning && st.alertPanel == null && st.earlyWarning == null &&
        st.callCamera == null && st.heldNotices.isEmpty() && st.openNotice == null

    private fun idle() = !inCall() && free(state.value)

    companion object {
        const val OPERATION = "card.arrival"
        private const val MAX_WAITING = 10
        private const val CHECK_MS = 200L
        private const val LEAD_MS = 500L
        /** Longer than any call. After that, it only takes its turn among the cards. */
        const val LATEST_MS = 30 * 60_000L
    }
}
