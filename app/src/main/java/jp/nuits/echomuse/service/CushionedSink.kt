package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.RealtimeVoiceCall
import jp.nuits.muse.protocol.VoicePcmSink

/**
 * For voice calls only: they play speech as soon as it arrives, so late audio is heard as a gap when little is queued.
 * Video calls do not need this, because since v0.5.1 the SDK collects about 80 ms of their speech first.
 * When the queue is nearly empty, silence delays the next speech, and later audio keeps that distance.
 */
internal class CushionedSink(private val output: VoicePcmSink) : VoicePcmSink by output {
    override fun writePcm(pcm: ByteArray): Int {
        val queued = output.queuedBytes
        // The mixer cannot play less than one of its own periods (about 23 ms), so a few bytes can remain.
        if (queued < FRAME) {
            var silence = minOf(CUSHION, output.queueCapacityBytes - pcm.size) - queued
            while (silence > 0) {
                val size = minOf(silence, FRAME)
                output.writePcm(ByteArray(size))
                silence -= size
            }
        }
        return output.writePcm(pcm)
    }

    companion object {
        private const val FRAME = RealtimeVoiceCall.FRAME_BYTES // 40 ms
        const val CUSHION = RealtimeVoiceCall.SAMPLE_RATE * 2 * 300 / 1000 // 300 ms
    }
}
