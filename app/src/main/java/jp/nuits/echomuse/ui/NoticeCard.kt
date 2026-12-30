package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.ContinuedTalk
import jp.nuits.echomuse.service.MuseNotice
import java.time.format.DateTimeFormatter

private val TIME = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm")
private val TALK_TIME = DateTimeFormatter.ofPattern("HH:mm")
/** The color of the ring while a notice waits. */
private const val ORANGE = 0xFF000000.toInt() or MuseRingView.COUNTDOWN
private const val NOTICE_FILL = 0xFF0F1B45.toInt()

private fun Context.noticeTitle(name: String, notice: MuseNotice, more: Int): String {
    val title = getString(R.string.notice_title, name, TIME.format(notice.time))
    return if (more > 0) "$title (${getString(R.string.notice_more, more)})" else title
}

private fun Context.roundIcon(image: Int, name: Int, action: () -> Unit) = ImageView(this).apply {
    setImageResource(image)
    contentDescription = context.getString(name)
    background = fill(0x24FFFFFF, 27f)
    setPadding(14, 14, 14, 14)
    setOnClickListener { action() }
}

/** Covers the weather and the music while a notice of Muse waits. Opaque, because they stay behind it. */
@SuppressLint("ViewConstructor")
internal class NoticeCard(context: Context, open: () -> Unit, close: () -> Unit, compact: Boolean = false) : LinearLayout(context) {
    private val large = if (compact) 23 else LARGE
    private val small = if (compact) 18 else SMALL
    /** The card without its padding and the button. */
    private val textWidth = if (compact) StandbyDeckView.WIDTH - 13 - 11 - 54 - 12 else WeatherCard.WIDE - 104
    private val title = context.text(if (compact) 15 else 19, true, ORANGE).apply { maxWidth = if (compact) 540 else TITLE_WIDTH }
    private val body = context.text(large, true).apply { if (compact) isFallbackLineSpacing = false }
    private val count = context.text(if (compact) 13 else 16, true, ORANGE).apply {
        gravity = Gravity.CENTER
        background = fill(0x2EFFD38A, if (compact) 9f else 13f)
        setPadding(if (compact) 9 else 11, 0, if (compact) 9 else 11, 0)
        visibility = GONE
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = fill(NOTICE_FILL, if (compact) WeatherCard.COMPACT_RADIUS else WeatherCard.CARD_RADIUS, ORANGE, 2)
        // The heading looks as far from the left edge as from the top.
        if (compact) setPadding(11, 0, 11, 0) else setPadding(10, 0, 18, 0)
        visibility = GONE
        setOnClickListener { open() }
        val texts = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(title, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(count, LayoutParams(WRAP_CONTENT, if (compact) 18 else 25).apply { marginStart = 12 })
            }, LayoutParams(MATCH_PARENT, if (compact) 19 else 25).apply { topMargin = 7 })
            // The heading stays in place, and the text is centered below it.
            addView(body.apply { gravity = Gravity.CENTER_VERTICAL }, LayoutParams(MATCH_PARENT, 0, 1f).apply {
                marginStart = if (compact) 2 else 6
                topMargin = if (compact) 0 else 2
                bottomMargin = if (compact) 4 else 6
            })
        }
        addView(texts, LayoutParams(0, MATCH_PARENT, 1f))
        addView(context.roundIcon(R.drawable.ic_close, R.string.cd_close, close), LayoutParams(54, 54).apply { marginStart = if (compact) 12 else 14 })
    }

    /** [name] is that of the user's Muse. */
    fun show(name: String, notice: MuseNotice?, more: Int) {
        visibility = if (notice == null) GONE else VISIBLE
        val shown = notice?.let { Triple(name, it, more) }
        if (notice == null || tag == shown) return
        tag = shown
        title.text = context.noticeTitle(name, notice, 0)
        count.visibility = if (more > 0) VISIBLE else GONE
        count.text = context.getString(R.string.notice_more, more)
        val line = notice.text.lineSequence().filter { it.isNotBlank() }.joinToString(" ") { it.trim() }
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
        const val TITLE_WIDTH = 650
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
    private val topic = context.text(if (compact) 22 else 27, true).apply { isFallbackLineSpacing = false }
    private val next = context.text(17, color = SECONDARY).apply { isFallbackLineSpacing = false }
    private val button = context.text(if (compact) 17 else 21, true).apply { gravity = Gravity.CENTER }

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = fill(NOTICE_FILL, if (compact) WeatherCard.COMPACT_RADIUS else WeatherCard.CARD_RADIUS, MINT, 2)
        setPadding(if (compact) 11 else 10, 0, if (compact) 11 else 18, 0)
        visibility = GONE
        setOnClickListener { start() }
        val texts = LinearLayout(context).apply {
            orientation = VERTICAL
            // The heading stands where that of a notice does.
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(title, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(count, LayoutParams(WRAP_CONTENT, if (compact) 18 else 25).apply { marginStart = 12 })
            }, LayoutParams(MATCH_PARENT, if (compact) 19 else 25).apply { topMargin = 7 })
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                addView(topic, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                if (!compact) addView(next, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 2 })
            }, LayoutParams(MATCH_PARENT, 0, 1f).apply {
                // More than in the notice card, so that the text looks as if it began at the same place. A topic often begins with a digit, which looks further left.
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

/** The whole text of a notice. Back keeps the notice, and close removes it. */
@SuppressLint("ViewConstructor")
internal class NoticePage(context: Context, close: () -> Unit) : FrameLayout(context) {
    private val title = context.text(26, true, ORANGE).apply { gravity = Gravity.CENTER_VERTICAL }
    private val body = context.text(0, true).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, CAPTION_SP)
        maxLines = Int.MAX_VALUE
        ellipsize = null
        setLineSpacing(0f, 1.3f)
    }
    private val scroll = scrollView().apply { addView(body, MATCH_PARENT, WRAP_CONTENT) }
    private val images = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val imageScroll = scrollView().apply { addView(images, MATCH_PARENT, WRAP_CONTENT) }
    private var shown: MuseNotice? = null

    /** The notice on the screen, or null while the page is closed. */
    val current get() = shown?.takeIf { visibility == VISIBLE }

    init {
        setBackgroundColor(0xFF0A1230.toInt())
        isClickable = true
        visibility = GONE
        addView(context.roundIcon(R.drawable.ic_back, R.string.cd_back) { hide() }, at(40, 28, 54, 54))
        addView(title, at(112, 28, 730, 54))
        addView(context.roundIcon(R.drawable.ic_close, R.string.cd_close, close), at(866, 28, 54, 54))
        addView(scroll, at(40, 104, 880 + BAR_ROOM, 352))
        addView(imageScroll, at(920 - IMAGE_WIDTH, 104, IMAGE_WIDTH + BAR_ROOM, 352))
    }

    private fun at(x: Int, y: Int, w: Int, h: Int) = LayoutParams(w, h).apply { leftMargin = x; topMargin = y }

    /** Its scrollbar is in the right padding, clear of the content. */
    private fun scrollView() = ScrollView(context).apply {
        setPadding(0, 0, BAR_ROOM, 0)
        scrollBarStyle = SCROLLBARS_OUTSIDE_OVERLAY
    }

    fun hide() {
        visibility = View.GONE
    }

    fun open(name: String, notice: MuseNotice, more: Int) {
        shown = notice
        title.text = context.noticeTitle(name, notice, more)
        body.text = notice.text
        showImages(notice.images)
        scroll.scrollTo(0, 0)
        imageScroll.scrollTo(0, 0)
        visibility = VISIBLE
    }

    /** The pictures stand beside the text, one below the other. */
    private fun showImages(drawables: List<Drawable>) {
        images.removeAllViews()
        for (drawable in drawables) images.addView(ImageView(context).apply {
            setImageDrawable(drawable)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            maxHeight = IMAGE_HEIGHT
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = 12 })
        imageScroll.visibility = if (drawables.isEmpty()) GONE else VISIBLE
        scroll.layoutParams = at(40, 104, (if (drawables.isEmpty()) 880 else 880 - IMAGE_WIDTH - 24) + BAR_ROOM, 352)
    }

    /** Goes on to the next notice when the shown one is gone, or closes the page after the last. Keeps the number of the others right. */
    fun keep(name: String, notices: List<MuseNotice>) {
        val before = current ?: return
        val notice = notices.firstOrNull { it.id == before.id }
        if (notice == null) {
            val next = notices.firstOrNull() ?: return hide()
            return open(name, next, notices.size - 1)
        }
        if (notice.images != before.images) showImages(notice.images)
        shown = notice
        val text = context.noticeTitle(name, notice, notices.size - 1)
        if (title.text.toString() != text) title.text = text
    }

    private companion object {
        const val BAR_ROOM = 16
        const val IMAGE_WIDTH = 400
        /** A square picture fits on the page as a whole. */
        const val IMAGE_HEIGHT = 340
    }
}
