package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sin

/** The text size of the captions in sp, also for the whole text of a notice. */
internal const val CAPTION_SP = 19f

/** From one line to the next in a bubble, as a part of the text size. Chat apps use about the same. */
private const val CAPTION_LINE = 1.42f

/** One bubble, with the emoji that Muse gave it. A hint of the app itself is [plain] text in the middle, without a bubble. */
internal data class CaptionMessage(
    val text: String, val user: Boolean, val reaction: String? = null, val plain: Boolean = false,
    /** Moving dots stand for the text, which is still to come. */
    val waiting: Boolean = false,
)

/** Splits the captions into bubbles. A reply of Muse gets one for each of its paragraphs, like in the Muse app. */
internal fun captionMessages(
    transcript: String, userParts: List<IntRange>, reactions: List<IntRange>, waiting: IntRange? = null,
): List<CaptionMessage> {
    val messages = mutableListOf<CaptionMessage>()
    fun reply(from: Int, to: Int) {
        if (from < to) transcript.substring(from, to).split("\n\n").map { it.trim() }.filter { it.isNotEmpty() }
            .forEach { messages += CaptionMessage(it, user = false) }
    }
    var next = 0
    for (part in (userParts + listOfNotNull(waiting)).sortedBy { it.first }) {
        if (part.first < next || part.last >= transcript.length) continue
        reply(next, part.first)
        if (part == waiting) {
            messages += CaptionMessage("", user = true, waiting = true)
            next = part.last + 1
            continue
        }
        // One space stands between the text and its emoji.
        val reaction = reactions.find { it.first == part.last + 2 && it.last < transcript.length }
        messages += CaptionMessage(transcript.substring(part), user = true, reaction = reaction?.let(transcript::substring))
        next = (reaction?.last ?: part.last) + 1
    }
    reply(next, transcript.length)
    return messages
}

/** What moves when the captions change: nothing, only the emoji in its frame, or the whole badge. */
internal enum class BadgePop { NONE, EMOJI, BADGE }

/** Only the last line of the user gets an emoji or another one, so an older badge never moves again. */
internal fun badgePop(before: List<CaptionMessage>, after: List<CaptionMessage>): BadgePop {
    fun List<CaptionMessage>.lines() = filter { it.user && !it.waiting }
    val line = after.lines().lastOrNull()
    if (line?.reaction == null) return BadgePop.NONE
    // The first line can leave the captions, and the text of a line can still change. So neither its index nor its text tells it.
    val known = before.lines().lastOrNull().takeIf { before.lines().size >= after.lines().size }
    return when (known?.reaction) {
        line.reaction -> BadgePop.NONE
        null -> BadgePop.BADGE
        else -> BadgePop.EMOJI
    }
}

/** The size of what pops up, from 0 to 1. It grows a little too large on the way. [t] goes from 0 to 1. */
internal fun popScale(t: Float): Float {
    val left = t - 1f
    return 1f + (POP_OVER + 1f) * left * left * left + POP_OVER * left * left
}

/** How far the emoji is tilted, from 0 to 1. It tilts once while the badge grows, and is upright again at the end. */
internal fun popTilt(t: Float): Float {
    if (t <= POP_TILT_FROM || t >= 1f) return 0f
    return sin((t - POP_TILT_FROM) / (1f - POP_TILT_FROM) * PI).toFloat()
}

private const val POP_OVER = 1.9f
private const val POP_TILT_FROM = .25f

/** The captions of a call as bubbles, the user on the right and Muse on the left. */
internal class CaptionBubbles(context: Context) : LinearLayout(context) {
    private var shown = emptyList<CaptionMessage>()
    private var userColor = 0
    private var pop = BadgePop.NONE
    private var popAtMs = 0L
    private val dots = Dots(context)
    private val thinking get() = dots.parent != null

    /** Whether a few bubbles stand at the lower edge instead of the upper one. */
    var low = false
        set(value) {
            field = value
            align()
        }
    /** The height of what can be seen of the end. An earlier bubble is hidden if it does not fit as a whole. Null shows all. */
    var room: Int? = null
        set(value) {
            if (field == value) return
            field = value
            hideCut()
        }

    init {
        orientation = VERTICAL
    }

    private fun align() {
        gravity = if (shown.any { it.plain }) Gravity.CENTER else if (low) Gravity.BOTTOM else Gravity.TOP
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        hideCut()
    }

    private fun hideCut() {
        val from = room?.let { height - it } ?: 0
        for (i in 0 until childCount) getChildAt(i).run { visibility = if (i < childCount - 1 && top < from) INVISIBLE else VISIBLE }
    }

    /** [color] is that of the user's bubbles. While Muse is [thinking], moving dots stand where its reply will appear. */
    fun show(messages: List<CaptionMessage>, color: Int, thinking: Boolean) {
        if (messages == shown && color == userColor && thinking == this.thinking) return
        userColor = color
        badgePop(shown, messages).takeIf { it != BadgePop.NONE }?.let {
            pop = it
            popAtMs = SystemClock.uptimeMillis()
        }
        shown = messages
        val lastOfUser = messages.indexOfLast { it.user && !it.waiting }
        align()
        removeView(dots)
        while (childCount > messages.size) removeViewAt(childCount - 1)
        for ((i, message) in messages.withIndex()) {
            val bubble = getChildAt(i) as Bubble? ?: Bubble(context).also(::addView)
            bubble.show(message, messages.getOrNull(i - 1), messages.getOrNull(i + 1) ?: REPLY.takeIf { thinking })
            bubble.popping = i == lastOfUser
            // Keeps the badge in front of the next bubble, also if that one has a badge.
            bubble.translationZ = if (message.reaction != null) (messages.size - i).toFloat() else 0f
        }
        if (thinking) {
            dots.settle(REPLY, messages.lastOrNull(), null)
            addView(dots)
        }
    }

    /** Gives the view of [message] its shape and its place. Returns how much of the view is below the bubble. */
    private fun View.settle(message: CaptionMessage, before: CaptionMessage?, after: CaptionMessage?): Int {
        // Bubbles of the same side belong together: little room and small corners between them.
        val joined = before?.user == message.user
        val top = if (joined) SMALL else LARGE
        val bottom = if (after?.user == message.user) SMALL else LARGE
        // The badge hangs out of the bubble, so the view is higher than what it shows as a bubble.
        val hang = if (message.reaction != null) BADGE_HANG + BADGE_EDGE else 0
        background = if (message.plain) null else InsetDrawable(GradientDrawable().apply {
            setColor(if (message.user) userColor else REPLY_BUBBLE)
            cornerRadii = if (message.user) floatArrayOf(LARGE, LARGE, top, top, bottom, bottom, LARGE, LARGE)
            else floatArrayOf(top, top, LARGE, LARGE, LARGE, LARGE, bottom, bottom)
        }, 0, 0, 0, hang)
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = if (message.plain) Gravity.CENTER_HORIZONTAL else if (message.user) Gravity.END else Gravity.START
            // The badge of the bubble above hangs into the gap and does not widen it.
            topMargin = if (before == null) 0
                else (if (joined) GAP_SAME else GAP_OTHER) - if (before.reaction != null) BADGE_HANG + BADGE_EDGE else 0
            if (message.plain) bottomMargin = this@CaptionBubbles.paddingTop
            else if (message.user) leftMargin = INDENT else rightMargin = INDENT
        }
        return hang
    }

    private inner class Bubble(context: Context) : TextView(context) {
        private var reaction: String? = null
        /** The dots have the place of the text, so that the bubble stays where it is when the text arrives. */
        private var waiting = false
        /** Whether the current or last [pop] is that of this bubble. */
        var popping = false
        private val badge = Paint(Paint.ANTI_ALIAS_FLAG)
        private val waitingDots = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = USER_TEXT }
        private val emoji = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = BADGE_EMOJI
            textAlign = Paint.Align.CENTER
        }

        init {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, CAPTION_SP)
            // The Japanese font would otherwise set its own line height.
            isFallbackLineSpacing = false
            lineHeight = (textSize * CAPTION_LINE).roundToInt()
            outlineProvider = null
        }

        fun show(message: CaptionMessage, before: CaptionMessage?, after: CaptionMessage?) {
            text = message.text
            reaction = message.reaction
            waiting = message.waiting
            contentDescription = message.reaction?.let { "${message.text} $it" }
            alpha = if (message.plain) HINT else 1f
            setTextColor(if (message.user) USER_TEXT else REPLY_TEXT)
            val hang = settle(message, before, after)
            // A new background brings its own padding, so this comes after it.
            val side = if (message.plain) 0 else PADDING_X
            setPadding(side, PADDING_Y, side, PADDING_Y + hang)
            invalidate()
        }

        /**
         * A text of several lines would take all the width, even if its longest line is shorter.
         * The emoji reaches up to the last line, so that line ends before it.
         */
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val limit = MeasureSpec.getSize(widthMeasureSpec)
            fun lineWidth(line: Int) = ceil(layout.getLineMax(line)).toInt()
            fun longest() = paddingLeft + (0 until layout.lineCount).maxOf(::lineWidth) + paddingRight
            fun withBadge() = if (reaction == null) 0 else paddingLeft + lineWidth(layout.lineCount - 1) + BADGE_ROOM
            if (layout == null) return
            if (waiting) {
                setMeasuredDimension(DOTS_WIDTH, measuredHeight)
                return
            }
            if (withBadge() > limit) {
                // The text breaks earlier, and the badge gets what is left on the right.
                super.onMeasure(MeasureSpec.makeMeasureSpec(limit - BADGE_ROOM + paddingRight, MeasureSpec.AT_MOST), heightMeasureSpec)
                setMeasuredDimension(maxOf(longest(), withBadge()), measuredHeight)
                return
            }
            val width = maxOf(longest(), withBadge())
            if (width != measuredWidth) super.onMeasure(MeasureSpec.makeMeasureSpec(minOf(width, limit), MeasureSpec.EXACTLY), heightMeasureSpec)
        }

        /**
         * The emoji on the lower right edge of the bubble, in a wide frame with the color of Muse's bubbles.
         * A dark edge sets the frame off from the bubbles, like in the Muse app.
         * A new badge pops up from its lower edge, and the emoji hops and tilts once.
         */
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (waiting) {
                drawDots(canvas, waitingDots)
                return
            }
            val text = reaction ?: return
            val right = width - BADGE_RIGHT
            val bottom = (height - BADGE_EDGE).toFloat()
            val top = bottom - BADGE_HEIGHT
            val middle = right - BADGE_WIDTH / 2
            val t = if (popping && pop != BadgePop.NONE) ((SystemClock.uptimeMillis() - popAtMs) / POP_MS).coerceIn(0f, 1f) else 1f
            val scale = popScale(t)
            val tilt = popTilt(t)
            val saved = canvas.save()
            // From the lower edge, since the view ends there and would cut off what grows beyond it.
            if (pop == BadgePop.BADGE) canvas.scale(scale, scale, middle, height.toFloat())
            fun frame(edge: Int, color: Int) = canvas.drawRoundRect(
                right - BADGE_WIDTH - edge, top - edge, right + edge, bottom + edge,
                BADGE_HEIGHT / 2 + edge, BADGE_HEIGHT / 2 + edge, badge.apply { this.color = color },
            )
            frame(BADGE_EDGE, EDGE)
            frame(0, REPLY_BUBBLE)
            val font = emoji.fontMetrics
            if (pop == BadgePop.EMOJI) canvas.scale(scale, scale, middle, top + BADGE_HEIGHT / 2)
            canvas.translate(0f, -POP_HOP * tilt)
            canvas.rotate(POP_ANGLE * tilt, middle, bottom)
            canvas.drawText(text, middle, top + (BADGE_HEIGHT - font.ascent - font.descent) / 2, emoji)
            canvas.restoreToCount(saved)
            if (t < 1f) postInvalidateOnAnimation()
        }
    }

    /** Three dots that light up one after the other, like in a chat while the other side is typing. As high as a line of text. */
    private class Dots(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = REPLY_TEXT }

        init {
            // The line with the state of the call says the same in words.
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val text = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, CAPTION_SP, resources.displayMetrics)
            setMeasuredDimension(DOTS_WIDTH, (text * CAPTION_LINE).roundToInt() + 2 * PADDING_Y)
        }

        override fun onDraw(canvas: Canvas) = drawDots(canvas, paint)
    }

    private companion object {
        /** Draws the next moment of the moving dots into the middle of the view. */
        fun View.drawDots(canvas: Canvas, paint: Paint) {
            val now = SystemClock.uptimeMillis() % DOTS_MS / DOTS_MS.toFloat()
            for (i in 0..2) {
                // Each dot rises and fades within the first half of its turn, and rests in the other one.
                val turn = (now - i * DOT_DELAY + 1f) % 1f
                val lit = if (turn < .5f) sin(turn * 2 * PI).toFloat() else 0f
                paint.alpha = (255 * (.35f + .65f * lit)).roundToInt()
                canvas.drawCircle(width / 2f + (i - 1) * DOT_STEP, height / 2f + DOT_RISE * (.5f - lit), DOT_RADIUS, paint)
            }
            postInvalidateDelayed(DOTS_FRAME_MS)
        }

        /** Stands for the reply that Muse is thinking about. */
        val REPLY = CaptionMessage("", user = false)
        const val DOTS_WIDTH = 72
        const val DOTS_MS = 1200L
        const val DOTS_FRAME_MS = 40L
        const val DOT_DELAY = .15f
        const val DOT_STEP = 15f
        const val DOT_RISE = 5f
        const val DOT_RADIUS = 4.5f
        /** The brightness of a hint, as a part of that of the captions. */
        const val HINT = 0.8f
        const val PADDING_X = 12
        const val PADDING_Y = 8
        /** What even a long bubble leaves free on the other side, so that the two sides are easy to tell apart. */
        const val INDENT = 40
        const val GAP_SAME = 4
        const val GAP_OTHER = 10
        const val LARGE = 20f
        const val SMALL = 5f
        const val BADGE_WIDTH = 48f
        const val BADGE_HEIGHT = 36f
        const val BADGE_EDGE = 3
        const val BADGE_EMOJI = 26f
        const val BADGE_RIGHT = 13f
        /** How much of the badge, without its dark edge, is below the bubble. */
        const val BADGE_HANG = 9
        /** From the end of the last line to the right edge of a bubble with a badge. */
        const val BADGE_ROOM = 69
        const val POP_MS = 300f
        const val POP_HOP = 4f
        const val POP_ANGLE = 12f
        const val USER_TEXT = 0xFF14110E.toInt()
        /** The color of the Muse app. */
        const val REPLY_BUBBLE = 0xFF1F1F1F.toInt()
        const val EDGE = 0xFF050505.toInt()
        const val REPLY_TEXT = 0xFFFFFFFF.toInt()
    }
}
