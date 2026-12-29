package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.MuseNotice
import jp.nuits.echomuse.service.MusePictures
import jp.nuits.echomuse.service.NowPlaying
import jp.nuits.echomuse.service.WeatherState

/**
 * The card of the standby screen, with the memo, and the music or the weather below it. The card has the size and place of the panels in a call.
 * The lower row keeps its order on both sides of the screen, so that the memo is always on its left.
 */
@SuppressLint("ViewConstructor")
internal class StandbyDeckView(context: Context, touch: (String?) -> Unit, openNotice: () -> Unit, closeNotice: () -> Unit) : FrameLayout(context) {
    /** The upper one lies on the other and fades in and out. */
    private val pictures = List(2) {
        CallPictureView(context).apply {
            contentDescription = context.getString(R.string.cd_standby_card)
            visibility = INVISIBLE
            open = touch
            beside = { touch(null) }
        }
    }
    private val memoText = context.text(16).apply {
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 3
        isFallbackLineSpacing = false
        setLineSpacing(3f, 1f)
    }
    private val memo = FrameLayout(context).apply {
        background = fill(WeatherCard.CARD, WeatherCard.CARD_RADIUS, WeatherCard.CARD_EDGE, 1)
        setPadding(14, 0, 12, 0)
        addView(memoText, LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
    }
    private val music = MusicCard(context, compact = true)
    private val hours = HourStrip(context)
    private val notice = NoticeCard(context, openNotice, closeNotice, compact = true)
    private var shown: Drawable? = null
    private var upper = false

    init {
        clipChildren = false
        val room = CallPictureView.ROOM
        for (picture in pictures) place(picture, -room, TOP - room, WIDTH + 2 * room, MusePictures.HEIGHT + 2 * room)
        place(memo, 0, ROW, MEMO, ROW_HEIGHT)
        place(music, 0, ROW, WIDTH, ROW_HEIGHT)
        place(hours, 0, ROW, WIDTH, ROW_HEIGHT)
        place(notice, 0, ROW, WIDTH, ROW_HEIGHT)
    }

    private fun place(view: View, x: Int, y: Int, w: Int, h: Int) = addView(view, LayoutParams(w, h).apply { leftMargin = x; topMargin = y })

    fun show(card: Drawable?) {
        if (shown === card) return
        val first = shown == null
        shown = card
        val (lower, top) = pictures
        pictures.forEach { it.animate().cancel() }
        if (card == null) return pictures.forEach { it.clear() }
        upper = !upper
        val next = if (upper) top else lower
        next.setImageDrawable(card)
        next.visibility = VISIBLE
        if (first) {
            next.alpha = 1f
            (if (upper) lower else top).clear()
        } else if (upper) {
            top.alpha = 0f
            top.animate().alpha(1f).setDuration(FADE_MS).withEndAction { lower.clear() }
        } else {
            lower.alpha = 1f
            top.animate().alpha(0f).setDuration(FADE_MS).withEndAction { top.clear() }
        }
    }

    /** Also stops touches, and lets go of the large bitmap. */
    private fun CallPictureView.clear() {
        visibility = INVISIBLE
        setImageDrawable(null)
    }

    /** The weather fills the place of an empty [note] or of the music. If there is none, the music has the whole width. */
    fun showRow(note: String, playing: NowPlaying?, weather: WeatherState) {
        memo.visibility = if (note.isEmpty()) GONE else VISIBLE
        if (memoText.text.toString() != note) memoText.text = note
        val beside = MEMO + WeatherCard.GAP
        val hourly = when {
            note.isEmpty() -> hours.show(weather, 0, if (playing == null) WIDTH else MEMO)
            playing == null -> hours.show(weather, beside, WIDTH - beside)
            else -> hours.show(WeatherState(), 0, MEMO)
        }
        val left = if (note.isEmpty() && !hourly) 0 else beside
        music.show(playing, left, WIDTH - left)
    }

    /** Call it when the time changes. */
    fun refresh() = hours.refresh()

    /** It covers the memo and the music. */
    fun showNotice(name: String, first: MuseNotice?, more: Int) = notice.show(name, first, more)

    companion object {
        const val WIDTH = MusePictures.WIDTH
        private const val TOP = 16
        private const val ROW = 392
        private const val ROW_HEIGHT = 76
        private const val MEMO = 240
        private const val FADE_MS = 600L
    }
}
