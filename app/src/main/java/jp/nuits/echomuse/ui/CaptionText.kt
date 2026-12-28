package jp.nuits.echomuse.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.ReplacementSpan

/** Tells what the user said from the white replies of Muse. */
/** The text size of the captions in sp, also for the whole text of a notice. */
internal const val CAPTION_SP = 24f
private const val USER_CAPTION = 0xFF8FD3FF.toInt()
/** Height of the empty line between messages, compared with a line of text. */
private const val EMPTY_LINE = 0.7f

/** The captions of a call, with [userParts] in their own color, [reactions] as small badges and less room between messages. */
internal fun captionText(
    transcript: String,
    userParts: List<IntRange>,
    reactions: List<IntRange>,
): CharSequence = SpannableString(transcript).apply {
    fun mark(span: Any, start: Int, end: Int) = setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    for (part in userParts) {
        val end = minOf(part.last + 1, length)
        if (part.first < end) mark(ForegroundColorSpan(USER_CAPTION), part.first, end)
    }
    for (part in reactions) if (part.last < length) mark(ReactionSpan(), part.first, part.last + 1)
    for (i in 1 until length) if (transcript[i] == '\n' && transcript[i - 1] == '\n') mark(RelativeSizeSpan(EMPTY_LINE), i, i + 1)
}

/** A small emoji in a rounded badge, like a reaction in a chat. It fits into the height of the line. */
private class ReactionSpan : ReplacementSpan() {
    private fun small(paint: Paint) = Paint(paint).apply { textSize = paint.textSize * SIZE }

    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        fm?.let(paint::getFontMetricsInt)
        return (small(paint).measureText(text, start, end) + 2 * PADDING * paint.textSize).toInt()
    }

    override fun draw(
        canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint,
    ) {
        val emoji = small(paint)
        val padding = PADDING * paint.textSize
        val line = paint.fontMetrics
        val middle = y + (line.ascent + line.descent) / 2
        val half = (line.descent - line.ascent) / 2
        val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BADGE }
        canvas.drawRoundRect(x, middle - half, x + emoji.measureText(text, start, end) + 2 * padding, middle + half, half, half, badge)
        emoji.color = 0xFFFFFFFF.toInt()
        val font = emoji.fontMetrics
        canvas.drawText(text, start, end, x + padding, middle - (font.ascent + font.descent) / 2, emoji)
    }

    private companion object {
        const val SIZE = 0.8f
        const val PADDING = 0.3f
        const val BADGE = 0x33FFFFFF
    }
}
