package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.widget.TextView

/** The middle of a contact's [photo] in a circle. It is gone without one. */
internal class ContactPhoto(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fit = Matrix()

    var photo: Bitmap? = null
        set(value) {
            if (field === value) return
            field = value
            paint.shader = value?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
            visibility = if (value == null) GONE else VISIBLE
            invalidate()
        }

    init {
        visibility = GONE
    }

    override fun onDraw(canvas: Canvas) {
        val shown = photo ?: return
        val scale = maxOf(width / shown.width.toFloat(), height / shown.height.toFloat())
        fit.setScale(scale, scale)
        fit.postTranslate((width - shown.width * scale) / 2, (height - shown.height * scale) / 2)
        paint.shader.setLocalMatrix(fit)
        canvas.drawCircle(width / 2f, height / 2f, minOf(width, height) / 2f, paint)
    }

    companion object {
        /** Texts stand in the middle of a card, or next to the photo. */
        fun TextView.besides(photo: Boolean) {
            gravity = Gravity.CENTER_VERTICAL or if (photo) Gravity.START else Gravity.CENTER_HORIZONTAL
        }
    }
}
