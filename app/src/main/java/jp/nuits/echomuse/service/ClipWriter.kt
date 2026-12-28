package jp.nuits.echomuse.service

import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import android.view.Surface
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Writes pictures to an H.264 file, each with the time at which it was added, and sound as AAC.
 * Without an encoder for the sound, the file has only the pictures. Use it from one thread at a time.
 */
internal class ClipWriter(
    file: File,
    private val width: Int,
    private val height: Int,
    framesPerSecond: Int,
    private val sampleRate: Int,
) : Closeable {
    private class Sample(val data: ByteBuffer, val info: MediaCodec.BufferInfo)

    private class Track(val codec: MediaCodec) {
        var format: MediaFormat? = null
        var index = -1
        var ended = false
        /** Encoded before the file could be started, because that needs the formats of all tracks. */
        val early = ArrayDeque<Sample>()
        val info = MediaCodec.BufferInfo()
    }

    private val video = Track(MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC))
    private var audio: Track? = null
    val hasSound get() = audio != null
    private var input: Surface? = null
    private var muxer: MediaMuxer? = null
    private var started = false
    private var firstUs = -1L
    private var clock: SoundClock? = null

    init {
        try {
            video.codec.configure(
                MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                    setInteger(MediaFormat.KEY_FRAME_RATE, framesPerSecond)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                },
                null, null, MediaCodec.CONFIGURE_FLAG_ENCODE,
            )
            input = video.codec.createInputSurface()
            video.codec.start()
            audio = soundTrack()
            muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    private fun soundTrack(): Track? {
        var codec: MediaCodec? = null
        return try {
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(
                MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, SOUND_BIT_RATE)
                },
                null, null, MediaCodec.CONFIGURE_FLAG_ENCODE,
            )
            codec.start()
            Track(codec)
        } catch (e: Exception) {
            Log.w(TAG, "No sound in the clip: the encoder did not start", e)
            codec?.release()
            null
        }
    }

    /** The clip begins with the first picture. */
    fun add(frame: Bitmap, matrix: Matrix) {
        if (clock == null) clock = SoundClock(sampleRate, System.nanoTime())
        val surface = checkNotNull(input)
        val canvas = surface.lockHardwareCanvas()
        try {
            canvas.drawBitmap(frame, matrix, null)
        } finally {
            surface.unlockCanvasAndPost(canvas)
        }
        drain(waitUs = 0)
    }

    /** Adds 16-bit mono sound that arrived at [arrivedNs] of [System.nanoTime]. The parts must follow each other. */
    fun addSound(pcm: ByteArray, arrivedNs: Long) = try {
        encodeSound(pcm, arrivedNs)
    } catch (e: MediaCodec.CodecException) {
        Log.w(TAG, "The sound of the clip ends here: the encoder failed", e)
        audio?.codec?.release()
        audio = null
    }

    private fun encodeSound(pcm: ByteArray, arrivedNs: Long) {
        val codec = audio?.codec ?: return
        val clock = clock ?: return
        var at = clock.skip(pcm.size, arrivedNs)
        while (at < pcm.size) {
            // A gap is better than a stalled picture.
            if (System.nanoTime() - arrivedNs > MAX_LAG_NS) {
                clock.take(pcm.size - at)
                return
            }
            val index = codec.dequeueInputBuffer(10_000)
            if (index < 0) {
                drain(waitUs = 0)
                continue
            }
            val buffer = checkNotNull(codec.getInputBuffer(index))
            buffer.clear()
            val size = minOf(buffer.remaining() and 1.inv(), pcm.size - at)
            buffer.put(pcm, at, size)
            codec.queueInputBuffer(index, 0, size, clock.take(size), 0)
            at += size
        }
        drain(waitUs = 0)
    }

    /** Call once after the last picture. */
    fun finish() {
        video.codec.signalEndOfInputStream()
        var soundEnding = audio != null
        val until = System.nanoTime() + FINISH_NS
        while (true) {
            if (soundEnding) {
                val codec = checkNotNull(audio).codec
                val index = codec.dequeueInputBuffer(0)
                if (index >= 0) {
                    codec.queueInputBuffer(index, 0, 0, clock?.take(0) ?: 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    soundEnding = false
                }
            }
            drain(waitUs = 10_000)
            if (video.ended && audio?.ended != false) break
            if (System.nanoTime() > until) {
                if (!video.ended) throw IOException("The encoder did not finish")
                Log.w(TAG, "The sound of the clip did not finish")
                break
            }
        }
        // Without any sound there is no format of it either.
        if (!started) start(audio?.takeIf { it.format != null })
        checkNotNull(muxer).stop()
    }

    private fun start(sound: Track?) {
        val muxer = checkNotNull(muxer)
        video.index = muxer.addTrack(video.format ?: throw IOException("The encoder returned nothing"))
        sound?.let { it.index = muxer.addTrack(checkNotNull(it.format)) }
        muxer.start()
        started = true
        for (track in listOfNotNull(video, sound)) {
            for (sample in track.early) muxer.writeSampleData(track.index, sample.data, sample.info)
            track.early.clear()
        }
    }

    private fun drain(waitUs: Long) {
        drain(video, waitUs)
        audio?.let { drain(it, waitUs = 0) }
        if (!started && video.format != null && audio?.let { it.format != null } != false) start(audio)
    }

    private fun drain(track: Track, waitUs: Long) {
        val info = track.info
        while (!track.ended) {
            val index = track.codec.dequeueOutputBuffer(info, waitUs)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track.format = track.codec.outputFormat
                continue
            }
            if (index < 0) return
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                if (track === video) {
                    if (firstUs < 0) firstUs = info.presentationTimeUs
                    info.presentationTimeUs -= firstUs
                }
                val data = checkNotNull(track.codec.getOutputBuffer(index))
                if (track.index >= 0) checkNotNull(muxer).writeSampleData(track.index, data, info)
                else if (!started) track.early.add(copy(data, info))
            }
            track.codec.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) track.ended = true
        }
    }

    private fun copy(data: ByteBuffer, info: MediaCodec.BufferInfo): Sample {
        data.position(info.offset).limit(info.offset + info.size)
        val copy = ByteBuffer.allocateDirect(info.size).apply { put(data); flip() }
        return Sample(copy, MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) })
    }

    override fun close() {
        // Each of them throws if it has not got far enough, for example when the encoder is missing.
        for (track in listOfNotNull(video, audio)) {
            runCatching { track.codec.stop() }
            runCatching { track.codec.release() }
        }
        runCatching { input?.release() }
        runCatching { muxer?.release() }
    }

    private companion object {
        const val TAG = "EchoMuse"
        const val BIT_RATE = 1_500_000
        const val SOUND_BIT_RATE = 64_000
        const val FINISH_NS = 3_000_000_000L
        const val MAX_LAG_NS = 1_000_000_000L
    }
}

/**
 * Tells where 16-bit mono sound belongs in a clip that began at [startNs]. The parts arrive unevenly, but they follow
 * each other without a gap. So only the first one is placed by the time, and the others by the length of the sound.
 */
internal class SoundClock(private val sampleRate: Int, private val startNs: Long) {
    private var offsetUs = -1L
    private var samples = 0L

    /** How many bytes of a part with [size] bytes were heard before the clip began. */
    fun skip(size: Int, arrivedNs: Long): Int {
        if (offsetUs >= 0) return 0
        val beganUs = (arrivedNs - startNs) / 1_000 - us(size / 2L)
        if (beganUs >= 0) {
            offsetUs = beganUs
            return 0
        }
        val early = (-beganUs * sampleRate / 1_000_000 * 2).coerceAtMost(size.toLong()).toInt()
        if (early < size) offsetUs = 0
        return early
    }

    /** The place of the next [size] bytes, in microseconds. */
    fun take(size: Int): Long = (offsetUs.coerceAtLeast(0) + us(samples)).also { samples += size / 2 }

    private fun us(count: Long) = count * 1_000_000 / sampleRate
}
