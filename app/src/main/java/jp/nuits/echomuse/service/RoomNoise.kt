package jp.nuits.echomuse.service

/**
 * How loud it was around the device lately, from the sound in which it listens for the wake word.
 * Keeps levels only, never sound. The levels are those of the microphone and not decibels.
 */
internal class RoomNoise {
    private class Frame(val atMs: Long, val durationMs: Int, val rms: Int)

    private val frames = ArrayDeque<Frame>()
    private var sinceMs: Long? = null
    /** A sound that goes on, such as that of a television, even if it is much lower than speech close by. */
    @get:Synchronized
    var ongoing = false
        private set
    private var checkedMs: Long? = null
    /** When a sound was last found to go on. */
    private var ongoingMs: Long? = null

    /** The median at which a sound goes on. The user can change it. */
    @get:Synchronized
    var ongoingFrom = ONGOING_FROM_RMS
        @Synchronized set(value) {
            if (field == value) return
            field = value
            // What it is now depends on the new level alone.
            ongoing = sinceMs != null && share(levels(), 50) >= value
            ongoingMs = if (ongoing) frames.last().atMs else null
        }

    /** How long it has to be quiet before a call. The user can change it. */
    @get:Synchronized @set:Synchronized
    var quietMs = WINDOW_MS

    /** While the device itself speaks, time stands still here: that says nothing about the room, and what it was like before still counts. */
    private var ownSounds = 0
    private var skippedMs = 0L
    private var heldMs = Long.MIN_VALUE
    private var resumeMs = Long.MIN_VALUE

    private fun time(nowMs: Long) = if (ownSounds > 0) heldMs else maxOf(heldMs, nowMs - skippedMs)

    @Synchronized
    fun beginOwnSound(nowMs: Long) {
        heldMs = time(nowMs)
        ownSounds++
    }

    @Synchronized
    fun endOwnSound(nowMs: Long) {
        if (--ownSounds > 0) return
        // The last of it is still in the room and in the buffer of the microphone.
        resumeMs = nowMs + OWN_TAIL_MS
        skippedMs = resumeMs - heldMs
    }

    @Synchronized
    fun hear(rms: Int, durationMs: Int, atMs: Long) {
        if (ownSounds > 0 || atMs < resumeMs) return
        val nowMs = time(atMs)
        if (frames.lastOrNull().let { it != null && nowMs - it.atMs > GAP_MS }) forget()
        if (sinceMs == null) sinceMs = nowMs
        frames.addLast(Frame(nowMs, durationMs, rms))
        while (nowMs - frames.first().atMs > KEEP_MS) frames.removeFirst()
        if (checkedMs.let { it == null || nowMs - it >= CHECK_MS } && heardFor(nowMs, HALF_WINDOW_MS)) {
            checkedMs = nowMs
            // It ends at a lower level than it begins, so that a sound in between does not switch back and forth.
            ongoing = share(levels(), 50) >= if (ongoing) ongoingFrom - ONGOING_BAND_RMS else ongoingFrom
            if (ongoing) ongoingMs = nowMs
        }
    }

    private fun heardFor(nowMs: Long, periodMs: Long) = sinceMs?.let { nowMs - it >= periodMs } == true

    /** Those of the last 30 seconds, whatever [quietMs] is: fewer would let a pause in a video count as its end. */
    private fun levels() = frames.last().atMs.let { end -> frames.filter { end - it.atMs <= WINDOW_MS }.map { it.rms }.sorted() }

    private fun share(levels: List<Int>, percent: Int) = levels[levels.size * percent / 100]

    /** Call while the sound says nothing about the room: during a call, and while the microphone is off. */
    @Synchronized
    fun forget() {
        frames.clear()
        sinceMs = null
        ongoing = false
        checkedMs = null
        ongoingMs = null
    }

    /** Whether the device has listened for all of the last [quietMs] and heard no more than a few short noises, and no sound that goes on. */
    @Synchronized
    fun quiet(nowMs: Long): Boolean = quiet(time(nowMs), quietMs)

    private fun quiet(nowMs: Long, periodMs: Long) = heardFor(nowMs, periodMs) && !ongoing && nowMs - frames.last().atMs <= GAP_MS &&
        // The median falls only when half of its time is over.
        ongoingMs.let { it == null || nowMs - it >= periodMs - HALF_WINDOW_MS } &&
        noises(nowMs, periodMs).none { it.lastedMs > SHORT_NOISE_MS } && fewNoises(nowMs, periodMs)

    /** A longer time allows no more noise at once, and a shorter one less of it. */
    private fun fewNoises(nowMs: Long, periodMs: Long): Boolean {
        val spanMs = minOf(periodMs, WINDOW_MS)
        val loud = ArrayDeque<Frame>()
        var sumMs = 0
        for (frame in frames) {
            if (frame.rms < LOUD_RMS || nowMs - frame.atMs > periodMs) continue
            loud.addLast(frame)
            sumMs += frame.durationMs
            while (frame.atMs - loud.first().atMs > spanMs) sumMs -= loud.removeFirst().durationMs
            if (sumMs > ALL_NOISE_MS * spanMs / WINDOW_MS) return false
        }
        return true
    }

    /** [lastedMs] runs from the first loud moment to the last, [loudMs] leaves out the pauses. */
    private class Noise(val lastedMs: Long, val loudMs: Int)

    /** Loud moments with only a short pause between them are one noise, so that speech is not taken for many short ones. */
    private fun noises(nowMs: Long, periodMs: Long): List<Noise> {
        val noises = mutableListOf<Noise>()
        var endMs = 0L
        for (frame in frames) {
            if (frame.rms < LOUD_RMS || nowMs - frame.atMs > periodMs) continue
            val last = noises.lastOrNull()
            // The time of a frame is that of its end.
            val pauseMs = frame.atMs - frame.durationMs - endMs
            if (last != null && pauseMs <= PAUSE_MS) {
                noises[noises.lastIndex] = Noise(last.lastedMs + frame.atMs - endMs, last.loudMs + frame.durationMs)
            } else noises += Noise(frame.durationMs.toLong(), frame.durationMs)
            endMs = frame.atMs
        }
        return noises
    }

    /** Levels of the last [seconds], at most 30, and whether that time was [quiet], for any [quietMs]. A tenth of the time was at [low] or below. */
    class Reading(val quiet: Boolean, val seconds: Int, val median: Int, val max: Int, val loudMs: Int, val noisesMs: List<Long>, val low: Int = median, val ongoing: Boolean = false)

    /** Null while the device has not listened. */
    @Synchronized
    fun read(nowMs: Long): Reading? = readAt(time(nowMs))

    private fun readAt(nowMs: Long): Reading? {
        val since = sinceMs ?: return null
        val levels = levels()
        val noises = noises(nowMs, WINDOW_MS)
        return Reading(
            quiet(nowMs, WINDOW_MS), (minOf(nowMs - since, WINDOW_MS) / 1_000).toInt(), share(levels, 50), levels.last(),
            noises.sumOf { it.loudMs }, noises.map { it.lastedMs }, share(levels, 10), ongoing,
        )
    }

    /** For dumpsys and the log. The time and the noises are those of [quietMs], if that is longer than 30 seconds. */
    @Synchronized
    fun describe(atMs: Long): String {
        val nowMs = time(atMs)
        val now = readAt(nowMs) ?: return "room not_heard"
        val periodMs = maxOf(quietMs, WINDOW_MS)
        val noises = noises(nowMs, periodMs)
        val seconds = sinceMs?.let { minOf(nowMs - it, periodMs) / 1_000 }
        val ongoingAgo = ongoingMs?.let { ((nowMs - it) / 1_000).toString() } ?: "none"
        return "room quiet=${quiet(nowMs, quietMs)} seconds=$seconds median=${now.median} max=${now.max} " +
            "loud_ms=${noises.sumOf { it.loudMs }} noises_ms=${noises.map { it.lastedMs }.joinToString(",").ifEmpty { "none" }} limit=$LOUD_RMS low=${now.low} ongoing=${now.ongoing} ongoing_from=$ongoingFrom " +
            "ongoing_ago=$ongoingAgo quiet_for=${quietMs / 1_000}"
    }

    companion object {
        const val WINDOW_MS = 30_000L
        private const val HALF_WINDOW_MS = WINDOW_MS / 2
        /** The end of a sound that goes on cannot be told in less than the first of these. */
        val QUIET_SECONDS = 15..120
        const val QUIET_STEP_SECONDS = 5
        private const val KEEP_MS = 120_000L
        /**
         * Measured on one device: a median of 5 to 9 in a silent room, 8 to 20 by day, and 25 to 27 with a video playing nearby.
         */
        const val ONGOING_FROM_RMS = 23
        /** A sound has ended when the median is lower than where it began by more than this. */
        const val ONGOING_BAND_RMS = 3
        val ONGOING_CHOICES = 10..60
        private const val CHECK_MS = 1_000L
        /** The level that a call takes for speech. */
        const val LOUD_RMS = QuietMoment.SPEECH_RMS
        /** A knock or a door is shorter than this. A sentence is longer. */
        const val SHORT_NOISE_MS = 1_000L
        /** What all the short noises within 30 seconds may add up to. */
        const val ALL_NOISE_MS = 2_000
        /** Within a sentence, speech pauses for less than this. */
        private const val PAUSE_MS = 500L
        private const val GAP_MS = 1_000L
        const val OWN_TAIL_MS = 500L
    }
}
