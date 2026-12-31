package jp.nuits.echomuse.service

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.drawable.Drawable
import org.json.JSONObject

/** A panel of the dashboard. */
internal class DisasterPicture(resources: Resources, bitmap: Bitmap, private var view: DisasterView, parts: List<Pair<RectF, String>>) :
    PagePicture(resources, bitmap, parts) {
    /** The user went to it from [other] with the buttons for the earthquakes. */
    fun isNextQuakeAfter(other: Drawable?) = pressedOn(other) && view is DisasterView.Earthquake && other is DisasterPicture && other.view is DisasterView.Earthquake

    /** The outlook belongs to the warnings. */
    override val depth get() = if (view is DisasterView.Hours) 2 else super.depth

    override fun facts(japanese: Boolean): JSONObject = CallCard.facts(view, japanese)

    /** Whether both are the rain radar of one place, at different times. */
    fun isOtherTimeOf(other: DisasterPicture): Boolean {
        val mine = view as? DisasterView.Rainfall ?: return false
        val others = other.view as? DisasterView.Rainfall ?: return false
        return mine.region == others.region && mine.minutes != others.minutes
    }

    /** Takes over what another panel of the same size shows, wherever this one is on the screen. Only on the main thread. */
    fun replace(other: DisasterPicture) {
        view = other.view
        Canvas(bitmap).drawBitmap(other.bitmap, 0f, 0f, null)
        invalidateSelf()
    }
}
