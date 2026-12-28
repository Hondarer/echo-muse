package jp.nuits.echomuse.service

import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import java.io.Closeable
import java.io.File
import java.io.IOException

/** Writes pictures to an H.264 file without sound, each with the time at which it was added. */
internal class ClipWriter(file: File, private val width: Int, private val height: Int, framesPerSecond: Int) : Closeable {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private var input: Surface? = null
    private var muxer: MediaMuxer? = null
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var firstUs = -1L

    init {
        try {
            codec.configure(
                MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                    setInteger(MediaFormat.KEY_FRAME_RATE, framesPerSecond)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                },
                null, null, MediaCodec.CONFIGURE_FLAG_ENCODE,
            )
            input = codec.createInputSurface()
            codec.start()
            muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    fun add(frame: Bitmap, matrix: Matrix) {
        val surface = checkNotNull(input)
        val canvas = surface.lockHardwareCanvas()
        try {
            canvas.drawBitmap(frame, matrix, null)
        } finally {
            surface.unlockCanvasAndPost(canvas)
        }
        drain(waitUs = 0)
    }

    /** Call once after the last picture. */
    fun finish() {
        codec.signalEndOfInputStream()
        val until = System.nanoTime() + FINISH_NS
        while (!drain(waitUs = 10_000)) if (System.nanoTime() > until) throw IOException("The encoder did not finish")
        if (track < 0) throw IOException("The encoder returned nothing")
        checkNotNull(muxer).stop()
    }

    /** Returns true at the end of the stream. */
    private fun drain(waitUs: Long): Boolean {
        val muxer = checkNotNull(muxer)
        while (true) {
            val index = codec.dequeueOutputBuffer(info, waitUs)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.outputFormat)
                muxer.start()
                continue
            }
            if (index < 0) return false
            val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
            if (info.size > 0 && !config && track >= 0) {
                if (firstUs < 0) firstUs = info.presentationTimeUs
                info.presentationTimeUs -= firstUs
                muxer.writeSampleData(track, checkNotNull(codec.getOutputBuffer(index)), info)
            }
            codec.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
        }
    }

    override fun close() {
        // Each of them throws if it has not got far enough, for example when the encoder is missing.
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { input?.release() }
        runCatching { muxer?.release() }
    }

    private companion object {
        const val BIT_RATE = 1_500_000
        const val FINISH_NS = 3_000_000_000L
    }
}
