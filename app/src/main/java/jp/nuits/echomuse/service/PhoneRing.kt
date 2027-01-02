package jp.nuits.echomuse.service

import jp.nuits.echomuse.audio.EarconPlayer
import jp.nuits.echomuse.phone.PhoneCall

/**
 * When Echo Muse rings for a call of the iPhone. Android does not ring, and the sound that the iPhone may already send
 * is not played before the answer (see [PhoneCall.talksHere]), so this is the only ringtone. See docs/phone-calls.md.
 */
internal class PhoneRing {
    enum class Due {
        /** No call rings, or the user has pressed a button for it. */
        SILENT,
        /** A call rings, but something else comes first. */
        WAIT,
        RING,
    }

    /** What is left of a call of Muse that the ringing call ends. */
    data class Muse(
        /** The microphone still goes to Muse. It must never hear the ringtone. */
        val listens: Boolean = false,
        /** The call has not finished closing yet. */
        val closing: Boolean = false,
        /** The call's volume has not been restored yet. */
        val lowered: Boolean = false,
        /** In how many ms the chime that ends it is over. */
        val chimeMs: Long = 0L,
    )

    /** The user has answered or declined the call that rings. If the iPhone does not follow, that call stays silent. */
    @Volatile private var pressed = false
    /** When the call began to ring. */
    @Volatile private var sinceMs: Long? = null

    /** The user answers or declines. It stops at once, without waiting for the iPhone. */
    fun press() {
        pressed = true
    }

    /** Follows the call on the screen. Once it no longer rings, the next one rings again. */
    fun follow(call: PhoneCall?, nowMs: Long) {
        if (call?.stage != PhoneCall.Stage.RINGING) {
            pressed = false
            sinceMs = null
        } else if (sinceMs == null) sinceMs = nowMs
    }

    /**
     * Whether it rings now. Silent in night mode, as the notice chime, and while a sound for a [disaster] goes first.
     * After a call of Muse, it waits for the end of that call and of its chime, but only [MUSE_MS] from the start of the
     * ringing for a call that is slow to close. It never rings while the microphone goes to Muse.
     */
    fun due(st: EchoMuseUiState, disaster: Boolean, muse: Muse, nowMs: Long): Due {
        if (st.phone?.stage != PhoneCall.Stage.RINGING || pressed) return Due.SILENT
        val rang = nowMs - (sinceMs ?: nowMs)
        return when {
            muse.listens || muse.chimeMs > 0 -> Due.WAIT
            (muse.closing || muse.lowered) && rang < MUSE_MS -> Due.WAIT
            st.nightDimEnabled || disaster -> Due.WAIT
            else -> Due.RING
        }
    }

    companion object {
        const val MUSE_MS = 3_000L
    }
}

/** Plays the ringtone on a thread of its own, once every [CYCLE_MS], while [due] says so. */
internal class Ringer(
    private val due: () -> PhoneRing.Due,
    /** Before each ring. Makes it as loud as Muse's voice. */
    private val prepare: () -> Unit,
    /** True before and false after each ring, so that it does not count as sound in the room. */
    private val ownSound: (Boolean) -> Unit,
    private val play: (wanted: () -> Boolean) -> Unit = EarconPlayer::playRingtone,
) {
    private val lock = Any()
    private var thread: Thread? = null
    private var sounding = false
    @Volatile private var closed = false

    private fun dueNow() = if (closed) PhoneRing.Due.SILENT else due()

    private fun wanted() = dueNow() == PhoneRing.Due.RING

    /** Call whenever what [due] depends on may have changed. */
    fun changed() {
        synchronized(lock) {
            (lock as Object).notifyAll()
            if (thread == null && dueNow() != PhoneRing.Due.SILENT) thread = Thread(::run, "echomuse-ringtone").apply { isDaemon = true; start() }
        }
    }

    /** Returns once it is silent, or after [HUSH_MS]. [due] has to have changed by then. */
    fun hush() {
        synchronized(lock) {
            (lock as Object).notifyAll()
            val until = clock() + HUSH_MS
            while (sounding) {
                val rest = until - clock()
                if (rest <= 0) break
                (lock as Object).wait(rest)
            }
        }
    }

    /** Until [open], when the service stops. */
    fun close() {
        closed = true
        hush()
    }

    fun open() {
        closed = false
        changed()
    }

    private fun run() {
        var next = clock() + LEAD_MS
        try {
            while (true) {
                synchronized(lock) {
                    while (true) {
                        val due = dueNow()
                        if (due == PhoneRing.Due.SILENT) return
                        val rest = next - clock()
                        if (due == PhoneRing.Due.RING && rest <= 0) break
                        // Not all that it waits for tells when it changes, such as the end of a call of Muse.
                        (lock as Object).wait(if (due == PhoneRing.Due.RING) minOf(rest, POLL_MS) else POLL_MS)
                    }
                    sounding = true
                }
                next = clock() + CYCLE_MS
                try {
                    prepare()
                    ownSound(true)
                    try {
                        play(::wanted)
                    } finally {
                        ownSound(false)
                    }
                } finally {
                    synchronized(lock) {
                        sounding = false
                        (lock as Object).notifyAll()
                    }
                }
            }
        } finally {
            synchronized(lock) {
                thread = null
                // It may have been wanted again just before.
                changed()
            }
        }
    }

    private fun clock() = System.nanoTime() / 1_000_000

    companion object {
        /** From the start of one ring to the next. */
        const val CYCLE_MS = 3_000L
        /** Before the first ring, so that the chime at the end of a call of Muse, which follows the call, can begin first. */
        private const val LEAD_MS = 300L
        private const val POLL_MS = 50L
        /** A ring stops within 10 ms. This is for a device that is slow to stop a sound. */
        private const val HUSH_MS = 300L
    }
}
