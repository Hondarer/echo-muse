package jp.nuits.echomuse.service

/**
 * How loud it was around the device lately, from the sound in which it listens for the wake word.
 * Keeps levels only, never sound. The levels are those of the microphone and not decibels.
 */
internal class RoomNoise {
    private class Frame(val atMs: Long, val durationMs: Int, val rms: Int)

    private val frames = ArrayDeque<Frame>()
    private var sinceMs: Long? = null

    @Synchronized
    fun hear(rms: Int, durationMs: Int, nowMs: Long) {
        if (frames.lastOrNull().let { it != null && nowMs - it.atMs > GAP_MS }) forget()
        if (sinceMs == null) sinceMs = nowMs
        frames.addLast(Frame(nowMs, durationMs, rms))
        while (nowMs - frames.first().atMs > WINDOW_MS) frames.removeFirst()
    }

    /** Call while the sound says nothing about the room: during a call, and while the microphone is off. */
    @Synchronized
    fun forget() {
        frames.clear()
        sinceMs = null
    }

    /** Whether the device has listened for all of the last 30 seconds and heard no more than a few short noises. */
    @Synchronized
    fun quiet(nowMs: Long): Boolean {
        val since = sinceMs ?: return false
        return nowMs - since >= WINDOW_MS && nowMs - frames.last().atMs <= GAP_MS && noises(nowMs).let { all ->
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

    /** Levels of the last [seconds], at most 30. */
    class Reading(val quiet: Boolean, val seconds: Int, val median: Int, val max: Int, val loudMs: Int, val noisesMs: List<Long>)

    /** Null while the device has not listened. */
    @Synchronized
    fun read(nowMs: Long): Reading? {
        val since = sinceMs ?: return null
        val levels = frames.map { it.rms }.sorted()
        val noises = noises(nowMs)
        return Reading(
            quiet(nowMs), (minOf(nowMs - since, WINDOW_MS) / 1_000).toInt(), levels[levels.size / 2], levels.last(),
            noises.sumOf { it.loudMs }, noises.map { it.lastedMs },
        )
    }

    /** For dumpsys, to compare a room with [LOUD_RMS]. */
    @Synchronized
    fun describe(nowMs: Long): String {
        val now = read(nowMs) ?: return "room not_heard"
        return "room quiet=${now.quiet} seconds=${now.seconds} median=${now.median} max=${now.max} " +
            "loud_ms=${now.loudMs} noises_ms=${now.noisesMs.joinToString(",").ifEmpty { "none" }} limit=$LOUD_RMS"
    }

    companion object {
        const val WINDOW_MS = 30_000L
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
