package jp.nuits.echomuse.service

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import org.json.JSONObject

/** A panel of the dashboard. Pressing one of its [parts] opens the view with that name, or nothing if it is empty. */
internal class DisasterPicture(
    resources: Resources, bitmap: Bitmap, private var view: DisasterView, private val parts: List<Pair<RectF, String>>,
) : BitmapDrawable(resources, bitmap), ExplainedPicture {
    override fun facts(japanese: Boolean): JSONObject = CallCard.facts(view, japanese)

    /** The view to return to. Set only if the user came from there. */
    var back: String? = null

    /** Takes over what another panel of the same size shows, wherever this one is on the screen. Only on the main thread. */
    fun replace(other: DisasterPicture) {
        view = other.view
        Canvas(bitmap).drawBitmap(other.bitmap, 0f, 0f, null)
        invalidateSelf()
    }

    /** The view to open for a point of the picture. */
    fun at(x: Float, y: Float): String? = (parts.firstOrNull { it.first.contains(x, y) }?.second ?: back)?.ifEmpty { null }
}
