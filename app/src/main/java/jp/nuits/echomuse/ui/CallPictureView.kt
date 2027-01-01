package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.SoundEffectConstants
import android.widget.OverScroller
import jp.nuits.echomuse.service.PagePicture
import jp.nuits.echomuse.service.ScrolledPicture

/** A picture or a card that stands out. The padding is the room for the shadow. */
internal class CallPictureView(context: Context) : RaisedImageView(context) {
    /** Opens a view of the dashboard. */
    var open: (String) -> Unit = {}
    /** The user touched the picture anywhere, even if that opens nothing. */
    var touched: (() -> Unit)? = null
    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            touched?.invoke()
            scrolls()?.fling = null
            return part(e) != null || touched != null || scrolls() != null
        }

        // A finger that moves scrolls and never presses a part, so a touch on the arrow and a scroll do not get in each other's way.
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            val picture = scrolls() ?: return false
            picture.scrollTo(picture.offset + distanceY / scale())
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            val picture = scrolls() ?: return false
            picture.fling = OverScroller(context).apply { fling(0, picture.offset.toInt(), 0, (-velocityY / scale()).toInt(), 0, 0, 0, picture.range.toInt()) }
            // The finger can go up after the end of a call, when another view has the list.
            picture.invalidateSelf()
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val view = part(e) ?: return false
            // What is drawn in a picture sounds like a button of its own.
            playSoundEffect(SoundEffectConstants.CLICK)
            open(view)
            return true
        }
    })

    init {
        scaleType = ScaleType.FIT_CENTER
        setPadding(ROOM, ROOM, ROOM, ROOM)
    }

    @SuppressLint("ClickableViewAccessibility") // The same views can be asked for by voice.
    override fun onTouchEvent(event: MotionEvent) = taps.onTouchEvent(event) || super.onTouchEvent(event)

    override fun computeScroll() {
        val picture = drawable as? ScrolledPicture ?: return
        if (picture.goOn()) postInvalidateOnAnimation()
    }

    /** Android also lets go of a picture that another view has taken over meanwhile. That one still has to hear when it changes, such as a moving photo after a call. */
    override fun setImageDrawable(next: Drawable?) {
        val before = drawable
        val owner = before?.callback
        super.setImageDrawable(next)
        if (before !== next && owner !== this) before?.callback = owner
    }

    /** Also stops touches, and lets go of the large bitmap. */
    fun clear() {
        visibility = INVISIBLE
        setImageDrawable(null)
    }

    private fun scrolls() = (drawable as? ScrolledPicture)?.takeIf { it.range > 0 }

    /** How large a pixel of the picture is on the screen. */
    private fun scale() = FloatArray(9).also(imageMatrix::getValues)[Matrix.MSCALE_Y].takeIf { it > 0 } ?: 1f

    private fun part(event: MotionEvent): String? {
        val picture = drawable as? PagePicture ?: return null
        val point = floatArrayOf(event.x - paddingLeft, event.y - paddingTop)
        val inverse = Matrix().also(imageMatrix::invert)
        inverse.mapPoints(point)
        return picture.at(point[0], point[1])
    }

    companion object {
        const val ROOM = 36
    }
}
