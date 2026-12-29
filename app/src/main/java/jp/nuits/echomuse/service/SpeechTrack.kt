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
    /** The same with the silent frames, in bytes. */
    private var waitingBytes = 0L
    private var audibleFrom = 0L
    private var audibleUntil = 0L
    private var endedAt = 0L

    /** Whether a reply is playing or about to play. */
    val audible: Boolean @Synchronized get() = waiting > 0 || clock() < audibleUntil

    /** Whether a reply has reached the speaker. Audio written earlier, such as a cushion of silence, plays first. */
    val sounding: Boolean @Synchronized get() = clock() in audibleFrom until audibleUntil

    /** When the last sound of a reply ended or will end. The library flushes the output at the end of a call. */
    val lastSoundMs: Long @Synchronized get() = maxOf(audibleUntil, endedAt)

    /** How long the audio received so far still plays. */
    val leftMs: Long @Synchronized get() = waitingBytes / BYTES_PER_MS + maxOf(0, audibleUntil - clock())

    /** Returns whether the reply audio contains any sound. */
    fun accept(pcm: ByteArray): Boolean {
        // The library writes the audio in the same pieces.
        val loud = (pcm.indices step RealtimeVoiceCall.FRAME_BYTES).count {
            isLoud(pcm.copyOfRange(it, minOf(it + RealtimeVoiceCall.FRAME_BYTES, pcm.size)))
        }
        synchronized(this) {
            if (!audible) waitingBytes = 0
            waiting += loud
            waitingBytes += pcm.size
        }
        return loud > 0
    }

    fun watch(output: VoicePcmSink): VoicePcmSink = object : VoicePcmSink by output {
        override fun writePcm(pcm: ByteArray): Int {
            val queued = output.writePcm(pcm)
            synchronized(this@SpeechTrack) { waitingBytes = maxOf(0, waitingBytes - pcm.size) }
            if (isLoud(pcm)) synchronized(this@SpeechTrack) {
                waiting = maxOf(0, waiting - 1)
                val end = clock() + queued / BYTES_PER_MS + output.outputLatencyMs
                if (clock() >= audibleUntil) audibleFrom = end - pcm.size / BYTES_PER_MS
                audibleUntil = end
            }
            return queued
        }

        override fun flushPcm(): Int {
            synchronized(this@SpeechTrack) {
                waiting = 0
                waitingBytes = 0
                endedAt = maxOf(endedAt, minOf(clock(), audibleUntil))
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
