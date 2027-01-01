package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.RealtimeVoiceCall
import jp.nuits.muse.protocol.VoicePcmSink
import jp.nuits.muse.rtc.MediaStats
import jp.nuits.muse.rtc.VideoH264Sink
import kotlinx.coroutines.delay

/**
 * Records why the speaker ran out of speech during a call, as times and counts only.
 *
 * A late network stops audio and video together. A slow device shows long decoding or late timers.
 * If only the audio stops, the server paused the speech.
 */
internal class CallAudioLog(
    private val clock: () -> Long,
    private val stats: () -> MediaStats?,
    /** What else could disturb the call, such as the Wi-Fi signal. */
    private val surroundings: () -> String,
    private val record: (String) -> Unit,
) {
    /** The largest value of the last [WINDOW_MS]. */
    private inner class Peak {
        private var value = 0L
        private var at = 0L

        @Synchronized
        fun add(next: Long) {
            val now = clock()
            if (next >= value || now - at > WINDOW_MS) {
                value = next
                at = now
            }
        }

        @Synchronized
        fun get() = if (clock() - at <= WINDOW_MS) value else 0L
    }

    private val noAudio = Peak()
    private val noVideo = Peak()
    private val decoding = Peak()
    private val lateTimer = Peak()
    private var lastWrite: Long? = null
    /** How long the sound lasts that was queued after the last write. */
    private var lastQueuedMs = 0L
    private var gaps = 0
    private var longest = 0L

    /**
     * Give this the sink that returns everything it has queued, with any silence that it adds.
     * A short queue alone is no gap: several short frames can arrive together, and the SDK fills the queue up again
     * before it is empty. The queue must also have had the time to run out, or [CushionedSink] has put silence into it. A few bytes can remain in it even then,
     * because the mixer plays whole periods (about 23 ms).
     */
    fun watch(output: VoicePcmSink): VoicePcmSink = object : VoicePcmSink by output {
        override fun writePcm(pcm: ByteArray): Int {
            val queued = output.queuedBytes
            val gap = lastWrite?.let { clock() - it }
            val ranOut = gap != null && gap >= lastQueuedMs
            val result = output.writePcm(pcm)
            val silenceAdded = result > queued + pcm.size
            lastWrite = clock()
            lastQueuedMs = (result / BYTES_PER_MS).toLong()
            // After a longer silence, this is the start of a new reply.
            if (gap != null && (ranOut || silenceAdded) && gap <= WINDOW_MS && queued < RealtimeVoiceCall.FRAME_BYTES) {
                gaps++
                longest = maxOf(longest, gap)
                val media = if (stats() == null) "" else
                    " noAudio=${noAudio.get()}ms noVideo=${noVideo.get()}ms decode=${decoding.get()}ms"
                record("gap=${gap}ms queued=${queued / BYTES_PER_MS}ms$media timer=${lateTimer.get()}ms ${surroundings()}")
            }
            return result
        }

        override fun flushPcm(): Int {
            lastWrite = null
            return output.flushPcm()
        }
    }

    /** The library decodes video on the thread that also receives the audio. */
    fun watch(output: VideoH264Sink): VideoH264Sink = object : VideoH264Sink by output {
        override fun writeUnit(accessUnit: ByteArray, size: Pair<Int, Int>?) {
            val started = clock()
            try {
                output.writeUnit(accessUnit, size)
            } finally {
                decoding.add(clock() - started)
            }
        }
    }

    /** Runs until cancelled. */
    suspend fun observe() {
        var audio = 0L
        var video = 0L
        var audioAt = clock()
        var videoAt = audioAt
        while (true) {
            val before = clock()
            delay(STEP_MS)
            val now = clock()
            lateTimer.add(now - before - STEP_MS)
            val media = stats() ?: continue
            // Peaks keep a stop until the audio after it is played.
            noAudio.add(now - audioAt)
            noVideo.add(now - videoAt)
            if (media.rtpAudio != audio) {
                audio = media.rtpAudio
                audioAt = now
            }
            if (media.rtpVideo != video) {
                video = media.rtpVideo
                videoAt = now
            }
        }
    }

    fun end() {
        val media = stats()?.let {
            " transport=${it.transport} audio=${it.rtpAudio} reordered=${it.lateAudio} undecodable=${it.decodeErrors + it.srtpErrors}"
        }.orEmpty()
        record("end gaps=$gaps longest=${longest}ms$media")
    }

    companion object {
        private const val WINDOW_MS = 2_000L
        private const val STEP_MS = 20L
        private const val BYTES_PER_MS = RealtimeVoiceCall.SAMPLE_RATE * 2 / 1000
    }
}
