package jp.nuits.echomuse.phone

import kotlin.math.log10
import kotlin.math.roundToInt

/** What the speaker has done since it was opened. */
internal data class Played(val playedMs: Int, val lostMs: Int, val breaks: Int)

/**
 * Notes for the log when the sound of a call broke in its first [SPAN_MS], and where: on the way here, for want of room, or at the
 * speaker. All times are in ms since the sound was opened. It keeps no sound, only how loud each tenth of the first second was.
 */
internal class StartWatch(private val rate: Int = CallSound.RATE) {
    private val events = mutableListOf<String>()
    private val levels = mutableListOf<Int>()
    private var power = 0.0
    private var measured = 0
    private var cameAt = 0L
    private var came = 0
    private var before = Played(0, 0, 0)
    private var movedAt = 0L
    private var micAt: Long? = null

    /** The microphone of the call has brought its first sound. Another thread may tell. */
    @Synchronized
    fun mic(now: Long) { if (micAt == null) micAt = now }

    /** At [now], [samples] came from the phone, and the speaker was at [speaker] after it got them. */
    @Synchronized
    fun block(now: Long, samples: ShortArray, speaker: Played?) {
        measure(samples)
        if (now > SPAN_MS) return
        if (came == 0) note("first sound at $now") else if (now - cameAt > LATE_MS) note("no sound came $cameAt-$now")
        cameAt = now
        came += samples.size
        if (speaker == null) return
        if (speaker.playedMs > before.playedMs) {
            if (before.playedMs == 0) note("speaker began by $now")
            else if (now - movedAt > STOOD_MS) note("speaker stood $movedAt-$now")
            movedAt = now
        }
        if (speaker.lostMs > before.lostMs) note("lost ${speaker.lostMs - before.lostMs} at $now")
        if (speaker.breaks > before.breaks) note("break at $now")
        before = speaker
    }

    val report: String
        @Synchronized get() = "start (ms): ${(events + "microphone from ${micAt ?: "never"}").joinToString(", ")}; " +
            "$came samples by $cameAt; it came with ${levels.joinToString(" ")} dB"

    private fun note(what: String) { if (events.size < MOST) events += what }

    private fun measure(samples: ShortArray) {
        if (levels.size >= LEVELS) return
        for (sample in samples) {
            power += sample.toDouble() * sample
            if (++measured < rate / 10) continue
            levels += (10 * log10(maxOf(power / measured / 32_768.0 / 32_768.0, 1e-9))).roundToInt()
            power = 0.0
            measured = 0
            if (levels.size >= LEVELS) return
        }
    }

    companion object {
        const val SPAN_MS = 2_000L
        /** callaudio brings 16 ms at a time, and the speaker takes as much. */
        private const val LATE_MS = 32L
        private const val STOOD_MS = 40L
        private const val LEVELS = 10
        private const val MOST = 30
    }
}
