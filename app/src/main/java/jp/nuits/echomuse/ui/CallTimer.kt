package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.util.TypedValue
import android.widget.TextView
import jp.nuits.echomuse.service.TrackProgress

/** How long the user has been able to talk in this call, and the longest that it can last. The color tells when the longest call is almost over. */
@SuppressLint("ViewConstructor")
internal class CallTimer(context: Context) : TextView(context) {
    private var since: Long? = null
    private var limitMs = 0L
    private val tick = Runnable { update() }

    init {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, SIZE)
        includeFontPadding = false
        maxLines = 1
    }

    /** [newSince] is a time of [System.nanoTime] in milliseconds, or null to show nothing. */
    fun show(newSince: Long?, newLimitMs: Long) {
        if (since == newSince && limitMs == newLimitMs) return
        since = newSince
        limitMs = newLimitMs
        update()
    }

    private fun update() {
        removeCallbacks(tick)
        val start = since
        if (start == null) {
            text = ""
            return
        }
        val elapsed = maxOf(0L, System.nanoTime() / 1_000_000 - start)
        text = text(elapsed, limitMs)
        setTextColor(color(elapsed, limitMs))
        if (isAttachedToWindow) postDelayed(tick, 1000 - elapsed % 1000)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        update()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    companion object {
        /** Also of the kind of the call beside it. Both fit to the left of the captions below a card. */
        const val SIZE = 16.2f
        const val NORMAL = 0xFFB4C1DF.toInt()
        const val LATE = 0xFFFFA24A.toInt()
        const val LAST = 0xFFFF5A5A.toInt()

        fun text(elapsedMs: Long, limitMs: Long) = "${TrackProgress.text(elapsedMs)} / ${TrackProgress.text(limitMs)}"

        fun color(elapsedMs: Long, limitMs: Long): Int = when {
            elapsedMs >= limitMs * 95 / 100 -> LAST
            elapsedMs >= limitMs * 90 / 100 -> LATE
            else -> NORMAL
        }
    }
}
