package jp.nuits.echomuse.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AlignmentSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.ReplacementSpan
import android.text.style.ScaleXSpan

/** Tells what the user said from the white replies of Muse. */
/** The text size of the captions in sp, also for the whole text of a notice. */
internal const val CAPTION_SP = 24f
private const val USER_CAPTION = 0xFF8FD3FF.toInt()
/** Height of the empty line between messages, compared with a line of text. */
private const val EMPTY_LINE = 0.7f
/** Width of the space before a reaction, compared with a usual one. */
private const val REACTION_GAP = 0.35f
/** How far a reaction moves into the empty right half of a full stop, compared with the text size. */
private const val STOP_ROOM = 0.35f

/**
 * The captions of a call like a chat: [userParts] on the right in their own color, the replies of Muse on the left.
 * [reactions] are small badges, and there is less room between messages.
 */
internal fun captionText(
    transcript: String,
    userParts: List<IntRange>,
    reactions: List<IntRange>,
): CharSequence = SpannableString(transcript).apply {
    fun mark(span: Any, start: Int, end: Int) = setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    for (part in userParts) {
        val end = minOf(part.last + 1, length)
        if (part.first >= end) continue
        mark(ForegroundColorSpan(USER_CAPTION), part.first, end)
        // The alignment belongs to whole paragraphs, and the badge stands in the last one.
        val lineEnd = transcript.indexOf('\n', end).let { if (it < 0) length else it + 1 }
        mark(AlignmentSpan.Standard(Layout.Alignment.ALIGN_OPPOSITE), part.first, lineEnd)
    }
    for (part in reactions) {
        if (part.last >= length) continue
        if (part.first > 0) mark(ScaleXSpan(REACTION_GAP), part.first - 1, part.first)
        val stop = part.first > 1 && transcript[part.first - 2] in "。、"
        mark(ReactionSpan(if (stop) STOP_ROOM else 0f), part.first, part.last + 1)
    }
    for (i in 1 until length) if (transcript[i] == '\n' && transcript[i - 1] == '\n') mark(RelativeSizeSpan(EMPTY_LINE), i, i + 1)
}

/** A small emoji in a rounded badge, like a reaction in a chat, a little above the text. It starts [tuck] text sizes further left. */
private class ReactionSpan(private val tuck: Float) : ReplacementSpan() {
    private fun small(paint: Paint) = Paint(paint).apply { textSize = paint.textSize * SIZE }

    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        fm?.let(paint::getFontMetricsInt)
        return (small(paint).measureText(text, start, end) + (2 * PADDING - tuck) * paint.textSize).toInt()
    }

    override fun draw(
        canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint,
    ) {
        val emoji = small(paint)
        val left = x - tuck * paint.textSize
        val padding = PADDING * paint.textSize
        val line = paint.fontMetrics
        val middle = y + (line.ascent + line.descent) / 2 - RAISE * paint.textSize
        val half = (line.descent - line.ascent) / 2
        val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BADGE }
        canvas.drawRoundRect(left, middle - half, left + emoji.measureText(text, start, end) + 2 * padding, middle + half, half, half, badge)
        emoji.color = 0xFFFFFFFF.toInt()
        val font = emoji.fontMetrics
        canvas.drawText(text, start, end, left + padding, middle - (font.ascent + font.descent) / 2, emoji)
    }

    private companion object {
        const val SIZE = 0.8f
        const val PADDING = 0.3f
        const val RAISE = 0.15f
        const val BADGE = 0x33FFFFFF
    }
}
