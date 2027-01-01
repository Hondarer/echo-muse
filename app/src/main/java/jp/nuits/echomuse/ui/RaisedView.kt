package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.widget.ImageView
import jp.nuits.echomuse.service.CardDrawable
import jp.nuits.echomuse.service.PhotoCard
import kotlin.math.roundToInt

/**
 * Lets a card or a picture stand out from what is behind it: a soft shadow falls to the lower right, and a thin line of light lies on the top and
 * left edges. With [small], the shadow is that of a picture on a card.
 */
internal class Raised(small: Boolean = false, onPhoto: Boolean = false) {
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF000000.toInt()
        if (small) setShadowLayer(7f, 4f, 4f, 0x90000000.toInt()) else setShadowLayer(14f, 8f, 8f, 0xB0000000.toInt())
    }
    /** Over the dark parts of a photo, the thin light would look like the scenery beside the card, as if the photo covered it. */
    private val light = if (onPhoto) PHOTO_LIGHT else LIGHT
    private val top = Paint()
    private val left = Paint()
    private val lit = RectF()

    /** Before the content is drawn. */
    fun shadow(canvas: Canvas, area: RectF) = canvas.drawRect(area.left + 1, area.top + 1, area.right - 1, area.bottom - 1, shadow)

    /** After the content is drawn. The lines are inside of [area] and fade out before the corners where the shadow is. */
    fun light(canvas: Canvas, area: RectF) {
        if (lit != area) {
            lit.set(area)
            top.shader = LinearGradient(area.right - FADE, 0f, area.right, 0f, light, light and 0xFFFFFF, Shader.TileMode.CLAMP)
            left.shader = LinearGradient(0f, area.bottom - FADE, 0f, area.bottom, light, light and 0xFFFFFF, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(area.left, area.top, area.right, area.top + 1, top)
        canvas.drawRect(area.left, area.top + 1, area.left + 1, area.bottom, left)
    }

    private companion object {
        const val LIGHT = 0x209AF4E3
        const val PHOTO_LIGHT = 0x609AF4E3
        const val FADE = 40f
    }
}

/** An image that stands out. The shadow needs room in the padding or around the view. */
@SuppressLint("AppCompatCustomView")
internal open class RaisedImageView(context: Context, small: Boolean = false) : ImageView(context), OnGlass {
    private val raised = Raised(small)
    private val raisedPhoto by lazy { Raised(small, onPhoto = true) }
    private val covered = RectF()
    final override var glass = CardGlass()
    final override var bare = false
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val picture = drawable
        // The shadow would show through a picture with transparent parts, and its edges are not those of the image.
        @Suppress("DEPRECATION")
        if (picture == null || picture !is CardDrawable && picture.opacity != PixelFormat.OPAQUE) return super.onDraw(canvas)
        covered.set(0f, 0f, picture.intrinsicWidth.toFloat(), picture.intrinsicHeight.toFloat())
        imageMatrix.mapRect(covered)
        covered.offset(paddingLeft.toFloat(), paddingTop.toFloat())
        // On whole pixels, the line stays thin.
        with(covered) { set(left.roundToInt().toFloat(), top.roundToInt().toFloat(), right.roundToInt().toFloat(), bottom.roundToInt().toFloat()) }
        if (!bare) {
            raised.shadow(canvas, covered)
            if (picture is CardDrawable) glass.draw(canvas, covered)
        }
        super.onDraw(canvas)
        (if (picture is PhotoCard) raisedPhoto else raised).light(canvas, covered)
    }
}
