package jp.nuits.echomuse.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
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
    private var animator: ValueAnimator? = null
    private var finish = {}
    /** What leaves. */
    var old: View? = null
        private set
    val running get() = animator != null

    /** [then] hides the [old] one. It also runs if something interrupts the movement. */
    fun start(old: View, new: View, forward: Boolean, then: () -> Unit) {
        settle()
        this.old = old
        val side = if (forward) 1 else -1
        fun show(share: Float) {
            // On whole pixels, the edge between them has no gap.
            val way = Math.round(MusePictures.WIDTH * share)
            place(old, -side * way)
            place(new, side * (MusePictures.WIDTH - way))
        }
        new.visibility = View.VISIBLE
        frame(true)
        show(0f)
        finish = {
            for (view in listOf(old, new)) {
                view.translationX = 0f
                view.clipBounds = null
            }
            frame(false)
            then()
        }
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            interpolator = EASE
            duration = SLIDE_MS
            addUpdateListener { show(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = settle()
            })
            start()
        }
    }

    /** Shows the new card at its place at once. */
    fun settle() {
        val current = animator ?: return
        animator = null
        current.removeAllListeners()
        current.cancel()
        old = null
        finish()
        finish = {}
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
        private val EASE = PathInterpolator(.4f, 0f, .2f, 1f)
    }
}

/** Stands still behind the cards of a [CardSlide], so that the shadow does. It has the size and place of a [CallPictureView]. */
@SuppressLint("ViewConstructor")
internal class CardFrame(context: Context) : View(context) {
    private val raised = Raised()
    private val area = RectF()
    private val fill = DisasterPanel.fill(DisasterPanel.BACKGROUND)

    override fun onDraw(canvas: Canvas) {
        val edge = CallPictureView.ROOM.toFloat()
        area.set(edge, edge, width - edge, height - edge)
        raised.shadow(canvas, area)
        canvas.drawRect(area, fill)
    }
}
