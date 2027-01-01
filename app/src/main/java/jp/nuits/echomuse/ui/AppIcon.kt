package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import jp.nuits.echomuse.R

/** The icon of an app of the iPhone with round corners, or a bell for an app without one, so that the texts stay in line. */
internal class AppIcon(context: Context, private val icon: Bitmap?) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        if (icon == null) color = 0x2CFFFFFF else shader = BitmapShader(icon, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }
    private val bell = if (icon != null) null else requireNotNull(context.getDrawable(R.drawable.ic_bell)).mutate().apply { setTint(SECONDARY) }

    override fun draw(canvas: Canvas) {
        val area = RectF(bounds)
        if (icon != null) paint.shader.setLocalMatrix(Matrix().apply {
            setRectToRect(RectF(0f, 0f, icon.width.toFloat(), icon.height.toFloat()), area, Matrix.ScaleToFit.FILL)
        })
        canvas.drawRoundRect(area, area.width() * CORNER, area.height() * CORNER, paint)
        bell?.run {
            val inset = this@AppIcon.bounds.width() / 5
            setBounds(this@AppIcon.bounds.left + inset, this@AppIcon.bounds.top + inset, this@AppIcon.bounds.right - inset, this@AppIcon.bounds.bottom - inset)
            draw(canvas)
        }
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        /** As round as on the iPhone. */
        const val CORNER = .224f
    }
}
