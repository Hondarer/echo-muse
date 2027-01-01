package jp.nuits.echomuse.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import jp.nuits.echomuse.service.MusePictures

/**
 * Moves from one card to another in the same frame when the user goes to a page or back. The higher card is on the left: a page comes from the
 * right, and what is above it from the left. Both cards are visible meanwhile and never seen outside of the frame, so their own shadows are not either.
 */
internal class CardSlide(
    /** Shows the shadow of the frame while something moves, see [CardFrame]. */
    private val frame: (Boolean) -> Unit,
) {
    /** [side] is where the [new] one comes from: 1 for the right, -1 for the left. */
    private class Move(val old: View, val new: View, val side: Int, val then: (Boolean) -> Unit) { var share = 0f }

    private var move: Move? = null
    private var animator: ValueAnimator? = null
    /** Whether the new card takes the place of the old one in the end. */
    var arrives = false
        private set
    /** What leaves, and what comes. */
    val old get() = move?.old
    val new get() = move?.new
    val running get() = move != null

    /** [then] hides the [old] one. It also runs if something interrupts the movement. */
    fun start(old: View, new: View, forward: Boolean, then: () -> Unit) {
        hold(old, new, forward) { then() }
        release(true, SLIDE_MS, EASE)
    }

    /** Both are there and move only with [drag], until [release]. [then] learns whether the new card has arrived. */
    fun hold(old: View, new: View, forward: Boolean, then: (Boolean) -> Unit) {
        settle()
        move = Move(old, new, if (forward) 1 else -1, then)
        for (view in listOf(old, new)) (view as? OnGlass)?.bare = true
        new.visibility = View.VISIBLE
        frame(true)
        drag(0f)
    }

    /** How much of the new card can be seen, from 0 to 1. */
    fun drag(share: Float) {
        if (animator == null) show(share)
    }

    /** Goes on to the new card, or back to the old one. */
    fun release(arrives: Boolean) {
        val rest = (move ?: return).share.let { if (arrives) 1 - it else it }
        release(arrives, (SLIDE_MS * rest).toLong().coerceAtLeast(LEAST_MS), DecelerateInterpolator())
    }

    private fun release(arrives: Boolean, ms: Long, pace: TimeInterpolator) {
        val move = move ?: return
        if (animator != null) return
        this.arrives = arrives
        animator = ValueAnimator.ofFloat(move.share, if (arrives) 1f else 0f).apply {
            interpolator = pace
            duration = ms
            addUpdateListener { show(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = settle()
            })
            start()
        }
    }

    /** Ends the movement at once: at the new card, or at the old one if nothing has been released yet. */
    fun settle() {
        val done = move ?: return
        val arrived = arrives
        move = null
        arrives = false
        animator?.run { removeAllListeners(); cancel() }
        animator = null
        for (view in listOf(done.old, done.new)) {
            view.translationX = 0f
            view.clipBounds = null
            (view as? OnGlass)?.bare = false
        }
        frame(false)
        done.then(arrived)
    }

    private fun show(share: Float) {
        val move = move ?: return
        move.share = share.coerceIn(0f, 1f)
        // On whole pixels, the edge between them has no gap.
        val way = Math.round(MusePictures.WIDTH * move.share)
        place(move.old, -move.side * way)
        place(move.new, move.side * (MusePictures.WIDTH - way))
    }

    /** The view moves, but the part of it that can be seen stays in the frame. Neither draws the content again. */
    private fun place(view: View, x: Int) {
        // One that was gone until now has no width yet.
        val room = (view.layoutParams.width - MusePictures.WIDTH) / 2
        val left = room + maxOf(0, -x)
        view.translationX = x.toFloat()
        view.clipBounds = Rect(left, room, maxOf(left, room + MusePictures.WIDTH - maxOf(0, x)), room + MusePictures.HEIGHT)
    }

    companion object {
        const val SLIDE_MS = 300L
        private const val LEAST_MS = 80L
        private val EASE = PathInterpolator(.4f, 0f, .2f, 1f)
    }
}

/** Stands still behind the cards of a [CardSlide], so that the shadow and the background of the cards do. It has the size and place of a [CallPictureView]. */
@SuppressLint("ViewConstructor")
internal class CardFrame(context: Context) : View(context), OnGlass {
    private val raised = Raised()
    private val area = RectF()
    override var glass = CardGlass()
    override var bare = false

    override fun onDraw(canvas: Canvas) {
        val edge = CallPictureView.ROOM.toFloat()
        area.set(edge, edge, width - edge, height - edge)
        raised.shadow(canvas, area)
        glass.draw(canvas, area)
    }
}
