package jp.nuits.echomuse.phone

import java.time.Duration
import java.time.Instant

/** One of the calls that the iPhone has now. [id] stays the same as long as the call lasts. */
internal data class LiveCall(val id: String, val raw: String, val outgoing: Boolean, val state: Int) {
    /** The log must not hold a number. */
    override fun toString() = "LiveCall(state=$state)"
}

/** Makes an entry for the history out of each call that is over, also of one that waited or was on hold. */
internal class CallWatch {
    private class Going(val call: LiveCall, val begun: Instant, val answered: Boolean)

    private var going = emptyMap<String, Going>()

    /** [calls] are all that there are now. Returns those that have ended since the last time. */
    fun follow(calls: List<LiveCall>, now: Instant): List<PastCall> {
        val before = going
        going = calls.filter { it.state != PhoneCall.ENDED }.associate { call ->
            val known = before[call.id]
            // The number can come after the first ring.
            val raw = call.raw.ifEmpty { known?.call?.raw.orEmpty() }
            call.id to Going(call.copy(raw = raw), known?.begun ?: now, known?.answered == true || call.state in ANSWERED)
        }
        return (before - going.keys).values.map {
            val kind = if (it.call.outgoing) PastCall.Kind.OUTGOING else if (it.answered) PastCall.Kind.INCOMING else PastCall.Kind.MISSED
            PastCall("", it.call.raw, kind, it.begun, it.call.raw)
        }
    }

    private companion object {
        val ANSWERED = setOf(PhoneCall.ACTIVE, PhoneCall.HELD)
    }
}

/**
 * The calls that ended here. Android copies the history of the iPhone only when it connects, so they are missing there until [CallLists] reads it.
 * Only in memory.
 */
internal class EndedCalls {
    private var kept = emptyList<Pair<PastCall, Instant>>()

    @Synchronized
    fun add(call: PastCall, now: Instant = Instant.now()) { kept = (kept + (call to now)).takeLast(MAX) }

    /** The iPhone has told all calls until [time], so those that ended before that are not needed any more. */
    @Synchronized
    fun drop(time: Instant) { kept = kept.filter { it.second > time } }

    /** Android removes its copy once the iPhone is gone, and these go with it. */
    @Synchronized
    fun clear() { kept = emptyList() }

    /** Together with the [copied] ones, newest first and each once. The contacts can arrive after a call, so [name] finds who it was only now. */
    fun with(copied: List<PastCall>, name: (String) -> String = { "" }): List<PastCall> {
        val missing = synchronized(this) { kept }.map { it.first }.filter { call -> copied.none { same(it, call) } }
        if (missing.isEmpty()) return copied
        return (missing.map { it.copy(name = name(it.raw)) } + copied).sortedByDescending { it.time }.take(MAX)
    }

    companion object {
        const val MAX = 50
        /** The iPhone may note another moment of the same call. */
        private val NEAR = Duration.ofMinutes(1)

        private fun same(one: PastCall, other: PastCall) = PhoneBook.key(one.raw) == PhoneBook.key(other.raw) &&
            (one.kind == PastCall.Kind.OUTGOING) == (other.kind == PastCall.Kind.OUTGOING) &&
            Duration.between(one.time, other.time).abs() <= NEAR
    }
}
