package jp.nuits.echomuse.ui

import android.graphics.Color
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance

/** Hides the colon of a clock without moving the digits beside it. It takes effect with the next drawing. */
internal class ColonSpan : CharacterStyle(), UpdateAppearance {
    var on = true

    override fun updateDrawState(paint: TextPaint) {
        if (on) return
        paint.color = Color.TRANSPARENT
        paint.clearShadowLayer()
    }

    /** [time] with this span on its colon. */
    fun mark(time: String): CharSequence = SpannableString(time).apply {
        val at = time.indexOf(':')
        if (at >= 0) setSpan(this@ColonSpan, at, at + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}
