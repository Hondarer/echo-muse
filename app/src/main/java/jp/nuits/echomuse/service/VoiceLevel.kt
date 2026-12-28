package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.RealtimeVoiceCall
import jp.nuits.muse.protocol.VoicePcmSink
import kotlin.math.log10

/** How loud Muse's voice is at the moment it is heard. The audio is written to the speaker some time before that. */
internal class VoiceLevel(private val clock: () -> Long) {
    private class Step(val from: Long, val until: Long, val level: Float)

    private val steps = ArrayDeque<Step>()
    private var heardUntil: Long? = null
    private var loudest = QUIETEST_PEAK

    /** From 0 for silence to 1 for the loudest sound of the last seconds, or null if no voice was written lately. */
    @Synchronized
    fun now(): Float? {
        val now = clock()
        while (steps.isNotEmpty() && steps.first().until <= now) steps.removeFirst()
        // Before the first step, the speaker still plays the silence that was put in front of it.
        steps.firstOrNull()?.let { return if (it.from <= now) it.level else 0f }
        return if (heardUntil.let { it != null && now - it < PAUSE_MS }) 0f else null
    }

    /** Give this the outermost sink, because the result of a write tells when the audio will be heard. */
    fun watch(output: VoicePcmSink): VoicePcmSink = object : VoicePcmSink by output {
        override fun writePcm(pcm: ByteArray): Int {
            val queued = output.writePcm(pcm)
            add(pcm, clock() + queued / BYTES_PER_MS + output.outputLatencyMs)
            return queued
        }

        override fun flushPcm(): Int {
            synchronized(this@VoiceLevel) {
                steps.clear()
                heardUntil = null
            }
            return output.flushPcm()
        }
    }

    @Synchronized
    private fun add(pcm: ByteArray, end: Long) {
        // Nobody asks while the screen shows something else.
        while (steps.size >= MOST_STEPS) steps.removeFirst()
        for (start in pcm.indices step STEP_BYTES) {
            val stop = minOf(start + STEP_BYTES, pcm.size)
            val rms = RealtimeVoiceCall.pcmRms(pcm.copyOfRange(start, stop)).toFloat()
            loudest = maxOf(rms, loudest * FORGET, QUIETEST_PEAK)
            val level = if (rms < 1f) 0f else (1f + 20f * log10(rms / loudest) / RANGE_DB).coerceIn(0f, 1f)
            steps += Step(end - (pcm.size - start) / BYTES_PER_MS, end - (pcm.size - stop) / BYTES_PER_MS, level)
        }
        heardUntil = end
    }

    private companion object {
        const val BYTES_PER_MS = RealtimeVoiceCall.SAMPLE_RATE * 2 / 1000
        const val STEP_BYTES = RealtimeVoiceCall.FRAME_BYTES / 2 // 20 ms
        const val MOST_STEPS = 100
        /** Halves the loudest sound in about 3 s, so that a quiet voice also uses the whole range. */
        const val FORGET = 0.995f
        /** Noise below this never counts as a loud voice. */
        const val QUIETEST_PEAK = 1000f
        const val RANGE_DB = 24f
        const val PAUSE_MS = 1_500L
    }
}
