package jp.nuits.echomuse.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Leads from the standby screen without a card to the one with a card, and back. What both have moves to its new place, while the rest of the
 * old screen fades out. Then the rest of the new one fades in. Take a [picture] before the screen changes, and [start] when it has its new state.
 */
internal class StandbyChange(
    private val panel: FrameLayout,
    /** Lies behind what moves. */
    private val ghost: ImageView,
    /** The avatar and the button below it, which hop. */
    private val muse: View,
    private val talk: TextView,
    /** With and without a card. */
    private val parts: List<Part>,
    /** What only the screen with a card has, and what only the one without has. */
    private val card: List<View>,
    private val plain: List<View>,
) {
    /** Something that both screens have. It may be the same view. [ofCard] and [ofPlain] are at the same place in what they show. */
    class Part(val ofCard: View, val ofPlain: View, val anchor: Anchor = Anchor.CENTER, val size: (View) -> Float = { 1f })

    enum class Anchor { CENTER, LEFT, ICON }

    private class Place(val x: Float, val y: Float, val size: Float)
    private class Way(val view: View, val from: Place, val to: Place, val x: Float, val y: Float, val scale: Float)

    private var before: List<Place>? = null
    private val whole = Part(talk, talk) { talk.textSize }
    private var button: Triple<Place, Float, Float>? = null
    private var animator: ValueAnimator? = null
    private var finish = {}

    val running get() = animator != null

    /** Remembers the screen as it is, also in the middle of a change. [cards] tells which one it is. */
    fun picture(cards: Boolean) {
        val shown = parts.map { place(if (cards) it.ofCard else it.ofPlain, it) }
        val pressed = Triple(place(talk, whole), talk.width * talk.scaleX, talk.height * talk.scaleY)
        val image = Bitmap.createBitmap(panel.width, panel.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        for (view in listOf<View>(ghost) + if (cards) card else plain) {
            if (view.visibility != View.VISIBLE || view.alpha == 0f) continue
            val save = canvas.save()
            var parent = view
            val chain = mutableListOf<View>()
            while (parent !== panel) { chain.add(parent); parent = parent.parent as View }
            for (link in chain.reversed()) {
                canvas.translate(link.left.toFloat(), link.top.toFloat())
                canvas.concat(link.matrix)
            }
            if (view.alpha < 1f) canvas.saveLayerAlpha(null, (view.alpha * 255).toInt())
            try {
                view.draw(canvas)
            } catch (_: IllegalArgumentException) {
                // A bitmap that only the graphics chip can draw. The rest of this view disappears at once then.
            }
            canvas.restoreToCount(save)
        }
        settle()
        ghost.setImageBitmap(image)
        before = shown
        button = pressed
    }

    /** [quick] is for a touch, where nobody wants to wait. */
    fun start(cards: Boolean, night: Boolean, quick: Boolean) {
        val from = before ?: return
        before = null
        // The new places are needed now, not only with the next frame.
        panel.measure(exactly(panel.width), exactly(panel.height))
        panel.layout(panel.left, panel.top, panel.right, panel.bottom)
        val ways = parts.zip(from) { part, old ->
            val view = if (cards) part.ofCard else part.ofPlain
            view.pivotX = part.anchorX(view)
            view.pivotY = view.height / 2f
            Way(view, old, place(view, part), view.translationX, view.translationY, view.scaleX)
        }
        val button = button!!.let { (place, width, height) -> Button(place, width, height) }
        val arriving = if (cards) card else plain
        // What cannot be seen yet should not be touched.
        fun arrive(share: Float) = arriving.forEach {
            it.alpha = share
            it.visibility = if (share > 0f) View.VISIBLE else View.INVISIBLE
        }
        ghost.alpha = 1f
        ghost.visibility = View.VISIBLE
        finish = {
            ways.forEach { it.show(1f) }
            button.show(1f)
            muse.translationY = 0f
            muse.rotation = 0f
            arrive(1f)
            ghost.visibility = View.GONE
            ghost.setImageDrawable(null)
        }
        val move = if (quick) 450 else if (night) 2100 else 1600
        val leave = if (quick) 200 else 500
        val fade = if (quick) 250 else 500
        fun show(ms: Float) {
            val line = (ms / move).coerceIn(0f, 1f)
            val t = line * line * (3 - 2 * line)
            ways.forEach { it.show(t) }
            button.show(t)
            val hop = if (night || quick) 0f else sin(t * PI * 4).toFloat() * (minOf(t, 1 - t) * 3.8f).coerceAtMost(1f)
            muse.translationY = 8 * hop
            muse.rotation = 2.5f * hop
            val share = ((ms - move) / fade).coerceIn(0f, 1f)
            arrive(share)
            // The rest leaves while Muse sets off, so that nothing moves across text.
            ghost.alpha = 1 - (ms / leave).coerceIn(0f, 1f)
        }
        show(0f)
        animator = ValueAnimator.ofFloat(0f, (move + fade).toFloat()).apply {
            interpolator = null
            duration = (move + fade).toLong()
            addUpdateListener { show(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = settle()
            })
            start()
        }
    }

    /** Shows the new screen at once. Not called "end", which in the listener would be the one of the animator. */
    fun settle() {
        before = null
        val current = animator ?: return
        animator = null
        current.removeAllListeners()
        current.cancel()
        finish()
    }

    private fun exactly(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)

    private fun Part.anchorX(view: View) = when (anchor) {
        Anchor.CENTER -> view.width / 2f
        Anchor.LEFT -> 0f
        Anchor.ICON -> view.paddingLeft + size(view) / 2
    }

    private fun place(view: View, part: Part): Place {
        val point = floatArrayOf(part.anchorX(view), view.height / 2f)
        var size = part.size(view)
        var link = view
        while (link !== panel) {
            link.matrix.mapPoints(point)
            point[0] += link.left
            point[1] += link.top
            size *= link.scaleX
            link = link.parent as View
        }
        return Place(point[0], point[1], size)
    }

    private fun Way.show(t: Float) {
        view.translationX = x + (from.x - to.x) * (1 - t)
        view.translationY = y + (from.y - to.y) * (1 - t)
        val size = from.size / to.size
        // Even a tiny rest would keep it blurred.
        view.scaleX = if (t == 1f) scale else scale * (size + (1 - size) * t)
        view.scaleY = view.scaleX
    }

    /** The text grows with the button, but the button itself has other proportions beside a card. */
    private inner class Button(private val from: Place, private val oldWidth: Float, private val oldHeight: Float) {
        private val to = place(talk, whole)
        private val x = talk.translationX
        private val y = talk.translationY
        private val space = talk.layoutParams as FrameLayout.LayoutParams
        private val left = space.leftMargin
        private val top = space.topMargin
        private val width = space.width
        private val height = space.height
        private val start = talk.paddingLeft
        private val end = talk.paddingRight

        fun show(t: Float) {
            val scale = if (t == 1f) 1f else (from.size / to.size).let { it + (1 - it) * t }
            val now = ((oldWidth + (width - oldWidth) * t) / scale).roundToInt()
            val high = ((oldHeight + (height - oldHeight) * t) / scale).roundToInt()
            talk.scaleX = scale
            talk.scaleY = scale
            talk.translationX = x + (from.x - to.x) * (1 - t)
            talk.translationY = y + (from.y - to.y) * (1 - t)
            val more = (now - width) / 2
            // Rounded sizes must not break the line.
            val side = if (t < 1f) more - 3 else 0
            talk.setPadding(start + side, talk.paddingTop, end + side, talk.paddingBottom)
            // The middle is the same with any size.
            space.width = now
            space.height = high
            space.leftMargin = left - more
            space.topMargin = top - (high - height) / 2
            talk.layoutParams = space
        }
    }
}
