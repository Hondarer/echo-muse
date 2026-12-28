package jp.nuits.echomuse.service

import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import java.io.File
import java.io.IOException

/** Reads clips with the decoders of the device. */
internal object MotionVideo {
    private const val FRAMES = 7

    /** Throws an IOException if the file is not a video. */
    fun info(file: File): MotionCheck.Video {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val format = (0 until extractor.trackCount).map(extractor::getTrackFormat)
                .firstOrNull { it.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/") }
                ?: throw IOException("No video track")
            return MotionCheck.Video(
                format.getString(MediaFormat.KEY_MIME).orEmpty(),
                format.getInteger(MediaFormat.KEY_WIDTH), format.getInteger(MediaFormat.KEY_HEIGHT),
                if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000 else 0L,
            )
        } catch (e: RuntimeException) {
            throw IOException(e)
        } finally {
            extractor.release()
        }
    }

    /** Frames spread over the clip, with the first and the last one. Null if the decoder does not deliver them. */
    fun frames(file: File): List<MotionCheck.Frame>? {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val total = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() ?: return null
            if (total < FRAMES) return null
            val params = MediaMetadataRetriever.BitmapParams().apply { preferredConfig = Bitmap.Config.ARGB_8888 }
            return (0 until FRAMES).map { n ->
                frame(retriever.getFrameAtIndex((total - 1) * n / (FRAMES - 1), params) ?: return null)
            }
        } catch (_: RuntimeException) {
            return null
        } finally {
            retriever.release()
        }
    }

    private fun frame(bitmap: Bitmap): MotionCheck.Frame {
        val size = minOf(bitmap.width, bitmap.height)
        val pixels = IntArray(size * size)
        bitmap.getPixels(pixels, 0, size, 0, 0, size, size)
        bitmap.recycle()
        return MotionCheck.Frame(pixels, size)
    }
}
