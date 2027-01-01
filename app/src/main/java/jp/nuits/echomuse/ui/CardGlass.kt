package jp.nuits.echomuse.ui

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.View
import kotlin.math.exp
import kotlin.math.roundToInt

/** A view with a card that lies on a [CardGlass]. */
internal interface OnGlass {
    var glass: CardGlass
    /** While the card moves, the [CardFrame] behind it has the glass and the shadow, and they stand still. */
    var bare: Boolean
}

/**
 * The background of the cards: gray, with a little of the blurred scenery behind them. It hides everything else, so a shadow or another card below
 * does not show through. What a card draws on it, such as its fields, is translucent, so that the scenery can be seen there as well.
 */
internal class CardGlass {
    private val views = mutableListOf<View>()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val place = RectF()
    private var image: Bitmap? = null
    private var before: Bitmap? = null
    private var share = 1f
    private var animator: ValueAnimator? = null
    /** From the left edge of the scenery to that of the card. */
    private var left = 0f

    fun <T> back(view: T) where T : View, T : OnGlass {
        view.glass = this
        views += view
    }

    /** The scenery changes to the one that [next] was made of, see [of]. It fades as the scenery does, but not the first time. */
    fun show(next: Bitmap) {
        animator?.cancel()
        before = image
        image = next
        share = if (before == null) 1f else 0f
        if (before != null) animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = FADE_MS
            addUpdateListener {
                share = it.animatedValue as Float
                if (share == 1f) before = null
                changed()
            }
            start()
        }
        changed()
    }

    /** The card or the scenery has moved. [card] and [scenery] are the left edges on the screen. */
    fun move(card: Float, scenery: Float) {
        if (left == card - scenery) return
        left = card - scenery
        changed()
    }

    private fun changed() = views.forEach(View::invalidate)

    fun draw(canvas: Canvas, area: RectF) {
        paint.alpha = 255
        paint.color = DisasterPanel.BACKGROUND
        canvas.drawRect(area, paint)
        canvas.save()
        canvas.clipRect(area)
        place.set(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat())
        place.offset(area.left - left, area.top - TOP)
        before?.let { canvas.drawBitmap(it, null, place, paint) }
        paint.alpha = (255 * share).roundToInt()
        image?.let { canvas.drawBitmap(it, null, place, paint) }
        canvas.restore()
    }

    companion object {
        /** The size of the scenery on the screen, which is a little larger than the screen. */
        const val WIDTH = 1094
        const val HEIGHT = 548
        /** The cards are at 16, and the scenery begins at -34. */
        private const val TOP = 50f
        private const val FADE_MS = 800L
        /** How much of the scenery shows through. */
        private const val SHARE = .15f
        /** In pixels of the screen. */
        private const val BLUR = 24f
        /** So much smaller is the blurred image, which has no details. */
        private const val SCALE = 4

        /**
         * Blurs the [scenery] and mixes it with the gray. A bright one gets as dark as the gray first, so that the text is as easy to read on any.
         * Takes a moment, so not on the main thread.
         */
        fun of(scenery: Drawable): Bitmap {
            val width = WIDTH / SCALE
            val height = HEIGHT / SCALE
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val picture = (scenery as? BitmapDrawable)?.bitmap
            // The pictures of the user are only in the memory of the graphics chip, and cannot be drawn into a bitmap from there.
            if (picture?.config == Bitmap.Config.HARDWARE) {
                val copy = picture.copy(Bitmap.Config.ARGB_8888, false)
                Canvas(bitmap).drawBitmap(copy, null, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
                copy.recycle()
            } else {
                scenery.setBounds(0, 0, width, height)
                scenery.draw(Canvas(bitmap))
            }
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            val colors = blur(pixels, width, height, BLUR / SCALE)
            val (red, green, blue) = colors
            val gray = (DisasterPanel.BACKGROUND and 255).toFloat()
            val mean = pixels.indices.sumOf { .2126 * red[it] + .7152 * green[it] + .0722 * blue[it] } / pixels.size
            val dim = if (mean > gray) (gray / mean).toFloat() else 1f
            for (i in pixels.indices) pixels[i] = colors.fold(255) { all, color ->
                all shl 8 or (gray + SHARE * (color[i] * dim - gray)).roundToInt().coerceIn(0, 255)
            }
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
            return bitmap
        }

        /** The red, green and blue of the [pixels] after a Gaussian blur. */
        fun blur(pixels: IntArray, width: Int, height: Int, sigma: Float): List<FloatArray> = listOf(16, 8, 0).map { shift ->
            val values = FloatArray(pixels.size) { (pixels[it] shr shift and 255).toFloat() }
            blur(blur(values, width, height, 1, width, sigma), height, width, width, 1, sigma)
        }

        /** A Gaussian blur along lines of [length] values that are [step] apart. The [lines] begin [next] apart. Beyond its ends, a line goes on with the last value. */
        private fun blur(values: FloatArray, length: Int, lines: Int, step: Int, next: Int, sigma: Float): FloatArray {
            val reach = (3 * sigma).toInt()
            val weights = FloatArray(2 * reach + 1) { exp(-(it - reach) * (it - reach) / (2 * sigma * sigma)) }
            val sum = weights.sum()
            return FloatArray(values.size).also { result ->
                for (line in 0 until lines) for (at in 0 until length) {
                    var value = 0f
                    for (i in weights.indices) value += weights[i] * values[line * next + (at + i - reach).coerceIn(0, length - 1) * step]
                    result[line * next + at * step] = value / sum
                }
            }
        }
    }
}
