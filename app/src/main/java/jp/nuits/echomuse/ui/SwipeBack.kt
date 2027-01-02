package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.MotionEvent
import android.view.ViewConfiguration
import jp.nuits.echomuse.service.MusePictures
import jp.nuits.echomuse.service.PagePicture
import kotlin.math.abs
import kotlin.math.hypot

/**
 * When a finger that moves to the right or to the left leads to another card. To try other values without a new build:
 * `adb shell settings put global echo_muse_swipe 0.2,400,24,1.5`, and `settings delete global echo_muse_swipe` for these ones.
 */
internal data class SwipeFeel(
    /** The share of the width of a card from which on the finger can go up at any speed. */
    val far: Float = .2f,
    /** Pixels in a second from which on [least] pixels are enough. */
    val fast: Float = 400f,
    /** A touch that slips a little is fast, too. */
    val least: Float = 24f,
    /** How much more to the side than up or down. */
    val aslant: Float = 1.5f,
) {
    companion object {
        const val SETTING = "echo_muse_swipe"

        /** Null if [text] is not four numbers that make sense. */
        fun of(text: String?): SwipeFeel? {
            val (far, fast, least, aslant) = text?.split(',')?.map { it.trim().toFloatOrNull() ?: return null }?.takeIf { it.size == 4 } ?: return null
            return SwipeFeel(far, fast, least, aslant).takeIf { far in .02f..1f && fast in 50f..10_000f && least in 0f..740f && aslant in .5f..10f }
        }
    }
}

/**
 * A finger that moves to the right and so leads back or to the card before, or to the left and so leads to the [next] card where there is one. The first few pixels decide:
 * up, down and aslant is something else, until the finger goes up.
 * The view that has the cards passes all touches on, and takes them away from what is in it once this has begun.
 */
internal class Swipe(
    private val context: Context,
    /** The finger went down here and now moves to the right. Returns false if nothing leads back. */
    private val begin: (Float, Float) -> Boolean,
    /** The share of the width of a card, in the direction in which the finger began. */
    private val move: (Float) -> Unit,
    /** True if the finger went far enough, or fast. */
    private val end: (Boolean) -> Unit,
    /** As [begin], for a finger that moves to the left. */
    private val next: () -> Boolean = { false },
) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var feel = SwipeFeel()
    private var watching = false
    private var going = false
    /** 1 to the right, -1 to the left. */
    private var side = 1
    private var x = 0f
    private var y = 0f
    /** On the screen, because the cards can move with Muse meanwhile. */
    private var rawX = 0f
    private var rawY = 0f
    private var from = 0f
    /** When the finger was where: time and place, the latest last. */
    private val path = ArrayDeque<Pair<Long, Float>>()

    /** For the touches that go to the views inside. */
    fun intercept(event: MotionEvent) = follow(event)

    /** For all others. Returns false for those that do not belong to it. */
    fun touch(event: MotionEvent): Boolean {
        // The first one has gone through [intercept].
        if (event.actionMasked == MotionEvent.ACTION_DOWN) return watching
        val mine = watching
        return follow(event) || mine
    }

    /** Whether the touch belongs to the swipe, also if it ends it. */
    private fun follow(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stop(false)
                feel = SwipeFeel.of(runCatching { Settings.Global.getString(context.contentResolver, SwipeFeel.SETTING) }.getOrNull()) ?: SwipeFeel()
                x = event.x
                y = event.y
                rawX = event.rawX
                rawY = event.rawY
                path.clear()
                path += event.eventTime to event.rawX
                // Android has gestures of its own there.
                watching = rawX >= EDGE
            }
            MotionEvent.ACTION_MOVE -> {
                go(event)
                return going
            }
            MotionEvent.ACTION_UP -> {
                // A quick finger can go up before any movement was told.
                go(event)
                if (!going) return false.also { stop(false) }
                val way = side * (event.rawX - rawX)
                val speed = side * speed(event)
                val far = way >= feel.least && speed >= feel.fast || way >= feel.far * MusePictures.WIDTH && speed > -feel.fast
                log(event, "speed=${speed.toInt()} ${if (!far) "stays" else if (side > 0) "back" else "next"}")
                stop(far)
                return true
            }
            // Also with a second finger.
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> return going.also { stop(false) }
        }
        return false
    }

    private fun go(event: MotionEvent) {
        if (!watching) return
        path += event.eventTime to event.rawX
        while (path.size > 2 && path[1].first <= event.eventTime - RECENT_MS) path.removeFirst()
        if (!going) {
            val right = event.rawX - rawX
            val down = event.rawY - rawY
            if (hypot(right, down) <= slop) return
            val aside = abs(right) > feel.aslant * abs(down)
            side = if (right > 0) 1 else -1
            // Android has gestures of its own at the right edge, too.
            going = aside && if (right > 0) begin(x, y) else rawX < context.resources.displayMetrics.widthPixels - EDGE && next()
            watching = going
            from = event.rawX
            if (right != 0f && !aside) log(event, "aslant")
        } else move(side * (event.rawX - from) / MusePictures.WIDTH)
    }

    /** Over the last moment, in pixels in a second. A finger that rests before it goes up has none. */
    private fun speed(event: MotionEvent): Float {
        val (time, place) = path.first()
        return (event.rawX - place) * 1_000 / (event.eventTime - time).coerceAtLeast(1)
    }

    private fun log(event: MotionEvent, result: String) {
        Log.i(TAG, "right=${(event.rawX - rawX).toInt()} down=${(event.rawY - rawY).toInt()} ms=${event.eventTime - event.downTime} $result")
    }

    private fun stop(far: Boolean) {
        val ended = going
        going = false
        watching = false
        if (ended) end(far)
    }

    companion object {
        const val TAG = "EchoMuseSwipe"
        private const val EDGE = 32f
        private const val RECENT_MS = 100L
    }
}

/** Reads what is above a card or beside it in the order of the turns, and goes there. The screen may be another one when that is ready. */
internal interface CardAbove {
    /** [show] runs on any thread, or never if there is nothing. */
    fun load(view: String, show: (Drawable) -> Unit)
    /** The user has gone from one card to the other. Returns false if the first one is not there any more. */
    fun go(from: Drawable, to: Drawable): Boolean
    /** Draws the card whose turn comes after [from], which is shown, or before it if it is not [onward]. [show] runs on any thread, with null if there is no other one. */
    fun loadBeside(from: Drawable, onward: Boolean, show: (Drawable?) -> Unit) = show(null)
    /** As [go], to the card of [loadBeside]. */
    fun goBeside(from: Drawable, to: Drawable): Boolean = false
}

/** Lets the cards of a view follow a [Swipe] back to the one above, or to the ones beside it in the order of the turns, and the card for calling somebody to the one that led to it. */
internal class CardSwipe(
    private val slide: CardSlide, private val dial: DialCard, private val above: CardAbove,
    /** The view with the card, and the one that is free. Null if there is no card or something else covers it. */
    private val views: () -> Pair<CallPictureView, CallPictureView>?,
    /** The other view has the present card from now on. */
    private val turn: (Drawable) -> Unit,
) {
    private var share = 0f
    /** What the finger moves away from. */
    private var card: Drawable? = null
    /** Where it moves to. */
    private var target: Drawable? = null
    /** It goes to the next card, from the right. */
    private var onward = false
    /** It goes to a card beside the present one and not to the one above. */
    private var beside = false
    /** There is no other card, so the present one gives way only a little. */
    private var stuck = false
    /** Tells a late card that the finger has left. */
    private var count = 0
    /** The finger has gone back already, but the card is not there yet. */
    private var waits = false

    /** Whether [slide] moves for the finger. */
    private var held = false

    /** Whether there is something to go back from. */
    val possible get() = views()?.let { (view, _) -> dial.isShown || (view.drawable as? PagePicture)?.up != null } == true

    /** Back to the one above. */
    fun begin(): Boolean {
        share = 0f
        forget()
        val (view, spare) = views() ?: return false
        if (dial.isShown) {
            if (!dial.first) return false
            slide.hold(dial, view, forward = false) { held = false; if (it) dial.show(null) }
            held = true
            return true
        }
        val picture = view.drawable as? PagePicture ?: return false
        val up = picture.up ?: return false
        onward = false
        beside = false
        follow(view, spare, picture) { show -> above.load(up, show) }
        return true
    }

    /** As [begin], for the next card or the one before. The card for calling somebody still leads back. */
    fun beside(onward: Boolean): Boolean {
        if (dial.isShown) return !onward && begin()
        share = 0f
        forget()
        val (view, spare) = views() ?: return false
        val picture = view.drawable ?: return false
        this.onward = onward
        beside = true
        follow(view, spare, picture) { show -> above.loadBeside(picture, onward, show) }
        return true
    }

    /** Both cards follow the finger as soon as the other one is there. */
    private fun follow(view: CallPictureView, spare: CallPictureView, picture: Drawable, load: ((Drawable?) -> Unit) -> Unit) {
        val mine = ++count
        val start = SystemClock.uptimeMillis()
        card = picture
        load { found ->
            view.post {
                val ms = SystemClock.uptimeMillis() - start
                Log.i(Swipe.TAG, "card ${if (!beside) "above" else if (onward) "after it" else "before it"} after $ms ms${if (waits) ", the finger has gone" else ""}")
                if (mine != count || views()?.first !== view || view.drawable !== picture || dial.isShown || slide.running) return@post
                if (waits && ms > WAIT_MS) return@post forget()
                if (!beside && (found as? PagePicture)?.let { it.depth >= (picture as PagePicture).depth } != false) return@post forget()
                // A quick finger has gone, so nothing could give way to it.
                if (found == null && waits) return@post forget()
                target = found
                stuck = found == null
                spare.animate().cancel()
                spare.alpha = 1f
                spare.setImageDrawable(found)
                slide.hold(view, spare, forward = onward) { arrived ->
                    held = false
                    (if (arrived) view else spare).clear()
                }
                held = true
                if (waits) end(true) else move(share)
            }
        }
    }

    fun move(share: Float) {
        this.share = share
        if (held) slide.drag(if (stuck) share * GIVES else share)
    }

    fun end(far: Boolean) {
        // A quick finger is gone before the card is there. It goes on as soon as it is.
        if (far && !held && card != null && target == null) {
            waits = true
            return
        }
        val from = card
        val to = target
        val aside = beside
        forget()
        // Something has ended the movement.
        if (!held) return
        if (from == null) {
            slide.release(far)
            if (far) dial.leave()
        } else slide.release(far && to != null && go(from, to, aside))
    }

    /** What is still on its way does not count any more, because the user touches something again. */
    fun forget() {
        count++
        waits = false
        card = null
        target = null
        stuck = false
    }

    /** The first is there before anything draws the screen again, so the second does not move once more. */
    private fun go(from: Drawable, to: Drawable, aside: Boolean): Boolean {
        turn(to)
        return (if (aside) above.goBeside(from, to) else above.go(from, to)).also { if (!it) turn(from) }
    }

    /** Whether the card for calling somebody already leaves with the finger. */
    val dialLeaves get() = slide.old === dial && slide.arrives

    private companion object {
        /** Later than that, the user does not expect it any more. */
        const val WAIT_MS = 1_500L
        /** The share of the way of the finger. */
        const val GIVES = .15f
    }
}
