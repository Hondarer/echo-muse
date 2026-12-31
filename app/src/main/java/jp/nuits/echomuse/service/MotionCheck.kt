package jp.nuits.echomuse.service

import jp.nuits.echomuse.ui.WhiteKey
import kotlin.math.abs

/** Checks whether a clip from Muse can take the place of the official standby clip. */
internal object MotionCheck {
    class Video(val mime: String, val width: Int, val height: Int, val durationMs: Long)

    /** ARGB pixels of a square frame. */
    class Frame(val pixels: IntArray, val size: Int) {
        init {
            require(pixels.size == size * size)
        }
    }

    private const val SMALL = 64
    /** Mean difference of the first and last frame, 0 to 255. The trial clip has 0.4, and 9 between its two poses. */
    private const val LOOP_LIMIT = 3.0
    /** The first clip of a ringing phone had 6, and up to 9 between two frames that follow each other. */
    private const val PHONE_LOOP_LIMIT = 8.0
    private const val WHITE_SHARE = 0.995
    private const val SIDE = 0.7
    private const val BOTTOM_SHARE = 0.15

    /** [code] is for the log, and [text] is for Muse. [value] is what was measured, if that tells more. */
    data class Problem(val code: String, val text: String, val value: Double? = null)

    /** What Muse should correct, or null. */
    fun videoProblem(video: Video, kind: Motion.Kind = Motion.Kind.AWAKE): Problem? = when {
        video.mime != "video/avc" -> Problem("codec", "The video codec must be H.264.")
        abs(video.width - video.height) > 2 -> Problem("shape", "The video must be square (1:1).")
        video.width !in 360..1080 -> Problem("shape", "The video must be 360 to 1080 pixels wide.")
        kind == Motion.Kind.PHOTO && video.durationMs !in 7_000..12_500 ->
            Problem("length", "The video must be 8 seconds long, with the shutter pressed at exactly 5.0 seconds.")
        kind == Motion.Kind.VIDEO && video.durationMs !in 9_500..12_500 ->
            Problem("length", "The video must be 10 seconds long, with the filming starting at exactly 5.0 seconds.")
        video.durationMs !in 3_500..30_500 -> Problem("length", "The video must be 4 to 30 seconds long.")
        else -> null
    }

    private fun negative(frame: Frame) = Frame(IntArray(frame.pixels.size) { frame.pixels[it] xor 0xFFFFFF }, frame.size)

    /** [frames] are in order, from the first to the last one of the clip. */
    fun frameProblem(frames: List<Frame>, black: Boolean = false, kind: Motion.Kind = Motion.Kind.AWAKE): Problem? =
        if (black) problem(frames.map(::negative), WhiteKey.BLACK.limit, "plain black (#000000)", kind)
        else problem(frames, WhiteKey.MEDIA.limit, "plain white (#FFFFFF)", kind)

    private fun problem(frames: List<Frame>, limit: Int, background: String, kind: Motion.Kind): Problem? {
        for (frame in frames) {
            if (whiteEdge(frame, limit) < WHITE_SHARE) {
                return Problem("background", "The background must be $background in every frame, " +
                    "and the character and props may be cut off only at the bottom, not at the top or the sides.")
            }
            if (characterShare(frame, limit) !in 0.05..0.95) return Problem("character", "The character must be clearly visible in every frame.")
            if (kind.special && bottomShare(frame, limit) < BOTTOM_SHARE) {
                return Problem("bottom", "The body must go on to the bottom edge of the picture in every frame, and be cut off by that edge, without a gap below it.")
            }
        }
        val jump = if (kind.camera) 0.0 else difference(small(frames.first()), small(frames.last()))
        if (jump > if (kind.phone) PHONE_LOOP_LIMIT else LOOP_LIMIT) {
            return Problem("loop", "The last frame must match the first one, so that the clip repeats without a jump. " +
                "Cutting the end off at a frame that looks like the first one is enough.", jump)
        }
        return null
    }

    /**
     * The share of white along the top and the upper part of the sides. The circle of the standby screen hides
     * the rest of the edge, so a close-up may be cut off there.
     */
    private fun whiteEdge(frame: Frame, limit: Int): Double {
        val size = frame.size
        val edge = maxOf(1, size / 100)
        var white = 0
        var all = 0
        for (y in 0 until size) for (x in 0 until size) {
            if (y >= edge && (x >= edge && x < size - edge || y > size * SIDE)) continue
            all++
            if (WhiteKey.distance(frame.pixels[y * size + x]) <= limit) white++
        }
        return white.toDouble() / all
    }

    /** How much of the bottom edge the character covers. */
    private fun bottomShare(frame: Frame, limit: Int): Double {
        val size = frame.size
        val from = size - maxOf(1, size / 100)
        return (from * size until size * size).count { WhiteKey.distance(frame.pixels[it]) > limit }.toDouble() / ((size - from) * size)
    }

    private fun characterShare(frame: Frame, limit: Int) =
        frame.pixels.count { WhiteKey.distance(it) > limit }.toDouble() / frame.pixels.size

    /** Average brightness in a coarse grid. */
    private fun small(frame: Frame): FloatArray {
        val sum = FloatArray(SMALL * SMALL)
        val count = IntArray(SMALL * SMALL)
        for (y in 0 until frame.size) for (x in 0 until frame.size) {
            val color = frame.pixels[y * frame.size + x]
            val cell = y * SMALL / frame.size * SMALL + x * SMALL / frame.size
            sum[cell] += .299f * (color shr 16 and 255) + .587f * (color shr 8 and 255) + .114f * (color and 255)
            count[cell]++
        }
        for (i in sum.indices) sum[i] /= maxOf(1, count[i])
        return sum
    }

    private fun difference(a: FloatArray, b: FloatArray): Double = a.indices.sumOf { abs(a[it] - b[it]).toDouble() } / a.size
}
