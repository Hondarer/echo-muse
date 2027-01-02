package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import jp.nuits.echomuse.R
import jp.nuits.echomuse.phone.PhoneNotice
import jp.nuits.echomuse.service.AppIconSet
import jp.nuits.echomuse.service.CardDrawable
import jp.nuits.echomuse.service.ContinuedTalk
import jp.nuits.echomuse.service.MuseNotice
import jp.nuits.echomuse.service.MusePictures
import java.time.format.DateTimeFormatter

private val TIME = DateTimeFormatter.ofPattern("M/d HH:mm")
private val TALK_TIME = DateTimeFormatter.ofPattern("HH:mm")
/** The color of the ring while a notice waits. */
private const val ORANGE = 0xFF000000.toInt() or MuseRingView.COUNTDOWN
/** Tells what comes from the iPhone from the notices of Muse. */
private const val IPHONE = 0xFF8EC8FF.toInt()
/** As translucent as the other boxes, so what is in the same place has to disappear. */
private const val NOTICE_FILL = WeatherCard.CARD

private fun Context.roundIcon(image: Int, name: Int, action: () -> Unit) = ImageView(this).apply {
    setImageResource(image)
    contentDescription = context.getString(name)
    background = fill(0x24FFFFFF, 27f)
    setPadding(14, 14, 14, 14)
    setOnClickListener { action() }
}

/** Takes the place of the weather and the music while something waits to be read. */
@SuppressLint("ViewConstructor")
internal abstract class LowerCard(context: Context, open: () -> Unit, close: () -> Unit, private val compact: Boolean, private val color: Int, sender: Boolean = false) : LinearLayout(context) {
    private val large = if (compact) 23 else LARGE
    private val small = if (compact) 18 else SMALL
    /** The card without its padding and the button. */
    private val textWidth get() = (if (compact) StandbyDeckView.WIDTH - 14 - 11 - 54 - 12 else WeatherCard.WIDE - 104) - if (icon.visibility == VISIBLE) iconRoom else 0
    private val iconSize = if (compact) 52 else 72
    private val iconGap = if (compact) 10 else 12
    /** The text then begins right below the heading. */
    private val iconRoom = iconSize + iconGap + ICON_START - BODY_START
    /** Only for an app of the iPhone. */
    private val icon = ImageView(context).apply { visibility = GONE }
    private val title = context.text(if (compact) 15 else 19, true, color).apply { maxWidth = if (compact) 440 else TITLE_WIDTH }
    /** The time, or the [sender], who matters more. */
    private val detail = if (sender) context.text(if (compact) 15 else 19, true) else context.text(if (compact) 13 else 16, color = SECONDARY)
    private val body = context.text(large, true).apply { if (compact) isFallbackLineSpacing = false }
    private val count = context.text(if (compact) 13 else 16, true, ORANGE).apply {
        gravity = Gravity.CENTER
        background = fill(0x2EFFD38A, if (compact) 9f else 13f)
        setPadding(if (compact) 9 else 11, 0, if (compact) 9 else 11, 0)
        visibility = GONE
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = fill(NOTICE_FILL, if (compact) WeatherCard.COMPACT_RADIUS else WeatherCard.CARD_RADIUS, color, 2)
        // The heading looks as far from the left edge as from the top.
        if (compact) setPadding(8, 0, 11, 0) else setPadding(10, 0, 18, 0)
        visibility = GONE
        setOnClickListener { open() }
        val texts = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(LinearLayout(context).apply {
                    isBaselineAligned = true
                    addView(title, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                    addView(detail, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                        // Before the slash, as wide as the space after it.
                        marginStart = if (sender) { if (compact) 4 else 5 } else if (compact) 9 else 11
                    })
                }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(count, LayoutParams(WRAP_CONTENT, if (compact) 18 else 25).apply { marginStart = if (compact) 16 else 20 })
            }, LayoutParams(MATCH_PARENT, if (compact) 19 else 25).apply { topMargin = 7 })
            // The heading stays in place, and the text is centered below it.
            addView(body.apply { gravity = Gravity.CENTER_VERTICAL }, LayoutParams(MATCH_PARENT, 0, 1f).apply {
                marginStart = BODY_START
                topMargin = if (compact) 0 else 2
                bottomMargin = if (compact) 4 else 6
            })
        }
        addView(icon, LayoutParams(iconSize, iconSize).apply { marginStart = ICON_START; marginEnd = iconGap })
        addView(texts, LayoutParams(0, MATCH_PARENT, 1f))
        addView(context.roundIcon(R.drawable.ic_close, R.string.cd_close, close), LayoutParams(54, 54).apply { marginStart = if (compact) 12 else 14 })
    }

    /** Before [put], because it takes room from the text. */
    protected fun putIcon(drawable: Drawable?) {
        icon.setImageDrawable(drawable)
        icon.visibility = if (drawable == null) GONE else VISIBLE
        body.layoutParams = (body.layoutParams as LayoutParams).apply { marginStart = if (drawable == null) BODY_START else 0 }
    }

    /** The [text] is large if it fits in one line. */
    protected fun put(heading: String, beside: String, text: String, more: Int, headingColor: Int = color) {
        title.text = heading
        title.setTextColor(headingColor)
        detail.text = beside
        count.visibility = if (more > 0) VISIBLE else GONE
        count.text = context.getString(R.string.notice_more, more)
        val line = text.lineSequence().filter { it.isNotBlank() }.joinToString(" ") { it.trim() }
        body.setTextSize(TypedValue.COMPLEX_UNIT_PX, large.toFloat())
        val fits = body.paint.measureText(line) <= textWidth
        if (!fits) body.setTextSize(TypedValue.COMPLEX_UNIT_PX, small.toFloat())
        body.setLineSpacing(0f, if (fits) 1f else 0.9f)
        body.maxLines = if (fits) 1 else 2
        body.text = line
    }

    private companion object {
        const val LARGE = 30
        const val SMALL = 22
        /** Leaves room for the number of the others after a long name. */
        const val TITLE_WIDTH = 540
        const val ICON_START = 3
        const val BODY_START = 6
    }
}

/** A notice of Muse. It waits until the user closes it. */
@SuppressLint("ViewConstructor")
internal class NoticeCard(context: Context, open: () -> Unit, close: () -> Unit, compact: Boolean = false) : LowerCard(context, open, close, compact, ORANGE) {
    /** [name] is that of the user's Muse. */
    fun show(name: String, notice: MuseNotice?, more: Int) {
        visibility = if (notice == null) GONE else VISIBLE
        val shown = notice?.let { Triple(name, it, more) }
        if (notice == null || tag == shown) return
        tag = shown
        put(context.getString(R.string.notice_heading, name), TIME.format(notice.time), notice.text, more, Color.WHITE)
    }
}

/** What just arrived on the iPhone. It is in front of the other cards for a few seconds, or as long as a call rings. A touch closes it. */
@SuppressLint("ViewConstructor")
internal class IphoneCard(context: Context, close: () -> Unit, compact: Boolean = false) : LowerCard(context, close, close, compact, IPHONE, sender = true) {
    /** The icon may arrive after the notice. */
    fun show(notice: PhoneNotice?, icons: AppIconSet) {
        visibility = if (notice == null) GONE else VISIBLE
        val shown = notice?.let { it to icons[it.app] }
        if (notice == null || tag == shown) return
        tag = shown
        putIcon(if (notice.ringing) null else AppIcon(context, icons[notice.app]))
        val source = when {
            notice.ringing -> context.getString(R.string.phone_ringing)
            // The edge of the card tells that it is from the iPhone.
            else -> notice.appName.ifEmpty { context.getString(R.string.iphone_notice) }
        }
        when {
            notice.ringing -> put(source, "", notice.title.ifEmpty { context.getString(R.string.phone_unknown) }, 0)
            notice.message.isEmpty() -> put(source, "", notice.title, 0, Color.WHITE)
            // The sender stands beside the app, so that the text has all the room below.
            else -> put(source, if (notice.title.isEmpty()) "" else "/ ${notice.title}", notice.message, 0, Color.WHITE)
        }
    }
}

/** Waits for the user to go on with a talk from the phone. Takes the place of a notice, whose orange ring stays. */
@SuppressLint("ViewConstructor")
internal class TalkCard(context: Context, start: () -> Unit, close: () -> Unit, private val compact: Boolean = false) : LinearLayout(context) {
    private val title = context.text(if (compact) 15 else 19, true, MINT)
    private val count = context.text(if (compact) 13 else 16, true, ORANGE).apply {
        gravity = Gravity.CENTER
        background = fill(0x2EFFD38A, if (compact) 9f else 13f)
        setPadding(if (compact) 9 else 11, 0, if (compact) 9 else 11, 0)
    }
    private val topic = context.text(if (compact) 23 else 27, true).apply { isFallbackLineSpacing = false }
    private val next = context.text(17, color = SECONDARY).apply { isFallbackLineSpacing = false }
    private val button = context.text(if (compact) 17 else 21, true).apply { gravity = Gravity.CENTER }

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = fill(NOTICE_FILL, if (compact) WeatherCard.COMPACT_RADIUS else WeatherCard.CARD_RADIUS, MINT, 2)
        setPadding(if (compact) 8 else 10, 0, if (compact) 11 else 18, 0)
        visibility = GONE
        setOnClickListener { start() }
        val texts = LinearLayout(context).apply {
            orientation = VERTICAL
            // The heading stands where that of a notice does.
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(title, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(count, LayoutParams(WRAP_CONTENT, if (compact) 18 else 25).apply { marginStart = if (compact) 16 else 20 })
            }, LayoutParams(MATCH_PARENT, if (compact) 19 else 25).apply { topMargin = 7 })
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                addView(topic, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                if (!compact) addView(next, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 2 })
            }, LayoutParams(MATCH_PARENT, 0, 1f).apply {
                marginStart = if (compact) 5 else 8
                topMargin = if (compact) 0 else 2
                bottomMargin = if (compact) 4 else 10
            })
        }
        addView(texts, LayoutParams(0, MATCH_PARENT, 1f))
        addView(button, LayoutParams(if (compact) 128 else 168, if (compact) 48 else 58).apply { marginStart = 14 })
        addView(context.roundIcon(R.drawable.ic_close, R.string.cd_close, close), LayoutParams(54, 54).apply { marginStart = if (compact) 10 else 14 })
    }

    /** [notices] wait behind this card. */
    fun show(name: String, talk: ContinuedTalk?, notices: Int, muted: Boolean) {
        visibility = if (talk == null) GONE else VISIBLE
        val shown = listOf(name, talk, notices, muted)
        if (talk == null || tag == shown) return
        tag = shown
        title.text = context.getString(R.string.talk_title, name, TALK_TIME.format(talk.time))
        count.visibility = if (notices > 0) VISIBLE else GONE
        count.text = context.getString(R.string.talk_notices, notices)
        topic.text = talk.topic
        next.visibility = if (talk.next.isEmpty()) GONE else VISIBLE
        next.text = context.getString(R.string.talk_next, talk.next)
        isEnabled = !muted
        button.setText(if (muted) R.string.talk_muted else R.string.talk_continue)
        button.setTextColor(if (muted) 0xFFFFFFFF.toInt() else INK)
        button.background = fill(if (muted) 0xE64A5270.toInt() else MINT, 29f)
    }
}

private class NoticePicture(resources: Resources, bitmap: Bitmap) : BitmapDrawable(resources, bitmap), CardDrawable

/** The whole text of a notice, in the size and place of the cards of the standby screen. */
@SuppressLint("ViewConstructor")
internal class NoticeDetail(
    context: Context,
    /** The user touches it, so it has to stay. */
    private val touch: () -> Unit,
    leave: () -> Unit, confirm: () -> Unit, private val open: (MuseNotice) -> Unit,
) : FrameLayout(context), OnGlass {
    private val raised = Raised()
    private val area = RectF()
    private val title = context.text(DisasterPanel.TITLE.toInt(), true).apply { maxWidth = TITLE_WIDTH; isFallbackLineSpacing = false }
    private val time = context.text(DisasterPanel.DETAIL.toInt(), color = SECONDARY).apply { isFallbackLineSpacing = false }
    private val body = context.text(20, true).apply {
        maxLines = Int.MAX_VALUE
        ellipsize = null
        setLineSpacing(0f, 1.3f)
        isFallbackLineSpacing = false
    }
    private val scroll = scrollView().apply { addView(body, MATCH_PARENT, WRAP_CONTENT) }
    private val images = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val imageScroll = scrollView().apply {
        addView(images, MATCH_PARENT, WRAP_CONTENT)
        // The room for the shadows of the pictures scrolls with them.
        setPadding(0, 0, 0, 0)
        images.setPadding(0, 0, BAR_ROOM, SHADOW)
        images.clipToPadding = false
        images.clipChildren = false
    }
    private val position = Position()
    private val earlier = Arrow(R.string.cd_notice_earlier, false)
    private val later = Arrow(R.string.cd_notice_later, true)
    private val back = BackButton(context, onCard = true) { leave() }
    private val done = context.text(18, true).apply {
        setText(R.string.notice_confirm)
        gravity = Gravity.CENTER
        background = fill(DisasterPanel.BUTTON, 12f)
        setOnClickListener { confirm() }
    }
    private var shown: MuseNotice? = null
    /** For a picture of it, which gets its background, shadow and light where it is shown. */
    private var flat = false

    init {
        setPadding(ROOM, ROOM, ROOM, ROOM)
        clipToPadding = false
        setWillNotDraw(false)
        visibility = GONE
        addView(back, at(0, 0, BackButton.WIDTH, BackButton.HEIGHT))
        addView(LinearLayout(context).apply {
            isBaselineAligned = true
            addView(title)
            addView(time, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = DisasterPanel.DETAIL_GAP })
        }, at(DisasterPanel.HEAD.toInt(), 19, RIGHT - DisasterPanel.HEAD.toInt(), 40))
        addView(scroll, at(LEFT, TOP, RIGHT - LEFT + BAR_ROOM, BODY))
        addView(imageScroll, at(RIGHT - IMAGE_WIDTH, TOP, IMAGE_WIDTH + BAR_ROOM, BODY))
        addView(position, at(LEFT, BUTTONS, RIGHT - LEFT - 2 * ARROW - CONFIRM - 2 * GAP - DisasterPanel.POSITION_GAP, 40))
        addView(earlier, at(RIGHT - 2 * ARROW - CONFIRM - 2 * GAP, BUTTONS, ARROW, 40))
        addView(done, at(RIGHT - ARROW - GAP - CONFIRM, BUTTONS, CONFIRM, 40))
        addView(later, at(RIGHT - ARROW, BUTTONS, ARROW, 40))
    }

    private fun at(x: Int, y: Int, w: Int, h: Int) = LayoutParams(w, h).apply { leftMargin = x; topMargin = y }

    /** Its scrollbar is in the right padding, clear of the content. The text fades out where it goes on. */
    private fun scrollView() = ScrollView(context).apply {
        setPadding(0, 0, BAR_ROOM, 0)
        scrollBarStyle = SCROLLBARS_OUTSIDE_OVERLAY
        isScrollbarFadingEnabled = false
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(32)
    }

    private inner class Position : View(context) {
        var value = ""
            set(new) {
                if (field == new) return
                field = new
                contentDescription = new
                invalidate()
            }

        override fun onDraw(canvas: Canvas) = with(DisasterPanel) { canvas.position(value, width.toFloat(), height.toFloat()) }
    }

    private inner class Arrow(name: Int, private val right: Boolean) : View(context) {
        var target: MuseNotice? = null
            set(value) {
                field = value
                isEnabled = value != null
                background = fill(if (value != null) DisasterPanel.BUTTON else DisasterPanel.OFF, 12f)
                invalidate()
            }

        init {
            contentDescription = context.getString(name)
            setOnClickListener { target?.let(open) }
        }

        override fun onDraw(canvas: Canvas) = with(DisasterPanel) {
            canvas.arrow(width / 2f, height / 2f, right, if (isEnabled) Color.WHITE else OFF_ARROW)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val edge = ROOM.toFloat()
        area.set(edge, edge, width - edge, height - edge)
        if (flat) return
        raised.shadow(canvas, area)
        glass.draw(canvas, area)
        raised.light(canvas, area)
    }

    override var glass = CardGlass()
    override var bare = false

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (shown != null && event.actionMasked != MotionEvent.ACTION_MOVE) touch()
        return super.dispatchTouchEvent(event)
    }

    /** Nothing behind it should get a touch. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) = true

    /** [notices] are all that wait, oldest first. [notice] may have left them, or be null for nothing, which comes at once without [fade]. */
    fun show(name: String, notice: MuseNotice?, notices: List<MuseNotice>, fade: Boolean = true) {
        if (notice == null) {
            if (shown == null) return
            shown = null
            if (!fade) {
                animate().cancel()
                visibility = GONE
                return
            }
            animate().alpha(0f).setDuration(FADE_MS).withEndAction { visibility = GONE }
            return
        }
        val index = notices.indexOfFirst { it.id == notice.id }
        // Its pictures can arrive while it is open.
        val now = notices.getOrNull(index) ?: notice
        val before = shown
        shown = now
        val heading = context.getString(R.string.notice_heading, name)
        if (title.text.toString() != heading) title.text = heading
        if (before?.id != now.id) {
            time.text = SHORT_TIME.format(now.time)
            body.text = now.text
            scroll.scrollTo(0, 0)
            imageScroll.scrollTo(0, 0)
        }
        if (before?.id != now.id || before.images != now.images) showImages(now)
        position.value = if (index >= 0 && notices.size > 1) context.getString(R.string.notice_position, index + 1, notices.size) else ""
        earlier.target = notices.getOrNull(index - 1)
        later.target = if (index < 0) null else notices.getOrNull(index + 1)
        if (before == null) {
            animate().cancel()
            alpha = 1f
            visibility = VISIBLE
        }
    }

    /** The pictures stand beside the text, one below the other. */
    private fun showImages(notice: MuseNotice) {
        images.removeAllViews()
        for (drawable in notice.images) images.addView(RaisedImageView(context, small = true).apply {
            setImageDrawable(drawable)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            maxHeight = BODY - SHADOW
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (images.childCount > 0) topMargin = 16 })
        imageScroll.visibility = if (notice.images.isEmpty()) GONE else VISIBLE
        scroll.layoutParams = at(LEFT, TOP, (if (notice.images.isEmpty()) RIGHT - LEFT else RIGHT - LEFT - IMAGE_WIDTH - 18) + BAR_ROOM, BODY)
    }

    /** Without the buttons, the text and the pictures reach further down. */
    private fun flatten() {
        flat = true
        for (button in listOf(back, done, earlier, later, position)) button.visibility = GONE
        for (part in listOf(scroll, imageScroll)) {
            part.isVerticalScrollBarEnabled = false
            part.layoutParams = part.layoutParams.apply { height = MusePictures.HEIGHT - TOP - 20 }
        }
    }

    companion object {
        /** The [notice] as a picture for a call. Only on the main thread. */
        fun picture(context: Context, name: String, notice: MuseNotice): Drawable {
            val view = NoticeDetail(context, {}, {}, {}, {})
            view.show(name, notice, emptyList())
            view.flatten()
            fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size + 2 * ROOM, MeasureSpec.EXACTLY)
            view.measure(exactly(MusePictures.WIDTH), exactly(MusePictures.HEIGHT))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            val bitmap = Bitmap.createBitmap(MusePictures.WIDTH, MusePictures.HEIGHT, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap).apply { translate(-ROOM.toFloat(), -ROOM.toFloat()) })
            bitmap.density = Bitmap.DENSITY_NONE
            return NoticePicture(context.resources, bitmap)
        }

        /** For the shadow, on each side. */
        const val ROOM = CallPictureView.ROOM
        private const val LEFT = 20
        private const val RIGHT = 717
        private const val TOP = 76
        private const val BODY = 224
        private const val BUTTONS = 312
        private const val ARROW = 56
        private const val CONFIRM = 120
        private const val GAP = 8
        private const val BAR_ROOM = 14
        private const val IMAGE_WIDTH = 338
        private const val SHADOW = 11
        private const val TITLE_WIDTH = 500
        private const val FADE_MS = 300L
        private val SHORT_TIME = DateTimeFormatter.ofPattern("M/d HH:mm")
    }
}
