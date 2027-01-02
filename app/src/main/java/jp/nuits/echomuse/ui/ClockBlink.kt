package jp.nuits.echomuse.ui

import android.graphics.Color
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance

/** The colon of the clock is on for the first half of each second of the wall clock, and off for the other half. */
internal object ClockBlink {
    const val HALF_MS = 500L
    /** A wait that ends this much before a change already belongs to the next state. */
    const val EARLY_MS = 50L

    /** Whether the colon is on, and how long it stays so. */
    data class Phase(val on: Boolean, val nextMs: Long)

    fun at(wallMs: Long): Phase {
        val into = Math.floorMod(wallMs, 2 * HALF_MS)
        return Phase(into < HALF_MS, HALF_MS - into % HALF_MS)
    }

    /** The state after a wait for the end of [was]. A wait that ends a little early still changes it, instead of waiting again for the same one. */
    fun after(was: Boolean, wallMs: Long): Phase {
        val now = at(wallMs)
        return if (now.on == was && now.nextMs <= EARLY_MS) Phase(!was, now.nextMs + HALF_MS) else now
    }
}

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
