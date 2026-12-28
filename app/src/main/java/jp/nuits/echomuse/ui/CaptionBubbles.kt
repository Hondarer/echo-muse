package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.ceil

/** The text size of the captions in sp, also for the whole text of a notice. */
internal const val CAPTION_SP = 19f

/** One bubble, with the emoji that Muse gave it. A hint of the app itself is [plain] text without a bubble. */
internal data class CaptionMessage(
    val text: String, val user: Boolean, val reaction: String? = null, val plain: Boolean = false,
)

/** Splits the captions into bubbles. A reply of Muse gets one for each of its paragraphs, like in the Muse app. */
internal fun captionMessages(transcript: String, userParts: List<IntRange>, reactions: List<IntRange>): List<CaptionMessage> {
    val messages = mutableListOf<CaptionMessage>()
    fun reply(from: Int, to: Int) {
        if (from < to) transcript.substring(from, to).split("\n\n").map { it.trim() }.filter { it.isNotEmpty() }
            .forEach { messages += CaptionMessage(it, user = false) }
    }
    var next = 0
    for (part in userParts) {
        if (part.first < next || part.last >= transcript.length) continue
        reply(next, part.first)
        // One space stands between the text and its emoji.
        val reaction = reactions.find { it.first == part.last + 2 && it.last < transcript.length }
        messages += CaptionMessage(transcript.substring(part), user = true, reaction = reaction?.let(transcript::substring))
        next = (reaction?.last ?: part.last) + 1
    }
    reply(next, transcript.length)
    return messages
}

/** The captions of a call as bubbles, the user on the right and Muse on the left. */
internal class CaptionBubbles(context: Context) : LinearLayout(context) {
    private var shown = emptyList<CaptionMessage>()
    private var userColor = 0

    init {
        orientation = VERTICAL
    }

    /** [color] is that of the user's bubbles. */
    fun show(messages: List<CaptionMessage>, color: Int) {
        if (messages == shown && color == userColor) return
        userColor = color
        shown = messages
        while (childCount > messages.size) removeViewAt(childCount - 1)
        for ((i, message) in messages.withIndex()) {
            val bubble = getChildAt(i) as Bubble? ?: Bubble(context).also(::addView)
            bubble.show(message, messages.getOrNull(i - 1), messages.getOrNull(i + 1))
        }
    }

    private inner class Bubble(context: Context) : TextView(context) {
        private var reaction: String? = null
        private val badge = Paint(Paint.ANTI_ALIAS_FLAG)
        private val emoji = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = BADGE_EMOJI
            textAlign = Paint.Align.CENTER
        }

        init {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, CAPTION_SP)
        }

        fun show(message: CaptionMessage, before: CaptionMessage?, after: CaptionMessage?) {
            text = message.text
            reaction = message.reaction
            contentDescription = message.reaction?.let { "${message.text} $it" }
            setTextColor(if (message.user) USER_TEXT else REPLY_TEXT)
            // Bubbles of the same side belong together: little room and small corners between them.
            val joined = before?.user == message.user
            val top = if (joined) SMALL else LARGE
            val bottom = if (after?.user == message.user) SMALL else LARGE
            // The badge hangs out of the bubble, so the view is higher than what it shows as a bubble.
            val hang = if (message.reaction != null) BADGE_HANG else 0
            background = if (message.plain) null else InsetDrawable(GradientDrawable().apply {
                setColor(if (message.user) userColor else REPLY_BUBBLE)
                cornerRadii = if (message.user) floatArrayOf(LARGE, LARGE, top, top, bottom, bottom, LARGE, LARGE)
                else floatArrayOf(top, top, LARGE, LARGE, LARGE, LARGE, bottom, bottom)
            }, 0, 0, 0, hang)
            // A new background brings its own padding, so this comes after it.
            val side = if (message.plain) 0 else PADDING_X
            setPadding(side, PADDING_Y, side, PADDING_Y + hang)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = if (message.user) Gravity.END else Gravity.START
                topMargin = when {
                    before == null || before.reaction != null -> 0
                    joined -> GAP_SAME
                    else -> GAP_OTHER
                }
                if (message.user) leftMargin = INDENT else rightMargin = INDENT
            }
            invalidate()
        }

        /** A text of several lines would take all the width, even if its longest line is shorter. */
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val lines = layout ?: return
            if (lines.lineCount < 2) return
            val width = ceil((0 until lines.lineCount).maxOf { lines.getLineMax(it) }).toInt() + paddingLeft + paddingRight
            if (width < measuredWidth) super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
        }

        /** The emoji in a round badge on the lower right edge of the bubble, with a dark ring that sets it apart. */
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val reaction = reaction ?: return
            val radius = BADGE_SIZE / 2
            val x = width - BADGE_RIGHT - radius
            val y = height - radius
            canvas.drawCircle(x, y, radius, badge.apply { color = BADGE_RING })
            canvas.drawCircle(x, y, radius - BADGE_RING_WIDTH, badge.apply { color = BADGE_FILL })
            val font = emoji.fontMetrics
            canvas.drawText(reaction, x, y - (font.ascent + font.descent) / 2, emoji)
        }
    }

    private companion object {
        const val PADDING_X = 12
        const val PADDING_Y = 6
        const val INDENT = 8
        const val GAP_SAME = 4
        const val GAP_OTHER = 10
        const val LARGE = 20f
        const val SMALL = 5f
        const val BADGE_SIZE = 30f
        const val BADGE_EMOJI = 16f
        const val BADGE_RIGHT = 6f
        const val BADGE_RING_WIDTH = 2f
        /** How much of the badge is below the edge of the bubble. */
        const val BADGE_HANG = 18
        const val BADGE_RING = 0xFF050505.toInt()
        const val BADGE_FILL = 0xFF3A3A3A.toInt()
        const val USER_TEXT = 0xFF14110E.toInt()
        /** The color of the Muse app. */
        const val REPLY_BUBBLE = 0xFF1F1F1F.toInt()
        const val REPLY_TEXT = 0xFFFFFFFF.toInt()
    }
}
