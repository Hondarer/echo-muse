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
 * When a finger that moves to the right leads back. To try other values without a new build:
 * `adb shell settings put global echo_muse_swipe 0.2,400,24,1.5`, and `settings delete global echo_muse_swipe` for these ones.
 */
internal data class SwipeFeel(
    /** The share of the width of a card from which on the finger can go up at any speed. */
    val far: Float = .2f,
    /** Pixels in a second from which on [least] pixels are enough. */
    val fast: Float = 400f,
    /** A touch that slips a little is fast, too. */
    val least: Float = 24f,
    /** How much more to the right than up or down. */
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
 * A finger that moves to the right and so leads back. The first few pixels decide: up, down, to the left and aslant is something else, until the finger goes up.
 * The view that has the cards passes all touches on, and takes them away from what is in it once this has begun.
 */
internal class Swipe(
    private val context: Context,
    /** The finger went down here and now moves to the right. Returns false if nothing leads back. */
    private val begin: (Float, Float) -> Boolean,
    /** The share of the width of a card. */
    private val move: (Float) -> Unit,
    /** True if the finger went far enough, or fast. */
    private val end: (Boolean) -> Unit,
) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var feel = SwipeFeel()
    private var watching = false
    private var going = false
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
                val way = event.rawX - rawX
                val speed = speed(event)
                val far = way >= feel.least && speed >= feel.fast || way >= feel.far * MusePictures.WIDTH && speed > -feel.fast
                log(event, "speed=${speed.toInt()} ${if (far) "back" else "stays"}")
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
            val aside = right > feel.aslant * abs(down)
            going = aside && begin(x, y)
            watching = going
            from = event.rawX
            if (right > 0 && !aside) log(event, "aslant")
        } else move((event.rawX - from) / MusePictures.WIDTH)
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
    /** The finger has gone back already, but the card is not there yet. */
    private var waits = false

    /** Whether [slide] moves for the finger. */
    private var held = false

    /** Whether there is something to go back from. */
    val possible get() = views()?.let { (view, _) -> dial.isShown || (view.drawable as? PagePicture)?.up != null } == true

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
        val mine = ++count
        val start = SystemClock.uptimeMillis()
        card = picture
        above.load(up) { found ->
            view.post {
                val ms = SystemClock.uptimeMillis() - start
                Log.i(Swipe.TAG, "card above after $ms ms${if (waits) ", the finger has gone" else ""}")
                if (mine != count || views()?.first !== view || view.drawable !== picture || dial.isShown || slide.running) return@post
                if ((found as? PagePicture)?.let { it.depth >= picture.depth } != false || waits && ms > WAIT_MS) return@post forget()
                parent = found
                spare.animate().cancel()
                spare.alpha = 1f
                spare.setImageDrawable(found)
                slide.hold(view, spare, forward = false) { arrived ->
                    held = false
                    (if (arrived) view else spare).clear()
                }
                held = true
                if (waits) end(true) else slide.drag(share)
            }
        }
        return true
    }

    fun move(share: Float) {
        this.share = share
        if (held) slide.drag(share)
    }

    fun end(far: Boolean) {
        // A quick finger is gone before the card is there. It goes on as soon as it is.
        if (far && !held && card != null && parent == null) {
            waits = true
            return
        }
        val from = card
        val to = parent
        forget()
        // Something has ended the movement.
        if (!held) return
        if (from == null) {
            slide.release(far)
            if (far) dial.leave()
        } else slide.release(far && to != null && above.go(from, to) { turn(it) })
    }

    /** What is still on its way does not count any more, because the user touches something again. */
    fun forget() {
        count++
        waits = false
        card = null
        parent = null
    }

    /** The first is there before anything draws the screen again, so the second does not move once more. */
    private fun CardAbove.go(from: Drawable, to: Drawable, turn: (Drawable) -> Unit): Boolean {
        turn(to)
        return go(from, to).also { if (!it) turn(from) }
    }

    /** Whether the card for calling somebody already leaves with the finger. */
    val dialLeaves get() = slide.old === dial && slide.arrives

    private companion object {
        /** Later than that, the user does not expect it any more. */
        const val WAIT_MS = 1_500L
    }
}
