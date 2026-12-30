package jp.nuits.echomuse.phone

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Keeps the first seconds of the caller's sound of a single call, as it came from the Bluetooth chip and as it went to the speaker, to
 * find out where it gets rough. It works only for the next call after someone with adb asked for it with
 * `run-as jp.nuits.echomuse mkdir -p files/call-probe/next`, for example before a call to the speaking clock. The files stay in the app's own folder.
 */
internal class CallProbe private constructor(private val folder: File) {
    private val came = Sound(SECONDS * CallSound.RATE)
    private val went = Sound(SECONDS * CallSound.SPEAKER_RATE)
    private val times = StringBuilder("what,ms,frames,taken\n")
    private val start = System.nanoTime()

    private class Sound(private val most: Int) {
        private val samples = ShortArray(most)
        var count = 0
            private set

        fun add(more: ShortArray, frames: Int = more.size): Boolean {
            val fits = minOf(frames, most - count)
            more.copyInto(samples, count, 0, fits)
            count += fits
            return fits > 0
        }

        fun bytes(): ByteArray = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN).also { it.asShortBuffer().put(samples, 0, count) }.array()
    }

    @Synchronized
    fun came(samples: ShortArray) {
        if (came.add(samples)) note("came", samples.size, samples.size)
    }

    /** The speaker took only the first [taken] of [samples]. */
    @Synchronized
    fun went(samples: ShortArray, taken: Int) {
        if (went.add(samples, taken.coerceAtLeast(0))) note("went", samples.size, taken)
    }

    private fun note(what: String, frames: Int, taken: Int) {
        times.append("$what,${(System.nanoTime() - start) / 1_000_000},$frames,$taken\n")
    }

    @Synchronized
    fun save() {
        File(folder, "came-16k.raw").writeBytes(came.bytes())
        File(folder, "went-48k.raw").writeBytes(went.bytes())
        File(folder, "times.csv").writeText(times.toString())
    }

    /** The pipe, with what comes out of it kept. */
    fun listen(pipe: CallPipe): CallPipe = object : CallPipe by pipe {
        override fun read() = pipe.read()?.also(::came)
    }

    companion object {
        private const val SECONDS = 20

        /** Null unless it was asked for. The wish is good for one call. */
        fun wanted(files: File): CallProbe? {
            val folder = File(files, "call-probe")
            return if (File(folder, "next").delete()) CallProbe(folder) else null
        }
    }
}
