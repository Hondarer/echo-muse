package jp.nuits.echomuse.service

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF

/** Rows of the same height below the heading of a card. [draw] draws one of them with its upper edge at 0. It is called again while the user scrolls. */
internal class ScrolledRows(val count: Int, val height: Float, val top: Float, private val background: Int, private val draw: Canvas.(Int) -> Unit) {
    /** Only the rows that can be seen, so a long list needs no larger picture. */
    fun drawAt(offset: Float, canvas: Canvas, width: Float, bottom: Float) {
        canvas.save()
        canvas.clipRect(0f, top, width, bottom)
        canvas.drawColor(background)
        for (row in (offset / height).toInt().coerceAtLeast(0) until count) {
            val y = top + row * height - offset
            if (y >= bottom) break
            canvas.save()
            canvas.translate(0f, y)
            canvas.draw(row)
            canvas.restore()
        }
        val room = bottom - top
        val length = count * height
        if (length > room) {
            // Where the user is in the list, beside the rows.
            val track = room - 2 * BAR_EDGE
            val bar = (track * room / length).coerceAtLeast(BAR_MIN)
            val y = top + BAR_EDGE + (track - bar) * offset / (length - room)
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
internal abstract class ScrolledPicture(resources: Resources, bitmap: Bitmap, parts: List<Pair<RectF, String>>, private val rows: ScrolledRows?) :
    PagePicture(resources, bitmap, parts) {
    var offset = 0f
        private set
    /** How far the list can move. */
    val range = rows?.let { (it.count * it.height - (bitmap.height - it.top)).coerceAtLeast(0f) } ?: 0f

    init {
        // The picture itself has the start of the list.
        rows?.drawAt(0f, Canvas(bitmap), bitmap.width.toFloat(), bitmap.height.toFloat())
    }

    fun scrollTo(wanted: Float) {
        val next = wanted.coerceIn(0f, range)
        if (next == offset) return
        offset = next
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        super.draw(canvas)
        if (offset > 0) rows?.drawAt(offset, canvas, bitmap.width.toFloat(), bitmap.height.toFloat())
    }
}
