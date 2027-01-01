package jp.nuits.echomuse.ui

import android.animation.ValueAnimator
import android.os.SystemClock
import android.view.View
import kotlin.random.Random

internal class StandbyMotion(
    private val panel: View,
    private val lake: View,
    private val shade: View,
    private val pictureShade: View,
    /** The avatar with the button below it. */
    private val muse: View,
    private val clock: View,
    private val icons: List<View>,
    /** The card with the row below it. */
    private val deck: StandbyDeckView,
) {
    private var cards = false
    private var left = false
    private var held = false
    private var nextWalk = 0L
    private var nextShift = 0L
    private var drift = 0
    private val shifts = listOf(4f to -3f, -3f to 4f, 3f to 3f, -4f to -4f)
    private val animator = ValueAnimator.ofFloat(0f, 1f)

    fun touch(down: Boolean) {
        held = down
        if (down) animator.pause() else animator.resume()
    }

    fun stop() {
        panel.animate().cancel()
        if (animator.isStarted) animator.end()
        held = false
        nextWalk = 0L
    }

    /** Everything stands at once where it does at first. Only for a screen that the user does not see yet. */
    fun home() {
        stop()
        panel.translationX = 0f
        panel.translationY = 0f
        if (!left) return
        left = false
        step(0f, 1f, 0f, 0f, icons.reversed())
    }

    fun tick(active: Boolean, night: Boolean) {
        if (!active) {
            stop()
            return
        }
        if (held || animator.isStarted) return
        val now = SystemClock.uptimeMillis()
        if (nextWalk == 0L) {
            nextWalk = now + Random.nextLong(300_000, 600_001)
            nextShift = now + 30_000
        }
        if (now >= nextWalk) {
            nextWalk = now + Random.nextLong(300_000, 600_001)
            start(night)
        } else if (now >= nextShift) {
            val (x, y) = shifts[drift]
            drift = (drift + 1) % shifts.size
            panel.animate().translationX(x).translationY(y).setDuration(2000).start()
            nextShift = now + 30_000
        }
    }

    /** With [cards], everything stands beside the card, and the other side is its mirror image, but for the shadow. */
    fun arrange(cards: Boolean) {
        if (this.cards == cards) return
        stop()
        this.cards = cards
        for (view in icons + clock) view.alpha = 1f
        step(if (left) 1f else 0f, 1f, 0f, 0f, if (left) icons else icons.reversed())
    }

    private fun start(night: Boolean) {
        left = !left
        val order = if (left) icons else icons.reversed()
        animator.duration = if (night) 4200 else 3200
        animator.removeAllUpdateListeners()
        animator.addUpdateListener {
            val t = it.animatedFraction
            val x = if (left) t else 1f - t
            val lift = (minOf(t, 1 - t) * 3.8f).coerceAtMost(1f)
            val hop = if (night) 0f else kotlin.math.sin(t * Math.PI * 6).toFloat() * lift
            step(x, t, lift, hop, order)
        }
        animator.start()
    }

    /** [x] is 0 where Muse stands at first and 1 on the other side. [t] is the share of the way that is over. */
    private fun step(x: Float, t: Float, lift: Float, hop: Float, order: List<View>) {
        lake.translationX = 55 - 110 * x
        deck.glass.move(CARD - 192 * x, SCENERY + lake.translationX)
        // The dark side of the background is behind the clock. The scenery has its own on the left.
        shade.alpha = x
        pictureShade.alpha = 1f - x
        if (cards) {
            deck.translationX = -192 * x
            deck.turn(x)
            muse.move(BESIDE_CARD * x, 10 * hop, 1f, 3 * hop)
            // The way leads across the card, so these fade out and appear on the other side.
            for (view in icons + clock) {
                view.move(if (x < .5f) 0f else BESIDE_CARD, 0f, 1f, 0f)
                view.alpha = kotlin.math.abs(1 - 2 * x)
            }
        } else {
            // Midway, Muse passes between the clock and the cards.
            muse.move(-580 * x, 73 * lift + 10 * hop, 1 - .5f * lift, 3 * hop)
            clock.move(442 * x, -98 * lift, 1 - .48f * lift, -3 * hop)
            order.forEachIndexed { i, icon ->
                val u = ((t - .045f * i) / (1 - .045f * order.lastIndex)).coerceIn(0f, 1f)
                icon.move(442 * (if (left) u else 1 - u), -14 * lift + 5 * hop,
                    1 - .2f * lift, 6 * hop)
            }
        }
    }

    private fun View.move(x: Float, y: Float, scale: Float, angle: Float) {
        translationX = x
        translationY = y
        scaleX = scale
        scaleY = scale
        rotation = angle
    }

    companion object {
        /** The left edges of the card and of the scenery without their translation. They are the same in a call. */
        const val CARD = 206f
        const val SCENERY = -67f
        /** The mirror image would be at 746. The shadow of the card falls to the right, so Muse stands 8 further from it there. */
        private const val BESIDE_CARD = 754f
    }
}
