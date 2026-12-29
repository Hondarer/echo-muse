package jp.nuits.echomuse.service

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable

/** A panel of the dashboard. Pressing one of its [parts] opens the view with that name. */
internal class DisasterPicture(resources: Resources, bitmap: Bitmap, private val parts: List<Pair<RectF, String>>) : BitmapDrawable(resources, bitmap) {
    /** The view to return to. Set only if the user came from there. */
    var back: String? = null

    /** Takes over what another panel of the same size shows, wherever this one is on the screen. Only on the main thread. */
    fun replace(other: DisasterPicture) {
        Canvas(bitmap).drawBitmap(other.bitmap, 0f, 0f, null)
        invalidateSelf()
    }

    /** The view to open for a point of the picture. */
    fun at(x: Float, y: Float): String? = parts.firstOrNull { it.first.contains(x, y) }?.second ?: back
}
