package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.widget.FrameLayout
import jp.nuits.echomuse.R
import jp.nuits.echomuse.phone.Dial
import jp.nuits.echomuse.phone.DialActions
import jp.nuits.echomuse.service.MusePictures
import jp.nuits.echomuse.service.PhotoCards

/** The pictures and cards of the call screen. They change at once, and only follow the finger to what Muse has shown before and after. It has the room for the shadow around it. */
@SuppressLint("ViewConstructor")
internal class CallCards(
    context: Context, open: (String) -> Unit, cards: CardsBeside, actions: () -> DialActions?, closeDial: () -> Unit,
) : FrameLayout(context) {
    private val frame = CardFrame(context).apply { visibility = GONE }
    /** The second one is only there for the card beside it. */
    private var pictures = List(2) {
        CallPictureView(context).apply {
            contentDescription = context.getString(R.string.cd_call_picture)
            visibility = GONE
            this.open = open
        }
    }
    private val dial = DialCard(context, actions, slides = false, closeDial)
    private val slide = CardSlide { frame.visibility = if (it) VISIBLE else GONE }
    private val back = CardSwipe(slide, dial, cards, { (pictures[0] to pictures[1]).takeIf { (view, _) -> view.visibility == VISIBLE && view.drawable != null } }) {
        shown = it
        pictures = pictures.reversed()
    }
    /** The finger went down on the card. */
    private var insideDown = false
    private val swipe = Swipe(context, { x, y -> inside(x, y) && back.begin(onward = false) }, back::move, back::end) { insideDown && back.begin(onward = true) }
    val glass = CardGlass()
    private var shown: Drawable? = null
    private var dialed: Dial? = null

    init {
        clipChildren = false
        glass.back(frame)
        pictures.forEach(glass::back)
        glass.back(dial)
        for (view in listOf(frame) + pictures + dial) addView(view, LayoutParams(MusePictures.WIDTH + 2 * ROOM, MusePictures.HEIGHT + 2 * ROOM))
    }

    /** Something else takes the place of the picture while it is [hidden]. */
    fun show(picture: Drawable?, hidden: Boolean) {
        if (shown !== picture || hidden) slide.settle()
        if (shown !== picture) {
            shown = picture
            pictures[1].clear()
            pictures[0].setImageDrawable(picture)
            (picture as? Animatable)?.start()
        }
        pictures[0].visibility = if (picture != null && !hidden) VISIBLE else GONE
    }

    fun showDial(wanted: Dial?) {
        if (wanted === dialed) return
        dialed = wanted
        if (wanted == null && back.dialLeaves) return
        slide.settle()
        dial.show(wanted)
    }

    /** The user goes back. Returns false if there is nothing to go back from. */
    fun back() = dial.back()

    private fun inside(x: Float, y: Float) = x >= ROOM && y >= ROOM && x < width - ROOM && y < height - ROOM

    /** What the user touches is always at its place. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            slide.settle()
            back.forget()
            insideDown = inside(event.x, event.y)
            // The captions are behind the room for the shadow.
            if (!inside(event.x, event.y)) return false
            PhotoCards.touch(shown)
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onInterceptTouchEvent(event: MotionEvent) = swipe.intercept(event)

    /** Without a card, the touch is for what is behind it. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) =
        swipe.touch(event) && (event.actionMasked != MotionEvent.ACTION_DOWN || inside(event.x, event.y) && back.possible)

    private companion object {
        const val ROOM = CallPictureView.ROOM
    }
}
