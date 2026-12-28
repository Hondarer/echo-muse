package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import jp.nuits.echomuse.service.EarlyWarningScreen
import kotlin.math.pow
import kotlin.math.sqrt

/** An earthquake early warning over the whole screen, with the waves about where they are now. */
internal class EarlyWarningView(context: Context) : View(context) {
    private var screen: EarlyWarningScreen? = null
    private val fast = wave(0xFF7CC8FF.toInt())
    private val strong = wave(0xFFFF8F8F.toInt())

    private fun wave(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    fun show(new: EarlyWarningScreen?) {
        if (new === screen) return
        screen = new
        visibility = if (new == null) GONE else VISIBLE
        contentDescription = new?.warning?.place
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val shown = screen ?: return
        shown.picture.setBounds(0, 0, width, height)
        shown.picture.draw(canvas)
        val warning = shown.warning
        val occurred = warning.occurred ?: return
        if (warning.cancelled || shown.pixelsPerKm == 0f) return
        val seconds = (System.currentTimeMillis() - occurred.toEpochMilli()) / 1000.0
        val depth = warning.depth.takeWhile(Char::isDigit).toDoubleOrNull() ?: 10.0
        canvas.save()
        canvas.clipRect(DisasterPanel.EARLY_MAP, 0f, width.toFloat(), height.toFloat())
        for ((speed, paint) in listOf(FAST_KM_S to fast, STRONG_KM_S to strong)) {
            val reached = (speed * seconds).pow(2) - depth.pow(2)
            if (seconds > 0 && reached > 0) canvas.drawCircle(shown.x, shown.y, (sqrt(reached) * shown.pixelsPerKm).toFloat(), paint)
        }
        canvas.restore()
        postInvalidateDelayed(FRAME_MS)
    }

    private companion object {
        /** Usual speeds of the first waves and of those that shake most. */
        const val FAST_KM_S = 7.0
        const val STRONG_KM_S = 4.0
        const val FRAME_MS = 100L
    }
}
