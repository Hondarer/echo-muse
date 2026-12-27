package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.RealtimeVoiceCall
import jp.nuits.muse.protocol.VoicePcmSink

/**
 * Video calls receive speech in real time, so a late packet is heard as a gap when little audio is queued.
 * When the queue is nearly empty, silence delays the next speech, and later packets keep that distance.
 */
internal class CushionedSink(private val output: VoicePcmSink) : VoicePcmSink by output {
    override fun writePcm(pcm: ByteArray): Int {
        val queued = output.queuedBytes
        // The mixer cannot play less than one of its own periods (about 23 ms), so a few bytes can remain.
        if (queued < FRAME) repeat((CUSHION - queued) / FRAME) { output.writePcm(ByteArray(FRAME)) }
        return output.writePcm(pcm)
    }

    companion object {
        private const val FRAME = RealtimeVoiceCall.FRAME_BYTES // 40 ms
        const val CUSHION = FRAME * 5
    }
}
