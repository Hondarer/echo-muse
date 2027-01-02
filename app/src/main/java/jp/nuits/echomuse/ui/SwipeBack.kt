package jp.nuits.echomuse.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import jp.nuits.echomuse.service.MusePictures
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
 * A finger that moves to the right and so leads to the card before or to the page before, or to the left and so leads to the [next] card where there is one. The first few pixels decide:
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
        /** The share of the way of the finger for what only gives way to it. */
        const val GIVES = .15f
    }
}

/**
 * The standby screen without a card. A finger that moves to a side brings the card beside it, and the screen changes with the finger, see [StandbyChange.hold].
 * Without any card it gives way a little. What only gets a touch works as before, because a finger that moves aside never presses anything.
 */
@SuppressLint("ViewConstructor")
internal class PlainStandby(
    context: Context,
    private val cards: CardsBeside,
    /** Whether this screen is there, and cards could come. */
    private val ready: () -> Boolean,
    /** Shows the card that comes from the side, 1 for the right and -1 for the left, from now on with [drag]. Returns false if that is not possible any more. */
    private val bring: (Drawable, Int) -> Boolean,
    private val drag: (Float) -> Unit,
    /** Whether the card still follows the finger. Something else can have ended that. */
    private val holding: () -> Boolean,
    /** True to go on to the card, and false to go back. */
    private val release: (Boolean) -> Unit,
) : FrameLayout(context) {
    private val swipe = Swipe(context, { _, _ -> begin(1) }, ::pull, ::end) { begin(-1) }
    /** Where the finger goes, 1 for the right. */
    private var side = 1
    private var share = 0f
    private var card: Drawable? = null
    /** There is no card. The screen gives way from this share on. */
    private var stuck: Float? = null
    /** Tells a late card that the finger has left. */
    private var count = 0
    /** A quick finger has gone on already, but the card is not there yet. */
    private var waits = false
    /** [StandbyMotion] moves it a little all the time. */
    private var place = 0f
    private var back: ValueAnimator? = null

    private fun begin(side: Int): Boolean {
        forget()
        if (!ready()) return false
        back?.end()
        this.side = side
        share = 0f
        val mine = ++count
        val start = SystemClock.uptimeMillis()
        cards.load(null, side < 0) { found ->
            post {
                val ms = SystemClock.uptimeMillis() - start
                Log.i(Swipe.TAG, "card for the plain screen after $ms ms${if (waits) ", the finger has gone" else ""}")
                if (mine != count) return@post
                if (waits && ms > CardSwipe.WAIT_MS || !ready()) return@post forget()
                if (found == null) giveWay() else if (bring(found, -side)) {
                    card = found
                    if (waits) end(true) else drag(share)
                } else forget()
            }
        }
        return true
    }

    private fun giveWay() {
        animate().cancel()
        place = translationX
        if (!waits) {
            stuck = share
            return
        }
        // The finger is gone, but should see that there is nothing.
        forget()
        goBack(place, place + side * NUDGE, place)
    }

    private fun pull(share: Float) {
        this.share = share.coerceIn(0f, 1f)
        if (card != null) drag(this.share)
        stuck?.let { translationX = place + side * (this.share - it).coerceAtLeast(0f) * MusePictures.WIDTH * Swipe.GIVES }
    }

    private fun end(far: Boolean) {
        val to = card
        if (to == null && stuck == null && far) {
            waits = true
            return
        }
        if (stuck != null) goBack(translationX, place)
        forget()
        if (to != null) release(far && holding() && cards.go(null, to))
    }

    private fun goBack(vararg way: Float) {
        // The one of the view would stop halfway when a card comes, see [StandbyMotion.stop].
        back = ValueAnimator.ofFloat(*way).apply {
            duration = BACK_MS
            addUpdateListener { translationX = it.animatedValue as Float }
            start()
        }
    }

    private fun forget() {
        count++
        waits = false
        card = null
        stuck = null
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        // The user touches something again, so a late card does not count any more.
        if (event.actionMasked == MotionEvent.ACTION_DOWN && waits) forget()
        return swipe.intercept(event)
    }

    @SuppressLint("ClickableViewAccessibility") // The cards also come by themselves.
    override fun onTouchEvent(event: MotionEvent) = swipe.touch(event)

    private companion object {
        const val BACK_MS = 200L
        const val NUDGE = 24f
    }
}

/** Finds the cards beside a card, and goes there. On the standby screen, they are those in the order of the turns, and in a call, what Muse has shown in it. */
internal interface CardsBeside {
    /** Finds the card after [from], which is shown, or the one before it if it is not [onward]. Without [from], the standby screen has no card. [show] runs on any thread, with null if there is no other one. */
    fun load(from: Drawable?, onward: Boolean, show: (Drawable?) -> Unit)
    /** The user has gone from one card to the other. Returns false if the first one is not there any more. */
    fun go(from: Drawable?, to: Drawable): Boolean
}

/** Lets the cards of a view follow a [Swipe] to the ones beside them, and the card for calling somebody to the one that led to it. */
internal class CardSwipe(
    private val slide: CardSlide, private val dial: DialCard, private val cards: CardsBeside,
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
    /** There is no other card, so the present one gives way only a little. */
    private var stuck = false
    /** Tells a late card that the finger has left. */
    private var count = 0
    /** The finger has gone back already, but the card is not there yet. */
    private var waits = false

    /** Whether [slide] moves for the finger. */
    private var held = false

    /** Whether there is a card that can follow. */
    val possible get() = views() != null

    /** To the next card or the one before. The card for calling somebody leads back instead. */
    fun begin(onward: Boolean): Boolean {
        share = 0f
        forget()
        val (view, spare) = views() ?: return false
        if (dial.isShown) {
            if (onward || !dial.first) return false
            slide.hold(dial, view, forward = false) { held = false; if (it) dial.show(null) }
            held = true
            return true
        }
        val picture = view.drawable ?: return false
        this.onward = onward
        follow(view, spare, picture) { show -> cards.load(picture, onward, show) }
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
                Log.i(Swipe.TAG, "card ${if (onward) "after it" else "before it"} after $ms ms${if (waits) ", the finger has gone" else ""}")
                if (mine != count || views()?.first !== view || view.drawable !== picture || dial.isShown || slide.running) return@post
                if (waits && ms > WAIT_MS) return@post forget()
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
        if (held) slide.drag(if (stuck) share * Swipe.GIVES else share)
    }

    fun end(far: Boolean) {
        // A quick finger is gone before the card is there. It goes on as soon as it is.
        if (far && !held && card != null && target == null) {
            waits = true
            return
        }
        val from = card
        val to = target
        forget()
        // Something has ended the movement.
        if (!held) return
        if (from == null) {
            slide.release(far)
            if (far) dial.leave()
        } else slide.release(far && to != null && go(from, to))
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
    private fun go(from: Drawable, to: Drawable): Boolean {
        turn(to)
        return cards.go(from, to).also { if (!it) turn(from) }
    }

    /** Whether the card for calling somebody already leaves with the finger. */
    val dialLeaves get() = slide.old === dial && slide.arrives

    companion object {
        /** Later than that, the user does not expect it any more. */
        const val WAIT_MS = 1_500L
    }
}
