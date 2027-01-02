package jp.nuits.echomuse.service

import android.media.AudioAttributes
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.os.SystemClock
import jp.nuits.echomuse.audio.ScreenSound
import jp.nuits.echomuse.audio.StereoSound
import jp.nuits.muse.protocol.LinkSession
import jp.nuits.muse.protocol.RealtimeVoiceCall
import jp.nuits.muse.protocol.streamTts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Speaks a chat reply in Muse's voice. Muse provides the sound only for replies that it gave in voice mode. */
internal class MuseSpeech(private val record: (String) -> Unit) {
    /** An MP3. [audibleMs] is where the last sound ends, or null if that is not known. */
    class Clip(val mp3: ByteArray, val audibleMs: Long?)

    /** The reply, or null if it is not available. */
    suspend fun load(link: LinkSession, messageId: String): Clip? {
        val bytes = ByteArrayOutputStream()
        val done = try {
            withTimeoutOrNull(LOAD_MS) {
                link.streamTts(messageId) {
                    if (bytes.size() + it.size > MAX_BYTES) throw IOException("The speech is too long")
                    bytes.write(it)
                }
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            record(e.message?.let(httpStatus::find)?.let { "http_${it.groupValues[1]}" } ?: "download_failed")
            return null
        }
        if (done == null) record("timeout")
        if (done == null || bytes.size() == 0) return null
        val mp3 = bytes.toByteArray()
        return Clip(mp3, withContext(Dispatchers.IO) { runCatching { audibleMs(mp3) }.getOrNull() })
    }

    /**
     * Returns as soon as the last sound has ended. The file goes on with silence, in which the user already answers.
     * Returns false if the player failed or took too long, so that the words were cut off.
     */
    suspend fun play(clip: Clip): Boolean {
        val ended = CompletableDeferred<Boolean>()
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder().setUsage(CallVolume.VOICE_USAGE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            player.setDataSource(Source(clip.mp3))
            player.setOnCompletionListener { ended.complete(true) }
            player.setOnErrorListener { _, _, _ -> ended.complete(false); true }
            player.prepare()
            var gain = CallVolume.voiceGain
            player.setVolume(gain, gain)
            player.start()
            val startMs = SystemClock.elapsedRealtime() + ScreenSound.latencyMs
            ScreenSound.prepare {
                decode(clip.mp3) { pcm, atMs, rate, channels ->
                    ScreenSound.play(clip, StereoSound.convert(pcm, rate, channels), startMs + atMs)
                }
            }
            val ok = withTimeoutOrNull(MAX_SPEECH_MS) {
                if (clip.audibleMs == null) return@withTimeoutOrNull ended.await()
                while (!ended.isCompleted && player.currentPosition < clip.audibleMs) {
                    delay(20)
                    // An alarm makes Muse quieter.
                    if (gain != CallVolume.voiceGain) gain = CallVolume.voiceGain.also { player.setVolume(it, it) }
                }
                if (ended.isCompleted) ended.await() else true
            }
            record(if (ok == false) "failed" else "completed")
            return ok == true
        } finally {
            // After what is still being decoded.
            val endMs = SystemClock.elapsedRealtime() + ScreenSound.latencyMs
            ScreenSound.prepare { ScreenSound.cut(clip, endMs) }
            player.release()
        }
    }

    private fun audibleMs(mp3: ByteArray): Long? {
        var last: Long? = null
        val whole = decode(mp3) { pcm, atMs, rate, channels ->
            if (RealtimeVoiceCall.pcmRms(pcm) >= AUDIBLE_RMS) last = atMs + pcm.size * 1_000L / (2L * rate * channels)
        }
        return last.takeIf { whole }
    }

    /** Passes on each block with its time in ms, its rate and its channels. Returns false if it took too long. */
    private fun decode(mp3: ByteArray, block: (pcm: ByteArray, atMs: Long, rate: Int, channels: Int) -> Unit): Boolean {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(Source(mp3))
            val format = extractor.getTrackFormat(0)
            extractor.selectTrack(0)
            val decoder = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            val deadline = System.nanoTime() + DECODE_NS
            var fed = false
            while (System.nanoTime() < deadline) {
                if (!fed) decoder.dequeueInputBuffer(WAIT_US).takeIf { it >= 0 }?.let { index ->
                    val size = extractor.readSampleData(requireNotNull(decoder.getInputBuffer(index)), 0)
                    fed = size < 0
                    if (fed) decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    else decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                    extractor.advance()
                }
                val index = decoder.dequeueOutputBuffer(info, WAIT_US)
                if (index < 0) continue
                if (info.size > 0) {
                    val pcm = ByteArray(info.size)
                    requireNotNull(decoder.getOutputBuffer(index)).apply { position(info.offset) }.get(pcm)
                    val out = decoder.outputFormat
                    block(pcm, info.presentationTimeUs / 1_000, out.getInteger(MediaFormat.KEY_SAMPLE_RATE), out.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                }
                decoder.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
            }
            return false
        } finally {
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    internal class Source(private val bytes: ByteArray) : MediaDataSource() {
        override fun getSize() = bytes.size.toLong()
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position !in 0 until getSize()) return -1
            val length = minOf(size, bytes.size - position.toInt())
            bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + length)
            return length
        }
        override fun close() = Unit
    }

    private companion object {
        const val DECODE_NS = 3_000_000_000L
        const val WAIT_US = 5_000L
        /** Low, so that a soft last syllable still counts. */
        const val AUDIBLE_RMS = 100
        const val LOAD_MS = 30_000L
        /** Muse may read a long notice. */
        const val MAX_SPEECH_MS = 300_000L
        const val MAX_BYTES = 4 * 1024 * 1024
        val httpStatus = Regex("""HTTP (\d{3})\b""")
    }
}
