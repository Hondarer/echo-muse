package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import jp.nuits.echomuse.R

/**
 * Does something only after a finger rested on it for [HOLD_MS], so that no number of touches is enough. It fills up meanwhile, and
 * letting go or leaving it calls that off. A touch within [REST_MS] after [arm] does not count: it may still belong to what was there before.
 */
@SuppressLint("ViewConstructor")
internal class HoldButton(context: Context, private val label: String, private val done: () -> Unit) : View(context) {
    private val font = DisasterPanel.paint(26f, true)
    private val area = RectF()
    private val shape = Path()
    private var armedAt = 0L
    private var heldAt = 0L
    private val finish = Runnable {
        heldAt = 0
        invalidate()
        done()
    }

    init {
        contentDescription = label
        // Tells a screen reader that something can be done here. A click alone does nothing.
        isClickable = true
    }

    /** The user has just come here. */
    fun arm() {
        cancel()
        armedAt = SystemClock.uptimeMillis()
        // Its color shows when it is ready.
        postInvalidateDelayed(REST_MS)
    }

    private fun ready() = isEnabled && SystemClock.uptimeMillis() - armedAt >= REST_MS

    private fun cancel() {
        removeCallbacks(finish)
        heldAt = 0
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility") // A click must not be enough.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // A finger that rests here and slips does not go back to another card.
                parent?.requestDisallowInterceptTouchEvent(true)
                if (ready()) {
                    heldAt = SystemClock.uptimeMillis()
                    postDelayed(finish, HOLD_MS)
                    invalidate()
                }
            }
            MotionEvent.ACTION_MOVE -> if (event.x < 0 || event.y < 0 || event.x > width || event.y > height) cancel()
            // Also with a second finger.
            else -> cancel()
        }
        return true
    }

    override fun setEnabled(enabled: Boolean) {
        if (enabled == isEnabled) return
        super.setEnabled(enabled)
        cancel()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) cancel()
    }

    override fun onDetachedFromWindow() {
        cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        area.set(0f, 0f, width.toFloat(), height.toFloat())
        val round = height / 2f
        val held = heldAt != 0L
        canvas.drawRoundRect(area, round, round, DisasterPanel.fill(if (!isEnabled) DisasterPanel.OFF else if (held || !ready()) WAITING else GREEN))
        if (held) {
            shape.reset()
            shape.addRoundRect(area, round, round, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(shape)
            canvas.drawRect(0f, 0f, width * (SystemClock.uptimeMillis() - heldAt).toFloat() / HOLD_MS, height.toFloat(), DisasterPanel.fill(GREEN))
            canvas.restore()
            postInvalidateOnAnimation()
        }
        val text = if (held) context.getString(R.string.dial_holding) else label
        font.color = if (isEnabled) Color.WHITE else DisasterPanel.OFF_ARROW
        canvas.drawText(text, (width - font.measureText(text)) / 2, round - (font.ascent() + font.descent()) / 2, font)
    }

    companion object {
        const val HOLD_MS = 1_000L
        const val REST_MS = 1_000L
        private const val GREEN = 0xFF2E9E5B.toInt()
        private const val WAITING = 0xFF1B6239.toInt()
    }
}
