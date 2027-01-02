package jp.nuits.echomuse.phone

/** A call of the iPhone, as the Echo Show sees it as its hands-free device. */
data class PhoneCall(
    val stage: Stage,
    /** The other end's number, as written for reading. Empty when withheld. */
    val number: String = "",
    /** The name in the contacts of the iPhone. Empty when unknown. */
    val name: String = "",
    /** The sound of the call is here and not on the iPhone. */
    val soundHere: Boolean = false,
    val muted: Boolean = false,
    /** Since when they talk, as [System.nanoTime] in milliseconds, or null before that. */
    val since: Long? = null,
) {
    enum class Stage { RINGING, DIALING, ACTIVE }

    /** For the log, which must not hold a name or a number. */
    override fun toString() = "$stage soundHere=$soundHere muted=$muted number=${number.isNotEmpty()} name=${name.isNotEmpty()}"

    companion object {
        /** Since when they talk in [next], which follows [before]. A pause does not start the time again, but another call does. */
        fun since(before: PhoneCall?, next: PhoneCall, now: Long): Long? =
            before?.takeIf { it.number == next.number }?.since ?: now.takeIf { next.stage == Stage.ACTIVE }

        /** States of BluetoothHeadsetClientCall. */
        const val ACTIVE = 0
        const val HELD = 1
        const val DIALING = 2
        const val ALERTING = 3
        const val INCOMING = 4
        const val ENDED = 7

        /**
         * Which of the calls to show, by their [states], or null without one. A second call that comes in, or one on
         * hold, does not take the place of the one that goes on.
         */
        fun chosen(states: List<Int>): Pair<Int, Stage>? = listOf(
            ACTIVE to Stage.ACTIVE, DIALING to Stage.DIALING, ALERTING to Stage.DIALING, INCOMING to Stage.RINGING,
        ).firstNotNullOfOrNull { (state, stage) -> states.indexOf(state).takeIf { it >= 0 }?.let { it to stage } }

        /**
         * The sound is here while a call rings too, but nobody talks before the answer. For a call that the user makes
         * it is on from the start, because the ringing at the other end is heard.
         */
        fun talksHere(call: PhoneCall?) = call != null && call.soundHere && call.stage != Stage.RINGING
    }
}

/** A call that has just ended, after they talked for [ms]. */
data class PhoneEnded(val name: String, val number: String, val ms: Long) {
    override fun toString() = "PhoneEnded(ms=$ms)"

    companion object {
        /** Null for a call that nobody took. */
        fun of(last: PhoneCall?, now: Long = System.nanoTime() / 1_000_000) =
            last?.since?.let { PhoneEnded(last.name, last.number, maxOf(0L, now - it)) }
    }
}

/**
 * What is known about the number of a caller. The card shows each part only if it is there, and it can change while the phone rings.
 * [verdict] and [detail] do not show for a caller in the contacts.
 */
data class CallerCheck(
    /** Such as イギリスの番号. */
    val country: String = "",
    /** The country stands out in orange, unless the caller is in the contacts. */
    val unusual: Boolean = false,
    val verdict: String = "",
    val tone: Tone = Tone.PLAIN,
    val detail: String = "",
) {
    enum class Tone { PLAIN, KNOWN, WARNING }

    override fun toString() = "CallerCheck(tone=$tone)"
}

/** What the user can do with a call of the iPhone. */
internal interface PhoneActions {
    fun answer()
    fun decline()
    fun hangUp()
    fun mute(on: Boolean)
    fun moveToPhone()
    fun moveHere()
    /** One of 0 to 9, * and #. */
    fun press(key: Char)
}
