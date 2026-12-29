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

    /** Whether the device has listened for all of the last 30 seconds and heard no more than a short noise. */
    @Synchronized
    fun quiet(nowMs: Long): Boolean {
        val since = sinceMs ?: return false
        return nowMs - since >= WINDOW_MS && nowMs - frames.last().atMs <= GAP_MS && loudMs(nowMs) <= SHORT_NOISE_MS
    }

    private fun loudMs(nowMs: Long) = frames.sumOf { if (it.rms >= LOUD_RMS && nowMs - it.atMs <= WINDOW_MS) it.durationMs else 0 }

    /** For dumpsys, to compare a room with [LOUD_RMS]. */
    @Synchronized
    fun describe(nowMs: Long): String {
        val since = sinceMs ?: return "room not_heard"
        val levels = frames.map { it.rms }.sorted()
        return "room quiet=${quiet(nowMs)} seconds=${minOf(nowMs - since, WINDOW_MS) / 1_000} " +
            "median=${levels[levels.size / 2]} max=${levels.last()} loud_ms=${loudMs(nowMs)} limit=$LOUD_RMS"
    }

    companion object {
        const val WINDOW_MS = 30_000L
        /** The level that a call takes for speech. */
        const val LOUD_RMS = QuietMoment.SPEECH_RMS
        /** A knock is shorter than this in total, a spoken word is longer. */
        const val SHORT_NOISE_MS = 240
        private const val GAP_MS = 1_000L
    }
}
