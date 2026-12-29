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
) {
    enum class Stage { RINGING, DIALING, ACTIVE }

    /** For the log, which must not hold a name or a number. */
    override fun toString() = "$stage soundHere=$soundHere muted=$muted number=${number.isNotEmpty()} name=${name.isNotEmpty()}"

    companion object {
        /** States of BluetoothHeadsetClientCall. */
        const val ACTIVE = 0
        const val DIALING = 2
        const val ALERTING = 3
        const val INCOMING = 4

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
