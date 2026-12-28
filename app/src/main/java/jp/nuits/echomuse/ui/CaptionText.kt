package jp.nuits.echomuse.ui

import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan

/** Tells what the user said from the white replies of Muse. */
/** The text size of the captions in sp, also for the whole text of a notice. */
internal const val CAPTION_SP = 24f
private const val USER_CAPTION = 0xFF8FD3FF.toInt()
/** Height of the empty line between messages, compared with a line of text. */
private const val EMPTY_LINE = 0.7f

/** The captions of a call, with [userParts] in their own color and less room between messages. */
internal fun captionText(transcript: String, userParts: List<IntRange>): CharSequence = SpannableString(transcript).apply {
    fun mark(span: Any, start: Int, end: Int) = setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    for (part in userParts) {
        val end = minOf(part.last + 1, length)
        if (part.first < end) mark(ForegroundColorSpan(USER_CAPTION), part.first, end)
    }
    for (i in 1 until length) if (transcript[i] == '\n' && transcript[i - 1] == '\n') mark(RelativeSizeSpan(EMPTY_LINE), i, i + 1)
}
