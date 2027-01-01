package jp.nuits.echomuse.service

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.widget.OverScroller

/**
 * Rows of the same height between [top], below the heading of a card, and [bottom], a little above its lower edge.
 * [draw] draws one of them with its upper edge at 0. It is called again while the user scrolls.
 */
internal class ScrolledRows(
    val count: Int, val height: Float, private val gap: Float, val top: Float, val bottom: Float,
    /** The view that a touch on a row opens while the list is scrolled this far. */
    val open: (Int, Float) -> String? = { _, _ -> null },
    private val draw: Canvas.(Int) -> Unit,
) {
    /** The space below the last row does not count. */
    val range = (count * height - gap - (bottom - top)).coerceAtLeast(0f)

    fun at(y: Float, offset: Float): Int? {
        val along = y - top + offset
        return if (y < top || y >= bottom || along % height >= height - gap) null else (along / height).toInt().takeIf { it < count }
    }

    /** Only the rows that can be seen, so a long list needs no larger picture. */
    fun drawAt(offset: Float, canvas: Canvas, width: Float) {
        canvas.save()
        canvas.clipRect(0f, top, width, bottom)
        for (row in (offset / height).toInt().coerceAtLeast(0) until count) {
            val y = top + row * height - offset
            if (y >= bottom) break
            canvas.save()
            canvas.translate(0f, y)
            canvas.draw(row)
            canvas.restore()
        }
        val room = bottom - top
        if (range > 0) {
            // Where the user is in the list, beside the rows.
            val track = room - 2 * BAR_EDGE
            val bar = (track * room / (room + range)).coerceAtLeast(BAR_MIN)
            val y = top + BAR_EDGE + (track - bar) * offset / range
            canvas.drawRoundRect(width - 13, y, width - 7, y + bar, 3f, 3f, BAR)
        }
        canvas.restore()
    }

    private companion object {
        const val BAR_EDGE = 8f
        const val BAR_MIN = 36f
        val BAR = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x73, 0x89, 0xA9) }
    }
}

/** A card with a list that scrolls. Its heading, with the arrow, stays. Without [rows] it is like any other. Only the main thread scrolls. */
internal abstract class ScrolledPicture(resources: Resources, bitmap: Bitmap, parts: List<Pair<RectF, String>>, private val rows: ScrolledRows?, start: Float = 0f) :
    PagePicture(resources, bitmap, parts) {
    var offset = 0f
        private set
    /** How far the list can move. */
    val range = rows?.range ?: 0f

    init {
        // The picture itself has the list as it opens.
        offset = start.coerceIn(0f, range)
        rows?.drawAt(offset, Canvas(bitmap), bitmap.width.toFloat())
    }
    private val opened = offset
    /** Moves the list on after the finger. It belongs to the card, because the card can change from the view of a call to that of the standby screen meanwhile. */
    var fling: OverScroller? = null

    /** The next step of the [fling]. Returns false if there is none. */
    fun goOn(): Boolean {
        val moving = fling ?: return false
        if (moving.computeScrollOffset()) scrollTo(moving.currY.toFloat()) else fling = null
        return fling != null
    }

    override fun at(x: Float, y: Float): String? = super.at(x, y) ?: rows?.run { at(y, offset)?.let { open(it, offset) } }

    fun scrollTo(wanted: Float) {
        val next = wanted.coerceIn(0f, range)
        if (next == offset) return
        offset = next
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val list = rows.takeIf { offset != opened } ?: return super.draw(canvas)
        // The rows are translucent, so those in the picture must not be below them.
        canvas.save()
        canvas.clipOutRect(0f, list.top, bitmap.width.toFloat(), list.bottom)
        super.draw(canvas)
        canvas.restore()
        list.drawAt(offset, canvas, bitmap.width.toFloat())
    }
}
