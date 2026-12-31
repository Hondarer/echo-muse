package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import jp.nuits.echomuse.service.MusePictures
import jp.nuits.echomuse.service.PagePicture
import kotlin.math.abs
import kotlin.math.hypot

/**
 * A finger that moves to the right and so leads back. The first few pixels decide: up, down, to the left and aslant is something else, until the finger goes up.
 * The view that has the cards passes all touches on, and takes them away from what is in it once this has begun.
 */
internal class Swipe(
    context: Context,
    /** The finger went down here and now moves to the right. Returns false if nothing leads back. */
    private val begin: (Float, Float) -> Boolean,
    /** The share of the width of a card. */
    private val move: (Float) -> Unit,
    /** True if the finger went far enough, or fast. */
    private val end: (Boolean) -> Unit,
) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var watching = false
    private var going = false
    private var x = 0f
    private var y = 0f
    /** On the screen, because the cards can move with Muse meanwhile. */
    private var rawX = 0f
    private var rawY = 0f
    private var from = 0f
    private var speed: VelocityTracker? = null

    /** For the touches that go to the views inside. */
    fun intercept(event: MotionEvent): Boolean {
        follow(event)
        return going
    }

    /** For all others. Returns false for those that do not belong to it. */
    fun touch(event: MotionEvent): Boolean {
        // The first one has gone through [intercept].
        if (event.actionMasked == MotionEvent.ACTION_DOWN) return watching
        follow(event)
        return going || watching
    }

    private fun follow(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stop(false)
                x = event.x
                y = event.y
                rawX = event.rawX
                rawY = event.rawY
                // Android has gestures of its own there.
                watching = rawX >= EDGE
                speed = VelocityTracker.obtain()
            }
            MotionEvent.ACTION_MOVE -> if (watching && !going) {
                val right = event.rawX - rawX
                val down = event.rawY - rawY
                if (hypot(right, down) > slop) {
                    going = right > 2 * abs(down) && begin(x, y)
                    watching = going
                    from = event.rawX
                }
            } else if (going) move((event.rawX - from) / MusePictures.WIDTH)
            MotionEvent.ACTION_UP -> {
                val fast = speed?.run { addMovement(event, event.rawX); computeCurrentVelocity(1_000); xVelocity } ?: 0f
                stop(fast > FAST || (event.rawX - from) / MusePictures.WIDTH > FAR && fast > -FAST)
            }
            // Also with a second finger.
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> stop(false)
        }
        speed?.addMovement(event, event.rawX)
    }

    private fun VelocityTracker.addMovement(event: MotionEvent, x: Float) {
        // Without the movement of the view itself.
        val copy = MotionEvent.obtain(event.downTime, event.eventTime, event.actionMasked, x, event.rawY, 0)
        addMovement(copy)
        copy.recycle()
    }

    private fun stop(far: Boolean) {
        val ended = going
        going = false
        watching = false
        speed?.recycle()
        speed = null
        if (ended) end(far)
    }

    private companion object {
        const val EDGE = 32f
        const val FAR = 1 / 3f
        /** Pixels in a second. */
        const val FAST = 900f
    }
}

/** Reads what is above a card, and goes there. The screen may be another one when that is ready. */
internal interface CardAbove {
    /** [show] runs on any thread, or never if there is nothing. */
    fun load(view: String, show: (Drawable) -> Unit)
    /** The user has gone from one card to the other. Returns false if the first one is not there any more. */
    fun go(from: Drawable, to: Drawable): Boolean
}

/** Lets the cards of a view follow a [Swipe] back to the one above, and the card for calling somebody to the one that led to it. */
internal class CardSwipe(
    private val slide: CardSlide, private val dial: DialCard, private val above: CardAbove,
    /** The view with the card, and the one that is free. Null if there is no card or something else covers it. */
    private val views: () -> Pair<CallPictureView, CallPictureView>?,
    /** The other view has the present card from now on. */
    private val turn: (Drawable) -> Unit,
) {
    private var share = 0f
    /** What the finger moves away from. */
    private var card: PagePicture? = null
    private var parent: Drawable? = null
    /** Tells a late card that the finger has left. */
    private var count = 0

    /** Whether [slide] moves for the finger. */
    private var held = false

    /** Whether there is something to go back from. */
    val possible get() = views()?.let { (view, _) -> dial.isShown || (view.drawable as? PagePicture)?.up != null } == true

    fun begin(): Boolean {
        share = 0f
        parent = null
        card = null
        val (view, spare) = views() ?: return false
        if (dial.isShown) {
            if (!dial.first) return false
            slide.hold(dial, view, forward = false) { held = false; if (it) dial.show(null) }
            held = true
            return true
        }
        val picture = view.drawable as? PagePicture ?: return false
        val up = picture.up ?: return false
        val mine = ++count
        card = picture
        above.load(up) { found ->
            view.post {
                if (mine != count || view.drawable !== picture || slide.running || (found as? PagePicture)?.let { it.depth >= picture.depth } != false) return@post
                parent = found
                spare.animate().cancel()
                spare.alpha = 1f
                spare.setImageDrawable(found)
                slide.hold(view, spare, forward = false) { arrived ->
                    held = false
                    (if (arrived) view else spare).clear()
                }
                held = true
                slide.drag(share)
            }
        }
        return true
    }

    fun move(share: Float) {
        this.share = share
        if (held) slide.drag(share)
    }

    fun end(far: Boolean) {
        count++
        val from = card
        val to = parent
        card = null
        parent = null
        // The card is not there yet, or something has ended the movement.
        if (!held) return
        if (from == null) {
            slide.release(far)
            if (far) dial.leave()
        } else {
            val goes = far && to != null && above.go(from, to) { turn(it) }
            slide.release(goes)
        }
    }

    /** The first is there before anything draws the screen again, so the second does not move once more. */
    private fun CardAbove.go(from: Drawable, to: Drawable, turn: (Drawable) -> Unit): Boolean {
        turn(to)
        return go(from, to).also { if (!it) turn(from) }
    }

    /** Whether the card for calling somebody already leaves with the finger. */
    val dialLeaves get() = slide.old === dial && slide.arrives
}
