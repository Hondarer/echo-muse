package jp.nuits.echomuse.service

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable

/** Cards that belong together: a summary with its pages, and those of them that also take a turn on the standby screen. See docs/cards.md. */
internal interface CardGroup {
    /** What the user can choose for the standby screen. */
    val kinds: Set<CardKind>

    /** The cards of one of the [kinds] that there are now. */
    fun cards(kind: CardKind): List<StandbyCard>

    /** Whether [view], the name that a part of a picture leads to, is one of this group. */
    fun has(view: String): Boolean

    /** The user touched a part of a picture that leads to [view]. Nothing happens without data for it. */
    suspend fun browse(view: String, show: (Drawable) -> Boolean)
}

/** A drawn card. Pressing one of its [parts] opens the view with that name, or nothing if it is empty. */
internal abstract class PagePicture(resources: Resources, bitmap: Bitmap, private val parts: List<Pair<RectF, String>>) :
    BitmapDrawable(resources, bitmap), ExplainedPicture {
    /** The view to return to by a touch beside all parts. Set only if the user came from there. */
    var back: String? = null

    /** The view to open for a point of the picture. */
    fun at(x: Float, y: Float): String? = (parts.firstOrNull { it.first.contains(x, y) }?.second ?: back)?.ifEmpty { null }
}

/** The disaster information, the weather and the news. */
internal class DisasterCards(
    private val center: Disasters, private val rain: RainWatch, private val region: () -> Region?, private val draw: (DisasterView) -> Drawable,
) : CardGroup {
    override val kinds = setOf(CardKind.SUMMARY, CardKind.WEATHER, CardKind.RAIN, CardKind.HAZARDS, CardKind.NEWS)

    override fun cards(kind: CardKind) = when (kind) {
        CardKind.SUMMARY -> listOfNotNull(center.summaryView(rain.now(region()))).map { "" to it }
        CardKind.WEATHER -> listOfNotNull(center.weatherView()).map { "" to it }
        CardKind.RAIN -> listOfNotNull(rain.map(region())).map { "" to DisasterView.Rainfall(it.region, it, 0) }
        CardKind.HAZARDS -> center.hazardViews()
        CardKind.NEWS -> listOfNotNull(center.newsView()).map { "" to it }
        else -> emptyList()
    }.map { (name, view) -> StandbyCard(kind, name) { draw(view) } }

    /** Its names have no beginning in common, so this group comes last. */
    override fun has(view: String) = true

    override suspend fun browse(view: String, show: (Drawable) -> Boolean) = center.browse(view, show)
}
