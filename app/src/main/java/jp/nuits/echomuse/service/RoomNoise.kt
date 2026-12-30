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
    private var ongoing = false
    private var checkedMs: Long? = null

    /** The median at which a sound goes on. The user can change it. */
    @get:Synchronized
    var ongoingFrom = ONGOING_FROM_RMS
        @Synchronized set(value) {
            if (field == value) return
            field = value
            // What it is now depends on the new level alone.
            ongoing = false
            if (sinceMs != null) ongoing = share(levels(), 50) >= value
        }

    @Synchronized
    fun hear(rms: Int, durationMs: Int, nowMs: Long) {
        if (frames.lastOrNull().let { it != null && nowMs - it.atMs > GAP_MS }) forget()
        if (sinceMs == null) sinceMs = nowMs
        frames.addLast(Frame(nowMs, durationMs, rms))
        while (nowMs - frames.first().atMs > WINDOW_MS) frames.removeFirst()
        if (checkedMs.let { it == null || nowMs - it >= CHECK_MS } && heardLongEnough(nowMs)) {
            checkedMs = nowMs
            // It ends at a lower level than it begins, so that a sound in between does not switch back and forth.
            ongoing = share(levels(), 50) >= if (ongoing) ongoingFrom - ONGOING_BAND_RMS else ongoingFrom
        }
    }

    private fun heardLongEnough(nowMs: Long) = sinceMs?.let { nowMs - it >= WINDOW_MS } == true

    private fun levels() = frames.map { it.rms }.sorted()

    private fun share(levels: List<Int>, percent: Int) = levels[levels.size * percent / 100]

    /** Call while the sound says nothing about the room: during a call, and while the microphone is off. */
    @Synchronized
    fun forget() {
        frames.clear()
        sinceMs = null
        ongoing = false
        checkedMs = null
    }

    /** Whether the device has listened for all of the last 30 seconds and heard no more than a few short noises, and no sound that goes on. */
    @Synchronized
    fun quiet(nowMs: Long): Boolean {
        return heardLongEnough(nowMs) && !ongoing && nowMs - frames.last().atMs <= GAP_MS && noises(nowMs).let { all ->
            all.none { it.lastedMs > SHORT_NOISE_MS } && all.sumOf { it.loudMs } <= ALL_NOISE_MS
        }
    }

    /** [lastedMs] runs from the first loud moment to the last, [loudMs] leaves out the pauses. */
    private class Noise(val lastedMs: Long, val loudMs: Int)

    /** Loud moments with only a short pause between them are one noise, so that speech is not taken for many short ones. */
    private fun noises(nowMs: Long): List<Noise> {
        val noises = mutableListOf<Noise>()
        var endMs = 0L
        for (frame in frames) {
            if (frame.rms < LOUD_RMS || nowMs - frame.atMs > WINDOW_MS) continue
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

    /** Levels of the last [seconds], at most 30. A tenth of the time was at [low] or below. */
    class Reading(val quiet: Boolean, val seconds: Int, val median: Int, val max: Int, val loudMs: Int, val noisesMs: List<Long>, val low: Int = median, val ongoing: Boolean = false)

    /** Null while the device has not listened. */
    @Synchronized
    fun read(nowMs: Long): Reading? {
        val since = sinceMs ?: return null
        val levels = levels()
        val noises = noises(nowMs)
        return Reading(
            quiet(nowMs), (minOf(nowMs - since, WINDOW_MS) / 1_000).toInt(), share(levels, 50), levels.last(),
            noises.sumOf { it.loudMs }, noises.map { it.lastedMs }, share(levels, 10), ongoing,
        )
    }

    /** For dumpsys, to compare a room with [LOUD_RMS]. */
    @Synchronized
    fun describe(nowMs: Long): String {
        val now = read(nowMs) ?: return "room not_heard"
        return "room quiet=${now.quiet} seconds=${now.seconds} median=${now.median} max=${now.max} " +
            "loud_ms=${now.loudMs} noises_ms=${now.noisesMs.joinToString(",").ifEmpty { "none" }} limit=$LOUD_RMS low=${now.low} ongoing=${now.ongoing} ongoing_from=$ongoingFrom"
    }

    companion object {
        const val WINDOW_MS = 30_000L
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
        /** What all the short noises may add up to. */
        const val ALL_NOISE_MS = 2_000
        /** Within a sentence, speech pauses for less than this. */
        private const val PAUSE_MS = 500L
        private const val GAP_MS = 1_000L
    }
}
