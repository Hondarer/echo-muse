package jp.nuits.echomuse.service

import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId

/** A photo that Muse shows. */
internal class NewPhoto(
    val picture: Drawable, val caption: String, val address: String,
    /** The file, if the picture moves. */
    val moving: ByteArray? = null,
)

/** How long Muse wants a photo to stay pinned, in milliseconds, or null for the usual time. With a [problem], it is not pinned. */
internal class PinWish(val length: Long?, val replaceOldest: Boolean, val problem: String? = null) {
    companion object {
        private const val HOUR_MS = 3_600_000L
        private const val MAX_HOURS = 24 * 366 * 10
        /** A moment is over before anybody has seen it. */
        private const val MIN_MS = 60_000L

        /** For each command that pins a photo. */
        val TIMES = mapOf(
            "hours" to Parameter(JsonType.NUMBER, "How many hours from now the photo stays pinned. ${SlideStore.KEPT.toHours()} if this and until are missing."),
            "until" to Parameter(JsonType.STRING, "Instead of hours: the local time at which the pin ends, such as 2027-01-10T18:00, a date for all of that day, or \"${KeptCards.UNTIL_TAKEN_OFF}\" to keep it until somebody takes it off (無期限)."),
        )

        /** For each command that can show a photo and pin it at once. */
        val PIN = mapOf("pin" to Parameter(JsonType.BOOLEAN, "true to pin it to the standby screen as well (ピン止め). Only if the user asks for that, or for a regular task that they asked for. Not pinned if missing.")) +
            TIMES + (KeptCards.REPLACE to KeptCards.replace("photo"))

        fun of(args: JSONObject, now: Instant, zone: ZoneId): PinWish {
            val replace = args.optBoolean(KeptCards.REPLACE)
            fun wrong(why: String) = PinWish(null, replace, why)
            if (args.has("hours") && args.has("until")) return wrong("Give either hours or until.")
            if (args.has("hours")) {
                val ms = args.getDouble("hours") * HOUR_MS
                return if (ms >= MIN_MS && ms <= MAX_HOURS.toDouble() * HOUR_MS) PinWish(ms.toLong(), replace) else wrong("hours must be more than 0. For no end, use until \"${KeptCards.UNTIL_TAKEN_OFF}\".")
            }
            val until = args.optString("until")
            if (until.isEmpty()) return PinWish(null, replace)
            if (until == KeptCards.UNTIL_TAKEN_OFF) return PinWish(SlideStore.FOREVER, replace)
            val end = runCatching { OffsetDateTime.parse(until).toInstant() }.recoverCatching { LocalDateTime.parse(until).atZone(zone).toInstant() }
                .recoverCatching { LocalDate.parse(until).plusDays(1).atStartOfDay(zone).toInstant() }.getOrNull() ?: return wrong("until must be a local time such as 2027-01-10T18:00, a date, or \"${KeptCards.UNTIL_TAKEN_OFF}\".")
            val ms = end.toEpochMilli() - now.toEpochMilli()
            return if (ms >= MIN_MS && ms <= MAX_HOURS.toLong() * HOUR_MS) PinWish(ms, replace) else wrong("until is over already or too far away.")
        }
    }
}

/**
 * Keeps the photos that Muse shows in a call, each as a card of its own, also if several come at once. The pinned ones take their turns on the standby screen.
 * The rules are those of the slides, but a photo can also be pinned for another time, or without an end.
 * A photo is the same one if its pixels are the same. So it keeps its id and its pin when Muse shows it again, from wherever it comes.
 */
internal class KeptPhotos(
    store: SlideStore, owner: () -> String, state: () -> EchoMuseUiState,
    private val screen: Screen,
    /** Draws a photo as a card with its pin, or without one if the [id] is null. */
    private val drawn: (photo: Drawable, caption: String, id: String?, pinned: Boolean) -> Drawable,
    /** Does something soon, but not on the thread of the caller. */
    private val soon: (() -> Unit) -> Unit,
    private val clock: () -> Instant = Instant::now,
    zone: () -> ZoneId = ZoneId::systemDefault,
) : KeptCards(
    store, owner, state, screen,
    Names("photo", VIEW, PIN, UNPIN, gone = "If it is not among these, show the photo again.", order = 1L shl 40), zone,
) {
    interface Screen : KeptCards.Screen {
        /** Whether the photo [id] is what a call shows now, or null if it does not wait there either. */
        fun inCall(id: String): Boolean?
        /** Shows [photo] in the call, with the sound of a picture. Returns false without a call. */
        fun show(photo: Drawable, content: Int): Boolean
        /** The sound of a picture. */
        fun sound()
    }

    private val order = Mutex()
    /** The ids of the last photos by the addresses from which they came. */
    private val posted = Recent<String>()
    /** By the addresses of photos that Muse has posted, but that have not arrived yet. */
    private val wishes = Recent<Pair<PinWish, Instant>>()

    private class Recent<T : Any> {
        private val values = object : LinkedHashMap<String, T>() {
            override fun removeEldestEntry(eldest: Map.Entry<String, T>) = size > 64
        }
        @Synchronized operator fun get(key: String): T? = values[key]
        @Synchronized operator fun set(key: String, value: T) { values.remove(key); values[key] = value }
        @Synchronized fun remove(key: String): T? = values.remove(key)
        @Synchronized fun clear() = values.clear()
    }

    override fun draw(entry: SlideEntry, content: SlideContent): Drawable = card(MusePictures.decode(content.png), entry)

    /** The words below it can come later. They are kept as well. */
    private fun card(photo: Drawable, entry: SlideEntry): Drawable {
        val who = owner()
        return drawn(photo, entry.title, entry.id, entry.until != null).also { card ->
            (card as? PhotoCard)?.renamed = { words ->
                soon {
                    try {
                        store.rename(who, entry.id, words)
                    } catch (_: SQLiteException) {
                        CallDiagnostics.record(SlideStore.OPERATION, "storage_error")
                    }
                }
            }
        }
    }

    /** Every drawing of a photo shows at once how its pin is now. */
    override fun marked(id: String) {
        val pinned = store.find(owner(), id)?.takeIf { id.isNotEmpty() }?.until != null
        PhotoCards.kept(id).forEach { it.pinned = pinned }
    }

    override suspend fun changed(id: String, touched: Boolean) = marked(id)

    override fun clear() {
        super.clear()
        posted.clear()
        wishes.clear()
    }

    /** Muse shows [photo] in a call. Returns its card, which has no pin if it could not be kept. Pins it if there is a [wish], and tells in the [answer] how that went. */
    fun shown(photo: NewPhoto, wish: PinWish? = null, answer: JSONObject = JSONObject()): Drawable = try {
        val id = keep(photo).first
        answer.put("id", id)
        (wish ?: wishes.remove(photo.address)?.takeIf { it.second > clock().minusSeconds(WISH_S) }?.first)?.let { pinShown(id, it, answer) }
        card(photo.picture, checkNotNull(store.find(owner(), id)))
    } catch (_: SQLiteException) {
        CallDiagnostics.record(SlideStore.OPERATION, "storage_error")
        answer.remove("id")
        if (wish != null) answer.put("pinned", false).put("pin_problem", JSONObject().put("reason", "storage_error"))
        drawn(photo.picture, photo.caption, null, false)
    }

    /** Muse shows [photo] outside a call. */
    fun shownOutside(photo: NewPhoto, wish: PinWish?): JSONObject {
        val answer = JSONObject()
        val card = shown(photo, wish, answer)
        // A call can have started meanwhile.
        if (state().callPhase != CallPhase.IDLE && screen.show(card, System.identityHashCode(card))) return answer.put("shown", true).put("appears", "in_call")
        val id = answer.optString("id").ifEmpty { null }
        return showOutside(answer, id, answer.optBoolean("pinned")) { card.takeIf { id == null || store.find(owner(), id) != null } }
    }

    /** Returns the id, and whether the photo is new. */
    private fun keep(photo: NewPhoto): Pair<String, Boolean> {
        val picture = still(photo.picture)
        val id = id(owner(), picture)
        val file = photo.moving?.takeIf { it.size <= MAX_MOVING } ?: png(picture)
        val new = store.put(owner(), id, photo.caption, SlideContent(JSONObject().put("address", photo.address).toString(), null, file))
        posted[photo.address] = id
        return id to new
    }

    private fun pinShown(id: String, wish: PinWish, answer: JSONObject) {
        val told = pin(id, wish, answer)
        pinned(answer, told)
    }

    /** Pins a photo that is kept. What else changes by that goes to [other]. */
    private fun pin(id: String, wish: PinWish, other: JSONObject): JSONObject {
        if (wish.problem != null) return not("pinned", "invalid_params", wish.problem).put("id", id)
        val room = Room(wish.replaceOldest)
        val result = store.pin(owner(), id, room.make, wish.length)
        room.left?.let { marked(it.id) }
        tell(room, other)
        marked(id)
        return if (result == SlideStore.Result.PINNED) told(id) else refused(result, id, wish.replaceOldest)
    }

    /** Pins the photos that Muse has posted at these [addresses], now or when they arrive. */
    fun pinPosted(addresses: Collection<String>, wish: PinWish, answer: JSONObject) {
        val pins = JSONArray()
        var later = 0
        for (address in addresses) {
            val id = posted[address]
            if (id != null) pins.put(JSONObject().put("address", address).put("id", id).also { pinShown(id, wish, it) })
            else if (wish.problem != null) return pinned(answer, not("pinned", "invalid_params", wish.problem))
            else {
                wishes[address] = wish to clock()
                later++
            }
        }
        answer.put("pins", pins)
        if (later > 0) answer.put("pinned_when_they_arrive", later).put("note", "See $LIST after they have appeared, because there is room for ${SlideStore.PINS} pinned photos.")
    }

    fun wish(args: JSONObject) = PinWish.of(args, clock(), zone())

    private suspend fun pin(args: JSONObject, load: suspend (String) -> NewPhoto): JSONObject = order.withLock {
        val address = args.optString("address").let { if (it.isEmpty()) "" else ChatPicture.named(it) }
        if (address.isNotEmpty() && args.optString("id").isNotEmpty()) return not("pinned", "invalid_params", "Give either id or address.")
        val wish = wish(args)
        wish.problem?.let { return not("pinned", "invalid_params", it) }
        var fresh = false
        val id = if (address.isEmpty()) store.find(owner(), args.optString("id"))?.id ?: args.optString("id")
        else posted[address]?.takeIf { store.find(owner(), it) != null } ?: keep(load(address).let { NewPhoto(it.picture, Captions.clean(args.optString("caption")), address, it.moving) }).let { (id, new) ->
            fresh = new
            id
        }
        val other = JSONObject()
        val told = pin(id, wish, other)
        if (!told.getBoolean("pinned")) return told
        // In a call, it appears there, and then not again as a new one.
        val inCall = when (screen.inCall(id)) {
            true -> true.also { screen.sound() }
            // It makes its sound when it appears.
            false -> true
            null -> state().callPhase != CallPhase.IDLE && pinnedCard(id)?.let { screen.show(it, id.hashCode()) } == true
        }
        told.put("appears", appears(id, fresh, inCall)).put("unpinned", other.opt("unpinned"))
    }

    private fun open(id: String): JSONObject {
        val (entry, content) = store.read(owner(), id) ?: return unknown("shown", id)
        if (screen.inCall(entry.id) == true) return describe(entry).put("shown", true)
        val card = draw(entry, content)
        if (screen.show(card, entry.id.hashCode())) return describe(entry).put("shown", true)
        return showOutside(describe(entry), entry.id, pinned = false) { card.takeIf { store.find(owner(), entry.id) != null } }
    }

    /** Runs a command by its name, as [KeptSlides.run] does. */
    suspend fun run(command: String, args: JSONObject, load: suspend (String) -> NewPhoto): JSONObject {
        val id = args.optString("id")
        return when (command) {
            PIN -> pin(args, load)
            LIST -> list()
            EXTEND -> wish(args).let { wish -> wish.problem?.let { not("pinned", "invalid_params", it) } ?: extend(id, wish.length) }
            UNPIN -> take(id) {}
            OPEN -> open(id)
            else -> throw CommandFailure("unsupported", "unknown command: $command")
        }
    }

    companion object {
        /** Not the one of [PhotoCards], which leads to another photo. */
        const val VIEW = "photopin_"
        const val PIN = "echo_muse.photo.pin"
        const val LIST = "echo_muse.photo.list"
        const val EXTEND = "echo_muse.photo.extend_pin"
        const val UNPIN = "echo_muse.photo.unpin"
        const val OPEN = "echo_muse.photo.open"
        val COMMANDS = listOf(PIN, LIST, EXTEND, UNPIN, OPEN)
        /** A row of the database has to be read at once, and Android has 2 MiB for that. Of a larger one, the first image is kept. */
        private const val MAX_MOVING = 1024 * 1024
        private const val WISH_S = 600L

        /** A photo that moves is as it begins. */
        private fun still(photo: Drawable): Bitmap {
            (photo as? BitmapDrawable)?.bitmap?.takeIf { it.width <= MusePictures.WIDTH && it.height <= MusePictures.HEIGHT }?.let { return it }
            val (width, height) = MusePictures.fit(photo.intrinsicWidth.coerceAtLeast(1), photo.intrinsicHeight.coerceAtLeast(1))
            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                photo.setBounds(0, 0, width, height)
                photo.draw(Canvas(it))
            }
        }

        private fun id(owner: String, picture: Bitmap): String {
            val pixels = ByteBuffer.allocate(picture.byteCount).also(picture::copyPixelsToBuffer)
            val digest = MessageDigest.getInstance("SHA-256").run {
                update("$owner ${picture.width}x${picture.height}".toByteArray())
                digest(pixels.array())
            }
            return digest.take(4).joinToString("") { "%02x".format(it) }
        }

        fun commands(allowed: () -> Unit, kept: () -> KeptPhotos?, load: suspend (String) -> NewPhoto): List<Command> {
            val pinned = mapOf("id" to Parameter(JsonType.STRING, "The id of a pinned photo, see $LIST."))
            fun command(name: String, description: String, required: Map<String, Parameter> = emptyMap(), optional: Map<String, Parameter> = emptyMap()) =
                Command(name, description, required, optional, timeoutMs = 60_000L) { args ->
                    allowed()
                    val result = try {
                        withContext(Dispatchers.IO) { (kept() ?: throw CommandFailure("unavailable", "The app is still starting")).run(name, args, load) }
                    } catch (_: SQLiteException) {
                        CallDiagnostics.record(name, "storage_error")
                        throw CommandFailure("storage_error", "The device could not save or read the photo")
                    } catch (e: CommandFailure) {
                        CallDiagnostics.record(name, e.code)
                        throw e
                    }
                    result.also { CallDiagnostics.record(name, it.optString("reason").ifEmpty { "ok" }) }
                }
            return listOf(
                command(
                    PIN, "Keep a photo on the standby screen for ${SlideStore.KEPT.toHours()} hours, for another time or without an end (写真のピン止め), also outside a call. Give the id or the address of a photo that you have shown, or the address of a new one, which then appears with a sound. " +
                        "With neither, it is the last one shown. Each photo is a card of its own, so call it once for each. At most ${SlideStore.PINS} photos are pinned, and they take no room of the slides. " +
                        "Everybody in the room can see it, so pin only what the user asks for.",
                    optional = mapOf(
                        "id" to Parameter(JsonType.STRING, "The id of a photo, see $LIST."),
                        "address" to Parameter(JsonType.STRING, "Instead of id: the address exactly as posted, or the path of an image on this VM or an https address."),
                        "caption" to Parameter(JsonType.STRING, "For a new photo: what it shows, in the user's language, up to about 20 characters."),
                    ) + PinWish.TIMES + (REPLACE to replace("photo")),
                ),
                command(LIST, "List the photos that this device keeps, with their ids: pins are on the standby screen until pinned_until (ピン止めした写真), earlier are the others that you have shown, of which the last is deleted first."),
                command(EXTEND, "Let a pinned photo stay pinned for a new time from now. Without hours and until, for the same time as before.", required = pinned, optional = PinWish.TIMES),
                command(UNPIN, "Take a pinned photo off the standby screen (ピン止めを外す). It stays among the earlier photos for a while.", required = pinned),
                command(OPEN, "Show a kept photo again, pinned or not. Outside a call, it appears once on the standby screen with a sound. It is also there if its address no longer works.", required = mapOf("id" to Parameter(JsonType.STRING, "The id of a photo, see $LIST."))),
            )
        }
    }
}
