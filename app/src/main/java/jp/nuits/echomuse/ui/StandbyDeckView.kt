package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import jp.nuits.echomuse.R
import jp.nuits.echomuse.phone.CallerCheck
import jp.nuits.echomuse.phone.Dial
import jp.nuits.echomuse.phone.DialActions
import jp.nuits.echomuse.phone.PhoneActions
import jp.nuits.echomuse.phone.PhoneCall
import jp.nuits.echomuse.phone.PhoneEnded
import jp.nuits.echomuse.phone.PhoneNotice
import jp.nuits.echomuse.service.ContinuedTalk
import jp.nuits.echomuse.service.AppIconSet
import jp.nuits.echomuse.service.MuseNotice
import jp.nuits.echomuse.service.MusePictures
import jp.nuits.echomuse.service.NowPlaying
import jp.nuits.echomuse.service.DisasterPicture
import jp.nuits.echomuse.service.PagePicture
import jp.nuits.echomuse.service.WeatherState

/**
 * The card of the standby screen, with the memo, and the music or the weather below it. The card has the size and place of the panels in a call.
 * The memo is always on the side of Muse, so the lower row turns around with the screen.
 */
@SuppressLint("ViewConstructor")
internal class StandbyDeckView(
    context: Context, touch: (String?) -> Unit, openNotice: () -> Unit, closeNotice: () -> Unit, private val detail: NoticeDetail,
    startTalk: () -> Unit = {}, closeTalk: () -> Unit = {}, closeIphone: () -> Unit = {},
    phone: () -> PhoneActions? = { null }, dial: () -> DialActions? = { null }, closeDial: () -> Unit = {}, above: CardAbove? = null, unpin: (String) -> Unit = {},
) : FrameLayout(context) {
    /** The upper one lies on the other and fades in and out. */
    private val pictures = List(2) {
        CallPictureView(context).apply {
            contentDescription = context.getString(R.string.cd_standby_card)
            visibility = INVISIBLE
            open = touch
            touched = { touch(null) }
        }
    }
    /** A shorter memo begins where one with three lines does, as on the screen without a card. */
    private val memoText = context.text(16).apply {
        gravity = Gravity.TOP
        maxLines = 3
        isFallbackLineSpacing = false
        setLineSpacing(3f, 1f)
    }
    private val memo = FrameLayout(context).apply {
        background = fill(WeatherCard.CARD, WeatherCard.COMPACT_RADIUS, WeatherCard.CARD_EDGE, 1)
        setPadding(14, 6, 12, 0)
        addView(memoText, LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
    }
    private val music = MusicCard(context, compact = true)
    private val hours = HourStrip(context)
    private val notice = NoticeCard(context, openNotice, closeNotice, compact = true)
    private val talk = TalkCard(context, startTalk, closeTalk, compact = true)
    private val iphone = IphoneCard(context, closeIphone, compact = true)
    private val dial = DialCard(context, dial, close = closeDial)
    private val phone = PhoneCard(context, phone)
    /** Between the cards of [pictures] and to [dial]. */
    private val frame = CardFrame(context).apply { visibility = GONE }
    /** On a [PinPage]. While that moves, it is not there. */
    private val hold = HoldButton(context, context.getString(R.string.pinned_hold)) { (shown as? PinPage)?.let { unpin(it.entry.id) } }.apply { visibility = GONE }
    private val slide = CardSlide {
        frame.visibility = if (it) VISIBLE else GONE
        arrangeHold(moves = it)
    }
    private var dialed: Dial? = null
    private val back = above?.let { CardSwipe(slide, this.dial, it, ::views) { card -> shown = card; upper = !upper; arrangeHold(moves = false) } }
    private val swipe = Swipe(context, { x, y -> x >= 0 && x < WIDTH && y >= TOP && y < TOP + MusePictures.HEIGHT && back?.begin() == true }, { back?.move(it) }, { back?.end(it) })
    val glass = CardGlass()
    private var shown: Drawable? = null
    private var upper = false
    private var note = ""
    private var playing: NowPlaying? = null
    private var weather = WeatherState()
    /** Muse is on the right. */
    private var mirrored = false
    private var fade = 1f
    private var covered = false

    init {
        clipChildren = false
        glass.back(frame)
        pictures.forEach(glass::back)
        glass.back(detail)
        glass.back(this.dial)
        glass.back(this.phone)
        val room = CallPictureView.ROOM
        for (picture in listOf(frame) + pictures) place(picture, -room, TOP - room, WIDTH + 2 * room, MusePictures.HEIGHT + 2 * room)
        PinPanel.HOLD.run { place(hold, left.toInt(), TOP + top.toInt(), width().toInt(), height().toInt()) }
        place(detail, -NoticeDetail.ROOM, TOP - NoticeDetail.ROOM, WIDTH + 2 * NoticeDetail.ROOM, MusePictures.HEIGHT + 2 * NoticeDetail.ROOM)
        place(memo, 0, ROW, MEMO, ROW_HEIGHT)
        place(music, 0, ROW, WIDTH, ROW_HEIGHT)
        place(hours, 0, ROW, WIDTH, ROW_HEIGHT)
        place(notice, 0, ROW, WIDTH, ROW_HEIGHT)
        place(talk, 0, ROW, WIDTH, ROW_HEIGHT)
        place(iphone, 0, ROW, WIDTH, ROW_HEIGHT)
        place(this.dial, -DialCard.ROOM, TOP - DialCard.ROOM, WIDTH + 2 * DialCard.ROOM, MusePictures.HEIGHT + 2 * DialCard.ROOM)
        place(this.phone, -PhoneCard.ROOM, TOP - PhoneCard.ROOM, WIDTH + 2 * PhoneCard.ROOM, MusePictures.HEIGHT + 2 * PhoneCard.ROOM)
    }

    private fun place(view: View, x: Int, y: Int, w: Int, h: Int) = addView(view, LayoutParams(w, h).apply { leftMargin = x; topMargin = y })

    fun show(card: Drawable?) {
        if (shown === card) return
        change(card)
        arrangeHold(moves = slide.running)
    }

    private fun arrangeHold(moves: Boolean) {
        val wanted = !moves && shown is PinPage
        if (wanted == (hold.visibility == VISIBLE)) return
        hold.visibility = if (wanted) VISIBLE else GONE
        if (wanted) hold.arm()
    }

    private fun change(card: Drawable?) {
        val before = shown
        slide.settle()
        // Nothing is seen behind an open notice, so the next card is there when it goes.
        // The times of the radar are pressed to compare them, so they change at once.
        val atOnce = before == null || detail.isShown || before is DisasterPicture && card is DisasterPicture && card.isOtherTimeOf(before)
        shown = card
        val (lower, top) = pictures
        // With only one kind of card, the same one comes again and again. Nothing should move then.
        if (before is BitmapDrawable && card is BitmapDrawable && before.bitmap.sameAs(card.bitmap)) return (if (upper) top else lower).setImageDrawable(card)
        pictures.forEach { it.animate().cancel() }
        if (card == null) return pictures.forEach { it.clear() }
        upper = !upper
        val next = if (upper) top else lower
        val old = if (upper) lower else top
        val way = (card as? PagePicture)?.way(before) ?: 0
        next.setImageDrawable(card)
        next.visibility = VISIBLE
        if (atOnce) {
            next.alpha = 1f
            old.clear()
        } else if ((card as? PagePicture)?.isChangeOf(before) == true) {
            // The user compares what is there, so it changes at once.
            next.alpha = 1f
            old.clear()
        } else if (way != 0 && !phone.isShown && !dial.isShown) {
            next.alpha = 1f
            old.alpha = 1f
            slide.start(old, next, way > 0) { old.clear() }
        } else if (upper) {
            top.alpha = 0f
            top.animate().alpha(1f).setDuration(FADE_MS).withEndAction { lower.clear() }
        } else {
            lower.alpha = 1f
            top.animate().alpha(0f).setDuration(FADE_MS).withEndAction { top.clear() }
        }
    }

    /** Without [fade], the [card] is there at once: after a call, the user has not seen the one before it for a while, or saw this one in the call. */
    fun show(card: Drawable?, fade: Boolean) {
        if (!fade && card != null && shown !== card) shown = null
        show(card)
    }

    /** The weather fills the place of an empty [note] or of the music. If there is none, the music has the whole width. */
    fun showRow(note: String, playing: NowPlaying?, weather: WeatherState) {
        this.note = note
        this.playing = playing
        this.weather = weather
        arrangeRow()
    }

    /** [x] is 0 while Muse is on the left and 1 on the right. Midway, the parts of the row fade out and change sides. */
    fun turn(x: Float) {
        fade = kotlin.math.abs(1 - 2 * x)
        fadeRow()
        if (mirrored == x >= .5f) return
        mirrored = !mirrored
        memo.layoutParams = (memo.layoutParams as LayoutParams).apply { leftMargin = side(0, MEMO) }
        arrangeRow()
    }

    private fun fadeRow() {
        for (view in listOf(memo, hours, music)) view.alpha = if (covered) 0f else fade
    }

    /** Where a part begins that is [from] the side of Muse. */
    private fun side(from: Int, width: Int) = if (mirrored) WIDTH - from - width else from

    private fun arrangeRow() {
        memo.visibility = if (note.isEmpty()) GONE else VISIBLE
        if (memoText.text.toString() != note) memoText.text = note
        val beside = MEMO + WeatherCard.GAP
        val hourly = when {
            note.isEmpty() -> (if (playing == null) WIDTH else MEMO).let { hours.show(weather, side(0, it), it) }
            playing == null -> hours.show(weather, side(beside, WIDTH - beside), WIDTH - beside)
            else -> hours.show(WeatherState(), 0, MEMO)
        }
        val left = if (note.isEmpty() && !hourly) 0 else beside
        music.show(playing, side(left, WIDTH - left), WIDTH - left)
    }

    /** Call it when the time changes. */
    fun refresh() = hours.refresh()

    fun showNotice(name: String, first: MuseNotice?, more: Int) = notice.show(name, first, more)

    /** It covers a notice as well. */
    fun showTalk(name: String, waiting: ContinuedTalk?, notices: Int, muted: Boolean) = talk.show(name, waiting, notices, muted)

    /** The notice and the talk have to be hidden meanwhile. */
    fun showIphone(arrived: PhoneNotice?, icons: AppIconSet) = iphone.show(arrived, icons)

    /** It covers the card or the notice that is there. */
    fun showPhone(call: PhoneCall?, ended: PhoneEnded?, caller: CallerCheck?, photo: Bitmap? = null) {
        // A call comes at once.
        if (call != null || ended != null) slide.settle()
        phone.show(call, ended, caller, photo)
    }

    /** The user goes back. Returns false if there is nothing to go back from. */
    fun phoneBack() = phone.back() || dial.back()

    /** It covers the card that led to it. It only moves if the user [watched] that card and went on from it or back to it. */
    fun showDial(wanted: Dial?, watched: Boolean) {
        if (wanted === dialed) return
        val before = dialed
        dialed = wanted
        if (wanted == null && back?.dialLeaves == true) return
        slide.settle()
        val card = pictures[if (upper) 1 else 0]
        val moves = watched && shown != null && !detail.isShown && !phone.isShown
        if (before == null && wanted != null && moves) {
            dial.show(wanted)
            rest(card)
            slide.start(card, dial, true) {}
        } else if (wanted == null && moves && dial.left) {
            rest(card)
            // Until then, it still has its content.
            slide.start(dial, card, false) { dial.show(null) }
        } else dial.show(wanted)
    }

    /** The one with the card, and the other. */
    private fun views(): Pair<CallPictureView, CallPictureView>? {
        if (shown == null || detail.isShown || phone.isShown) return null
        val (lower, top) = pictures
        return (if (upper) top to lower else lower to top).also { (card, _) -> rest(card) }
    }

    override fun onInterceptTouchEvent(event: MotionEvent) = swipe.intercept(event)

    /** The cards take the first touch themselves. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) = event.actionMasked != MotionEvent.ACTION_DOWN && swipe.touch(event)

    /** Ends the fade to this [card], which would go on while it moves. */
    private fun rest(card: CallPictureView) {
        pictures.forEach { it.animate().cancel() }
        card.alpha = 1f
        pictures.forEach { if (it !== card) it.clear() }
    }

    /** What the user touches is always at its place. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            slide.settle()
            back?.forget()
        }
        return super.dispatchTouchEvent(event)
    }

    /** Hides the memo, the weather and the music while a card such as a notice takes their place. */
    fun coverRow(covered: Boolean) {
        this.covered = covered
        fadeRow()
    }

    companion object {
        const val WIDTH = MusePictures.WIDTH
        private const val TOP = 16
        private const val ROW = 392
        private const val ROW_HEIGHT = 76
        private const val MEMO = 240
        private const val FADE_MS = 600L
    }
}
