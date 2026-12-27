package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.RealtimeVoiceCall
import jp.nuits.muse.protocol.VoicePcmSink

/**
 * Knows whether a voice reply can be heard. The library reports speaking for as long as a response is open,
 * including while Muse works silently, and for 200 ms after the sound ends.
 */
internal class SpeechTrack(private val clock: () -> Long) {
    /** Audible frames accepted for playback but not written to the speaker yet. */
    private var waiting = 0
    private var audibleUntil = 0L

    val audible: Boolean @Synchronized get() = waiting > 0 || clock() < audibleUntil

    /** Returns whether the reply audio contains any sound. */
    fun accept(pcm: ByteArray): Boolean {
        // The library writes the audio in the same pieces.
        val loud = (pcm.indices step RealtimeVoiceCall.FRAME_BYTES).count {
            isLoud(pcm.copyOfRange(it, minOf(it + RealtimeVoiceCall.FRAME_BYTES, pcm.size)))
        }
        synchronized(this) { waiting += loud }
        return loud > 0
    }

    fun watch(output: VoicePcmSink): VoicePcmSink = object : VoicePcmSink by output {
        override fun writePcm(pcm: ByteArray): Int {
            val queued = output.writePcm(pcm)
            if (isLoud(pcm)) synchronized(this@SpeechTrack) {
                waiting = maxOf(0, waiting - 1)
                audibleUntil = clock() + queued / BYTES_PER_MS + output.outputLatencyMs
            }
            return queued
        }

        override fun flushPcm(): Int {
            synchronized(this@SpeechTrack) {
                waiting = 0
                audibleUntil = 0
            }
            return output.flushPcm()
        }
    }

    private fun isLoud(pcm: ByteArray) = RealtimeVoiceCall.pcmRms(pcm) >= AUDIBLE_RMS

    private companion object {
        const val AUDIBLE_RMS = 300 // The library's threshold
        const val BYTES_PER_MS = RealtimeVoiceCall.SAMPLE_RATE * 2 / 1000
    }
}
