package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.widget.ImageView

/** A picture with a soft shadow that falls to the lower right. The padding is the room for the shadow. */
internal class CallPictureView(context: Context) : ImageView(context) {
    private val covered = RectF()
    private val shadow = shadowPaint()

    init {
        scaleType = ScaleType.FIT_CENTER
        setPadding(ROOM, ROOM, ROOM, ROOM)
    }

    override fun onDraw(canvas: Canvas) {
        val picture = drawable
        // The shadow would show through a picture with transparent parts.
        @Suppress("DEPRECATION")
        if (picture != null && picture.opacity == PixelFormat.OPAQUE) {
            covered.set(0f, 0f, picture.intrinsicWidth.toFloat(), picture.intrinsicHeight.toFloat())
            imageMatrix.mapRect(covered)
            covered.offset(paddingLeft.toFloat(), paddingTop.toFloat())
            covered.inset(1f, 1f)
            canvas.drawRect(covered, shadow)
        }
        super.onDraw(canvas)
    }

    companion object {
        const val ROOM = 36
        private const val RADIUS = 14f
        private const val OFFSET = 8f

        /** Draws a black area with the shadow around it. */
        fun shadowPaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF000000.toInt()
            setShadowLayer(RADIUS, OFFSET, OFFSET, 0xB0000000.toInt())
        }
    }
}
