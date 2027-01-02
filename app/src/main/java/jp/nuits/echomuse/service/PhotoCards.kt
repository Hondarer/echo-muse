package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicLong

/** A photo that Muse shows, as a card. */
internal interface PhotoCard {
    /** A few words from Muse about the photo, or empty. */
    var caption: String
    /** The photos that Muse shows at once, in their order, with this one among them. */
    var album: List<PhotoCard>
    /** The user touched one of the [album], so the next one no longer comes by itself. */
    var touched: Boolean
    /** Under which the device keeps it, or null if it does not. Only then it has a pin. */
    val id: String? get() = null
    /** Whether the pin shows that it is pinned. */
    var pinned: Boolean
        get() = false
        set(_) = Unit
    /** Hears of a new [caption]. */
    var renamed: ((String) -> Unit)?
        get() = null
        set(_) = Unit
}

/**
 * Finds the photos that the buttons of a photo lead to. A photo belongs to no portal and takes no turn on the standby screen,
 * so this group only has the way from one photo to the next. The photos keep each other, so they are gone with the last one that is shown.
 */
internal object PhotoCards : CardGroup {
    /** The start of the names of the views, followed by the number of the photo. */
    const val VIEW = "photo_"
    /**
     * Whether photos that Muse shows at once have the position, such as 1 / 4, and the buttons to go through them. They were too much on a photo, so they are off.
     * To have them back, set this to true. Nothing else has to change.
     */
    var buttons = false
    private const val NEXT_MS = 8_000L
    private val last = AtomicLong()
    private val photos = mutableMapOf<String, WeakReference<Drawable>>()

    /** Returns the name of the view that shows [photo]. */
    fun add(photo: Drawable): String = synchronized(photos) {
        photos.values.removeAll { it.get() == null }
        "$VIEW${last.incrementAndGet()}".also { photos[it] = WeakReference(photo) }
    }

    /** All cards of the photo that the device keeps as [id]. */
    fun kept(id: String): List<PhotoCard> = synchronized(photos) { photos.values.mapNotNull { it.get() as? PhotoCard } }.filter { it.id == id }

    /** Muse shows all photos among [pictures] at once. */
    fun together(pictures: List<Drawable>) {
        val album = pictures.filterIsInstance<PhotoCard>()
        val touched = album.any { it.touched }
        for (photo in album) {
            photo.album = album
            photo.touched = touched
        }
    }

    /** The user touched [card], which may be no photo. Without the buttons, nothing but the time leads to the next photo, so it goes on. */
    fun touch(card: Drawable?) {
        if (!buttons) return
        (card as? PhotoCard)?.album?.forEach { it.touched = true }
    }

    /**
     * Goes on with the photos that the user has not seen when a call ends, as in the call. [shown] is what the standby screen shows, and [open] shows the next photo there.
     * While the user has just touched the pin, for [heldMs], it waits. Runs until cancelled.
     */
    suspend fun goOn(shown: Flow<Drawable?>, afterMs: Long = NEXT_MS, heldMs: () -> Long = { 0 }, open: (next: Drawable, from: Drawable) -> Unit) = shown.distinctUntilChanged().collectLatest { card ->
        val photo = card as? PhotoCard ?: return@collectLatest
        delay(afterMs)
        while (heldMs() > 0) delay(heldMs())
        if (photo.touched) return@collectLatest
        photo.album.let { it.getOrNull(it.indexOf(photo) + 1) }?.let { open(it as Drawable, card) }
    }

    override val kinds = emptySet<CardKind>()
    override fun cards(wanted: Set<CardKind>) = emptyList<StandbyCard>()
    override fun has(view: String) = view.startsWith(VIEW)
    override suspend fun browse(view: String, show: (Drawable) -> Boolean) {
        synchronized(photos) { photos[view]?.get() }?.let(show)
    }
}

/** The words below a photo. */
internal object Captions {
    private const val MAX = 80
    private val spaces = Regex("""\s+""")
    private val notWords = Regex("""(https?://|sandbox:)\S*|\S+\.(png|jpe?g|webp|gif)""", RegexOption.IGNORE_CASE)

    /** One line. The name of a file or an address tells the user nothing. */
    fun clean(text: String): String = text.replace(spaces, " ").trim().let { if (notWords.matches(it)) "" else it.take(MAX) }
}
