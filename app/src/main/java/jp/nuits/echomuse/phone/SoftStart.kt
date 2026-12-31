package jp.nuits.echomuse.phone

/**
 * Keeps the first [QUIET_MS] of a call silent and then lets the caller's sound rise: it is broken as a call starts. The speaker gets
 * silence meanwhile, so that it runs on as before. [StartWatch] is there to find out why and for how long.
 */
internal class SoftStart(private val rate: Int = CallSound.RATE) {
    private var seen = 0

    /** Changes [samples], the next block. */
    fun pass(samples: ShortArray) {
        val quiet = rate * QUIET_MS / 1_000
        val rise = rate * RISE_MS / 1_000
        if (seen >= quiet + rise) return
        for (i in samples.indices) {
            samples[i] = (samples[i].toInt() * (seen - quiet).coerceIn(0, rise) / rise).toShort()
            seen++
        }
    }

    companion object {
        const val QUIET_MS = 200
        const val RISE_MS = 80
    }
}
