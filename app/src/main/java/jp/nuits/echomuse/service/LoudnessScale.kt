package jp.nuits.echomuse.service

import kotlin.math.log10

/** Compares each sound with the loudest one of the last seconds, so that a low volume also uses the whole range. */
internal class LoudnessScale(
    /** Noise below this never counts as loud. */
    private val quietestPeak: Float,
    /** What is left of the loudest sound after each step. */
    private val forget: Float,
    private val rangeDb: Float,
) {
    private var loudest = quietestPeak

    /** From 0 for silence to 1 for the loudest sound. */
    fun of(rms: Float): Float {
        loudest = maxOf(rms, loudest * forget, quietestPeak)
        return if (rms <= 0f) 0f else (1f + 20f * log10(rms / loudest) / rangeDb).coerceIn(0f, 1f)
    }
}
