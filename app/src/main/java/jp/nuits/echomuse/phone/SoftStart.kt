package jp.nuits.echomuse.phone

import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Keeps the first moment of a call silent and then lets the caller's sound rise. On the Echo Show 5 (2nd generation) it was broken for
 * 0.2 to 0.4 s. Just then the microphone goes from the wake word to the call, and the Bluetooth sound has only just begun; which of
 * them breaks it is not known, so this waits for both. The speaker gets silence meanwhile, so that it runs on as before.
 */
internal class SoftStart(private val rate: Int = CallSound.RATE) {
    private var seen = 0
    /** Since the sound began to rise, or -1 before. */
    private var risen = -1
    private val levels = mutableListOf<Int>()
    private var power = 0.0
    private var measured = 0

    /** How long it was silent. */
    var quietMs = 0
        private set

    /** Changes [samples], the next block. [micReady] tells whether the microphone of the call runs. */
    fun pass(samples: ShortArray, micReady: Boolean) {
        measure(samples)
        if (risen < 0) {
            val ms = seen * 1_000 / rate
            if (ms >= LEAST_MS && micReady || ms >= MOST_MS) { risen = 0; quietMs = ms }
        }
        seen += if (seen < rate * 2) samples.size else 0
        val rise = rate * RISE_MS / 1_000
        if (risen < 0) samples.fill(0)
        else if (risen < rise) for (i in samples.indices) {
            if (risen < rise) samples[i] = (samples[i].toInt() * risen++ / rise).toShort()
        }
    }

    /** How loud the sound came from the phone in each tenth of the first second, for the log. It tells nothing about the words. */
    val report get() = "silent for the first $quietMs ms; it came with ${levels.joinToString(" ")} dB"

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
        const val LEAST_MS = 400
        /** The caller matters more than a clean start. */
        const val MOST_MS = 800
        const val RISE_MS = 80
        private const val LEVELS = 10
    }
}
