package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.view.GestureDetector
import android.view.MotionEvent
import jp.nuits.echomuse.service.DisasterPicture

/** A picture or a card that stands out. The padding is the room for the shadow. */
internal class CallPictureView(context: Context) : RaisedImageView(context) {
    /** Opens a view of the dashboard. */
    var open: (String) -> Unit = {}
    /** The user touched the picture anywhere, even if that opens nothing. */
    var touched: (() -> Unit)? = null
    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            touched?.invoke()
            return part(e) != null || touched != null
        }
        override fun onSingleTapUp(e: MotionEvent) = part(e)?.let(open) != null
    })

    init {
        scaleType = ScaleType.FIT_CENTER
        setPadding(ROOM, ROOM, ROOM, ROOM)
    }

    @SuppressLint("ClickableViewAccessibility") // The same views can be asked for by voice.
    override fun onTouchEvent(event: MotionEvent) = taps.onTouchEvent(event) || super.onTouchEvent(event)

    private fun part(event: MotionEvent): String? {
        val picture = drawable as? DisasterPicture ?: return null
        val point = floatArrayOf(event.x - paddingLeft, event.y - paddingTop)
        val inverse = Matrix().also(imageMatrix::invert)
        inverse.mapPoints(point)
        return picture.at(point[0], point[1])
    }

    companion object {
        const val ROOM = 36
    }
}
