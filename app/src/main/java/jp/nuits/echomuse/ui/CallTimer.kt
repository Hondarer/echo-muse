package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.widget.TextView
import jp.nuits.echomuse.service.EchoMuseRuntime
import jp.nuits.echomuse.service.TrackProgress

/** How long the user has been able to talk in this call. The color tells when the longest call is almost over. */
@SuppressLint("ViewConstructor")
internal class CallTimer(context: Context) : TextView(context) {
    private var since: Long? = null
    private val tick = Runnable { update() }

    init {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 15f) // Like the time of the music on the standby screen.
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        includeFontPadding = false
        maxLines = 1
    }

    /** [newSince] is a time of [System.nanoTime] in milliseconds, or null to show nothing. */
    fun show(newSince: Long?) {
        if (since == newSince) return
        since = newSince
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
        text = TrackProgress.text(elapsed)
        setTextColor(color(elapsed, EchoMuseRuntime.MAX_CALL_MS))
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
        const val NORMAL = 0xFFB4C1DF.toInt()
        const val LATE = 0xFFFFA24A.toInt()
        const val LAST = 0xFFFF5A5A.toInt()

        fun color(elapsedMs: Long, limitMs: Long): Int = when {
            elapsedMs >= limitMs * 95 / 100 -> LAST
            elapsedMs >= limitMs * 90 / 100 -> LATE
            else -> NORMAL
        }
    }
}
