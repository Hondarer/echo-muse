package jp.nuits.echomuse.service

import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * The cards that Muse has shown and that the device keeps, with the rules for pinning them (ピン止め). They are the same for [KeptSlides] and [KeptPhotos].
 * Each has a [store] of its own, so one never takes the room of the other. See docs/slides.md.
 */
internal abstract class KeptCards(
    protected val store: SlideStore,
    protected val owner: () -> String,
    protected val state: () -> EchoMuseUiState,
    private val screen: Screen,
    private val names: Names,
    protected val zone: () -> ZoneId,
) : CardGroup {
    interface Screen {
        /** A new card was pinned that the user has not seen yet. */
        fun arrived(card: () -> Drawable?)
        /** Muse shows a card outside a call that is not pinned. It appears once. */
        fun once(card: () -> Drawable?): CardArrival.Appears
        /** It is no longer pinned. */
        fun removed(id: String)
        /** The user touched the pin of a card, and it stays as it was because of this. */
        fun refused(reason: SlideStore.Result?)
    }

    /** What Muse reads. */
    class Names(
        /** One of the cards. */
        val one: String,
        /** The start of the names of the views, followed by the id. */
        val view: String,
        val pin: String, val unpin: String,
        /** What else to do if there is no room for another pin. */
        val full: String = "",
        /** What to do if one is not there any more. */
        val gone: String,
        /** Behind all cards of a lower one on the standby screen. */
        val order: Long = 0,
    )

    private val touches = Mutex()

    override val kinds = setOf(CardKind.PINNED)

    override fun cards(wanted: Set<CardKind>): List<StandbyCard> = if (CardKind.PINNED !in wanted) emptyList() else try {
        // Only the one that is shown gets its picture.
        store.pinned(owner()).map { entry -> StandbyCard(CardKind.PINNED, names.view + entry.id, names.order + entry.position) { checkNotNull(pinnedCard(entry.id)) } }
    } catch (_: SQLiteException) {
        CallDiagnostics.record(SlideStore.OPERATION, "storage_error")
        emptyList()
    }

    /** Draws a kept card. */
    protected abstract fun draw(entry: SlideEntry, content: SlideContent): Drawable

    /** The pin of a card has changed, wherever it is shown. It changes at once if the user [touched] it. */
    protected abstract suspend fun changed(id: String, touched: Boolean)

    /** Null if it is no longer pinned. */
    protected fun pinnedCard(id: String): Drawable? = store.read(owner(), id)?.takeIf { it.first.until != null }?.let { (entry, content) -> draw(entry, content) }

    override fun has(view: String) = view.startsWith(names.view)

    /** Nothing opens. The button tells what the user saw and wants, so a second touch before the card has changed does nothing. */
    override suspend fun browse(view: String, show: (Drawable) -> Boolean) {
        val id = view.removePrefix(names.view).removeSuffix(OFF).removeSuffix(ON)
        // Another touch must not leave the card with the wrong pin.
        withContext(NonCancellable + Dispatchers.IO) {
            touches.withLock {
                try {
                    val result = if (view.endsWith(ON)) store.pin(owner(), id) else SlideStore.Result.PINNED.also { store.unpin(owner(), id) }
                    // One that was taken off stays for the rest of its turn, so that the user can pin it again.
                    if (result == SlideStore.Result.PINNED) changed(id, touched = true) else screen.refused(result)
                } catch (_: SQLiteException) {
                    CallDiagnostics.record(SlideStore.OPERATION, "storage_error")
                    screen.refused(null)
                }
            }
        }
    }

    /** Takes note of the card that had to make room, if that is wanted. */
    protected class Room(replaceOldest: Boolean) {
        var left: SlideEntry? = null
        val make: ((SlideEntry) -> Unit)? = if (replaceOldest) { entry -> left = entry } else null
    }

    /** It is no longer pinned, and Muse should know which one it was. */
    protected fun tell(room: Room, answer: JSONObject) = room.left?.let {
        screen.removed(it.id)
        answer.put("unpinned", describe(it, short = true))
    }

    /** Takes it off the standby screen, also if its time has just ended there. Returns false if it was not pinned. */
    fun unpin(id: String): Boolean = store.unpin(owner(), id).also {
        marked(id)
        screen.removed(id)
    }

    /** Shows how the pin of a card is now in every drawing that can change by itself. */
    protected open fun marked(id: String) = Unit

    /** For the settings. */
    val changes: StateFlow<Long> = store.changes

    /** The pinned cards in the order of their turns, then the earlier ones, the newest first. */
    fun all(): List<SlideEntry> = store.pinned(owner()) + store.earlier(owner())

    /** The kept picture of a card in a small size, at least [width] x [height] pixels if it has that many, or null if it is gone. */
    fun picture(id: String, width: Int, height: Int): Bitmap? = store.read(owner(), id)?.let { (_, content) ->
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(content.png, 0, content.png.size, size)
        val smaller = maxOf(1, minOf(size.outWidth / width, size.outHeight / height))
        BitmapFactory.decodeByteArray(content.png, 0, content.png.size, BitmapFactory.Options().apply { inSampleSize = smaller })
    }

    /** The user pins a card, or lets a pinned one stay for its whole time again or for another [length]. It takes its turn, without a sound. */
    fun userPins(id: String, length: Long? = null): SlideStore.Result = store.pin(owner(), id, length = length).also { marked(id) }

    /** The user deletes a card. What is on the way to Muse or open in a call is a copy and stays. */
    fun delete(id: String): Boolean = store.delete(owner(), id).also { screen.removed(id) }

    open fun clear() {
        try {
            store.pinned(owner()).forEach { screen.removed(it.id) }
            store.clear()
        } catch (_: SQLiteException) {
            CallDiagnostics.record(SlideStore.OPERATION, "storage_error")
        }
    }

    /** When a pinned card appears. [fresh] is one that the user has not seen yet, which arrives with a sound if it is not in a call. */
    protected fun appears(id: String, fresh: Boolean, inCall: Boolean): String {
        val st = state()
        if (fresh && !inCall) screen.arrived { pinnedCard(id) }
        return when {
            inCall -> "in_call"
            !fresh -> "in_turn"
            st.nightDimEnabled -> "after_night_mode"
            st.callPhase != CallPhase.IDLE -> "after_call"
            else -> "now"
        }
    }

    /**
     * Muse shows a card outside a call. A [pinned] one arrives and takes its turns. Any other one appears once, and [answer] tells when, or that the device only keeps it.
     * shown is also true if it appears later, as in a call.
     */
    protected fun showOutside(answer: JSONObject, id: String?, pinned: Boolean, card: () -> Drawable?): JSONObject {
        if (pinned && id != null) return answer.put("shown", true).put("appears", appears(id, fresh = true, inCall = false))
        val appears = screen.once(card)
        fun never(why: String) = answer.put("shown", false).put("reason", appears.value).put("message", why +
            if (id == null) "" else " It is among the earlier ${names.one}s with its id and does not appear by itself later. Do not send it again.")
        return when (appears) {
            CardArrival.Appears.NIGHT -> never("The device is in night mode, so nothing appears and there is no sound.")
            CardArrival.Appears.TOO_MANY -> never("Too many cards wait.")
            else -> answer.put("shown", true).put("appears", appears.value)
        }
    }

    protected fun told(result: JSONObject, entry: SlideEntry): JSONObject {
        val about = describe(entry)
        for (key in about.keys()) result.put(key, about.get(key))
        result.put("pinned", entry.until != null)
        if (entry.until != null) turns(result)
        return result
    }

    /** The user can have deleted it just now. */
    protected fun told(id: String) = store.find(owner(), id)?.let { describe(it).put("pinned", it.until != null).also(::turns) } ?: unknown("pinned", id)

    /** An [id] tells that the new card is there, only not pinned. [replace] is whether another one was allowed to go. */
    protected fun refused(result: SlideStore.Result, id: String, replace: Boolean): JSONObject = when {
        result != SlideStore.Result.LIMIT -> unknown("pinned", id)
        replace -> not("pinned", "limit", "All ${SlideStore.PINS} pinned ${names.one}s stay until somebody takes them off, so none makes room by itself. Ask the user which one to take off with ${names.unpin}.").also(::listed)
        else -> not("pinned", "limit", "${SlideStore.PINS} ${names.one}s are pinned already. Ask the user which one to take off with ${names.unpin}, or whether the one that ends first should go ($REPLACE).${names.full}").also(::listed)
    }.apply { if (id.isNotEmpty() && result != SlideStore.Result.NOT_FOUND) put("id", id) }

    /** Adds to the [answer] of a command that showed a card how pinning it went. */
    protected fun pinned(answer: JSONObject, told: JSONObject) {
        if (told.getBoolean("pinned")) for (key in listOf("pinned", "pinned_until", "takes_turns", "note")) answer.put(key, told.opt(key))
        else answer.put("pinned", false).put("pin_problem", told.apply { remove("pinned") })
    }

    /** The user decides on the settings, so Muse only gets to know them. */
    protected fun turns(result: JSONObject) {
        val cards = state().cards
        val on = cards.enabled && CardKind.PINNED in cards.kinds
        result.put("takes_turns", on)
        if (!on) result.put("note", "The user has turned off ${if (cards.enabled) "pinned cards" else "the cards"} on the standby screen, so a pinned card shows only once when it arrives. The user can change that in Settings > Standby cards (待ち受けのカード).")
    }

    protected open fun describe(entry: SlideEntry, short: Boolean = false): JSONObject = JSONObject().put("id", entry.id).put("title", entry.title).apply {
        if (!short) put("made_at", local(entry.madeAt)).put("pinned_until", if (entry.forever) UNTIL_TAKEN_OFF else entry.until?.let(::local))
    }

    protected fun local(at: Instant) = LocalDateTime.ofInstant(at, zone()).truncatedTo(ChronoUnit.MINUTES).toString()

    /** Every refusal has the same form. [what] is the field that says whether it was done. */
    protected fun not(what: String, reason: String, message: String): JSONObject = JSONObject().put(what, false).put("reason", reason).put("message", message)

    protected fun listed(to: JSONObject) {
        to.put("pins", JSONArray(store.pinned(owner()).map { describe(it) })).put("earlier", JSONArray(store.earlier(owner()).map { describe(it) }))
    }

    protected fun list(): JSONObject = JSONObject().also(::listed).put("room_for_pins", SlideStore.PINS - store.pinned(owner()).size).also(::turns)

    protected fun unknown(what: String, id: String) =
        not(what, "not_found", if (id.isEmpty()) "No ${names.one} is there yet." else "No ${names.one} \"${id.take(40)}\" is there any more. ${names.gone}").also(::listed)

    /** It may still be there as an earlier one. */
    private fun notPinned(what: String, id: String) =
        if (id.isEmpty() || store.find(owner(), id) == null) unknown(what, id) else not(what, "not_pinned", "It is not pinned, because its time is over or it was taken off. It is still among the earlier ${names.one}s. To pin it again, use ${names.pin} with its id.").also(::listed)

    protected fun extend(id: String, length: Long? = null): JSONObject {
        // One that is over must not come back without being asked for.
        if (id.isEmpty() || store.find(owner(), id)?.until == null) return notPinned("pinned", id)
        store.pin(owner(), id, length = length)
        return told(id)
    }

    /** [then] updates the card where it is still shown. */
    protected suspend fun take(id: String, then: suspend () -> Unit): JSONObject {
        if (!unpin(id)) return notPinned("removed", id)
        then()
        return JSONObject().put("removed", true).put("id", id)
    }

    companion object {
        /** The ends of the names of the views, for what a touch on the button does. */
        private const val ON = "_on"
        private const val OFF = "_off"
        const val REPLACE = "replace_oldest"
        const val UNTIL_TAKEN_OFF = "forever"

        /** The name of what a touch on the button does, which is to [pin] the card or to take it off. */
        fun button(view: String, id: String, pin: Boolean) = view + id + if (pin) ON else OFF

        fun png(picture: Bitmap): ByteArray = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

        /** For each command that pins. */
        fun replace(one: String) = Parameter(JsonType.BOOLEAN, "true to take off the pinned $one that ends first if ${SlideStore.PINS} are pinned already. It becomes an earlier $one, and unpinned tells which one it was. If missing, the new pin is refused instead.")
    }
}
