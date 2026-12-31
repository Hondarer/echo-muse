package jp.nuits.echomuse.service

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import org.json.JSONObject

/** A panel of the dashboard. */
internal class DisasterPicture(resources: Resources, bitmap: Bitmap, private var view: DisasterView, parts: List<Pair<RectF, String>>) :
    PagePicture(resources, bitmap, parts) {
    /** The outlook belongs to the warnings. */
    override val depth get() = if (view is DisasterView.Hours) 2 else super.depth

    override fun facts(japanese: Boolean): JSONObject = CallCard.facts(view, japanese)

    /** Takes over what another panel of the same size shows, wherever this one is on the screen. Only on the main thread. */
    fun replace(other: DisasterPicture) {
        view = other.view
        Canvas(bitmap).drawBitmap(other.bitmap, 0f, 0f, null)
        invalidateSelf()
    }
}
