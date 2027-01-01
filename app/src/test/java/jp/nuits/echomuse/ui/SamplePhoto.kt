package jp.nuits.echomuse.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

/** A drawn face in place of a real photo. */
internal object SamplePhoto {
    fun of(w: Int, h: Int): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
        eraseColor(0xFF7FA8C9.toInt())
        val canvas = Canvas(this)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        fun ball(x: Float, y: Float, r: Float, color: Int) = canvas.drawCircle(w * x, h / 2f + w * y, w * r, paint.apply { this.color = color })
        ball(0.5f, 0.62f, 0.36f, 0xFF3E6B54.toInt())
        ball(0.5f, -0.06f, 0.26f, 0xFF3A2A22.toInt())
        ball(0.5f, 0.02f, 0.21f, 0xFFF0C8A4.toInt())
        ball(0.42f, 0f, 0.022f, Color.BLACK)
        ball(0.58f, 0f, 0.022f, Color.BLACK)
    }
}
