package jp.nuits.echomuse.service

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import java.lang.ref.WeakReference

/** Cards that belong together: a summary with its pages, and those of them that also take a turn on the standby screen. See docs/cards.md. */
internal interface CardGroup {
    /** What the user can choose for the standby screen. */
    val kinds: Set<CardKind>

    /** The cards of the [wanted] kinds that there are now. Kinds of other groups can be among them. */
    fun cards(wanted: Set<CardKind>): List<StandbyCard>

    /** Whether [view], the name that a part of a picture leads to, is one of this group. */
    fun has(view: String): Boolean

    /** The user touched a part of a picture that leads to [view]. Nothing happens without data for it. */
    suspend fun browse(view: String, show: (Drawable) -> Boolean)
}

/** A picture without a background of its own, which lies on the one of the cards, see [jp.nuits.echomuse.ui.CardGlass]. */
internal interface CardDrawable

/** A drawn card. Pressing one of its [parts] opens the view with that name, or nothing if it is empty. */
internal abstract class PagePicture(resources: Resources, bitmap: Bitmap, private val parts: List<Pair<RectF, String>>) :
    BitmapDrawable(resources, bitmap), ExplainedPicture, CardDrawable {
    /** The view to open for a point of the picture. A touch beside all parts opens nothing, and only the arrow leads back. */
    open fun at(x: Float, y: Float): String? = parts.firstOrNull { it.first.contains(x, y) }?.second?.ifEmpty { null }

    /** How many cards are above it: none without an arrow. */
    open val depth: Int get() = if (up == null) 0 else 1
    /** The view that the arrow leads to, or null without an arrow. */
    open val up: String? get() = parts.firstOrNull { it.first.contains(1f, 1f) }?.second
    private var from: WeakReference<Drawable>? = null

    /** The user pressed a part of [card], and this one opens for that. Not a strong reference, because a card is large. */
    fun openedFrom(card: Drawable) { from = WeakReference(card) }

    /** Whether the user pressed something for this card. */
    val wasPressedFor get() = from != null

    /** Whether this card opened because the user pressed a part of [card]. */
    fun pressedOn(card: Drawable?) = card != null && from?.get() === card

    /** Whether the user pressed something on [card] that only changes what it shows, such as its hours, or goes to the next item of the same kind. */
    fun isChangeOf(card: Drawable?) = pressedOn(card) && way(card) == 0

    /** Where this card lies as seen from [before]: 1 if the user went on to it, -1 if they went back up, 0 if it came by itself or is on the same level. */
    fun way(before: Drawable?): Int = if (before is PagePicture && pressedOn(before)) depth.compareTo(before.depth) else 0
}

/** The disaster information, the weather and the news. */
internal class DisasterCards(
    private val center: Disasters, private val rain: RainWatch, private val region: () -> Region?, private val draw: (DisasterView) -> Drawable,
) : CardGroup {
    override val kinds = setOf(CardKind.SUMMARY, CardKind.WEATHER, CardKind.RAIN, CardKind.NEWS, CardKind.BULLETINS) + HAZARDS.values

    override fun cards(wanted: Set<CardKind>): List<StandbyCard> {
        fun of(kind: CardKind, view: () -> DisasterView?) = if (kind in wanted) listOfNotNull(view()).map { StandbyCard(kind) { draw(it) } } else emptyList()
        val hazards = if (wanted.none { it == CardKind.BULLETINS || it in HAZARDS.values }) emptyList()
            else center.hazardViews().map { (name, view) -> StandbyCard(HAZARDS[name] ?: CardKind.BULLETINS, name) { draw(view) } }.filter { it.kind in wanted }
        return of(CardKind.SUMMARY) { center.summaryView(rain.now(region())) } + of(CardKind.WEATHER) { center.weatherView() } +
            of(CardKind.RAIN) { rain.map(region())?.let { DisasterView.Rainfall(it.region, it, 0) } } + hazards + of(CardKind.NEWS) { center.newsView() }
    }

    /** Its names have no beginning in common, so this group comes last. */
    override fun has(view: String) = true

    override suspend fun browse(view: String, show: (Drawable) -> Boolean) = center.browse(view, show)

    private companion object {
        /** By the names of [Disasters.hazardViews]. All others there are bulletins, which have the name of their subject. */
        val HAZARDS = mapOf(
            "tsunami" to CardKind.TSUNAMI, "great_quake" to CardKind.GREAT_QUAKE, "warnings" to CardKind.WARNINGS, "outlook" to CardKind.OUTLOOK,
            "flood" to CardKind.FLOOD, "typhoon" to CardKind.TYPHOON, "volcano" to CardKind.VOLCANO, "earthquake" to CardKind.QUAKE,
        )
    }
}
