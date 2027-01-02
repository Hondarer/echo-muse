package jp.nuits.echomuse.service

import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.LinkSession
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
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** Keeps the slides that Muse has made, shows the pinned ones on the standby screen for 32 hours (ピン止め), and has the commands for them. See docs/slides.md. */
internal class KeptSlides(
    store: SlideStore, owner: () -> String, state: () -> EchoMuseUiState,
    private val screen: Screen,
    private val draw: Drawing,
    zone: () -> ZoneId = ZoneId::systemDefault,
) : KeptCards(
    store, owner, state, screen,
    Names("slide", VIEW, PIN, UNPIN, full = " To change one that is pinned, use $UPDATE.", gone = "If it is not among these, make the slide again."), zone,
) {
    interface Screen : KeptCards.Screen {
        /** The slide [id] looks different now, wherever it is shown. [card] draws it, or gives null if it is gone. It changes at once if the user [touched] it. */
        suspend fun updated(id: String, touched: Boolean = false, card: () -> SlidePicture?)
    }

    interface Drawing {
        /** Draws a slide that Muse sends. The function loads an image from the VM. */
        suspend fun make(slide: JSONObject?, load: suspend (String) -> Drawable): Made
        /** The slide as it was, with a button to pin it or take it off. */
        fun card(entry: SlideEntry, content: SlideContent): SlidePicture
        /** The picture as it looks on the gray of the cards. */
        fun whole(entry: SlideEntry, content: SlideContent): ByteArray
    }

    private val order = Mutex()

    override fun draw(entry: SlideEntry, content: SlideContent): Drawable = draw.card(entry, content)

    override suspend fun changed(id: String, touched: Boolean) = screen.updated(id, touched) { card(id) }

    /** Keeps a slide that a call will show. Returns it with its button, or null if it could not be kept. */
    fun keepShown(picture: SlidePicture): SlidePicture? = if (!keep(picture)) null else try {
        card(picture.id)
    } catch (_: SQLiteException) {
        CallDiagnostics.record(SlideStore.OPERATION, "storage_error")
        null
    }

    /** Keeps a slide that was made. Returns false if that is not possible, and then Muse cannot name it later. */
    fun keep(picture: SlidePicture): Boolean = try {
        store.add(owner(), picture.id, title(picture), content(picture))
        true
    } catch (_: SQLiteException) {
        CallDiagnostics.record(SlideStore.OPERATION, "storage_error")
        false
    }

    private fun title(picture: SlidePicture) = picture.slide.getString("title")

    private fun content(picture: SlidePicture) = SlideContent(picture.slide.toString(), picture.usage?.toString(), png(picture.bitmap), picture.drawnAt?.toString(), picture.images.mapValues { png(it.value) })

    /** Pins a slide that a call has just shown. Returns the slides whose pin has changed by that, as they look now. Either way, [answer] tells. */
    fun pinShown(picture: SlidePicture, replaceOldest: Boolean, answer: JSONObject): List<SlidePicture> = try {
        val room = Room(replaceOldest)
        val result = store.pin(owner(), picture.id, room.make)
        tell(room, answer)
        val told = if (result == SlideStore.Result.PINNED) told(picture.id) else refused(result, picture.id, replaceOldest)
        pinned(answer, told)
        if (result == SlideStore.Result.PINNED) listOfNotNull(room.left?.id, picture.id).mapNotNull(::card) else emptyList()
    } catch (_: SQLiteException) {
        CallDiagnostics.record(SlideStore.OPERATION, "storage_error")
        answer.put("pinned", false).put("pin_problem", JSONObject().put("reason", "storage_error"))
        emptyList()
    }

    private fun card(id: String) = store.read(owner(), id)?.let { (entry, content) -> draw.card(entry, content) }

    suspend fun pin(args: JSONObject, slides: Slides? = null, load: suspend (String) -> Drawable): JSONObject = order.withLock {
        val fresh = args.has("slide")
        if (fresh && args.optString("id").isNotEmpty()) return not("pinned", "invalid_params", "Give either id or slide.")
        var extra = JSONObject()
        val room = Room(args.optBoolean(REPLACE))
        val (id, result) = if (fresh) {
            // Nothing is drawn or loaded for a slide that cannot be pinned. This is checked again at the end, because drawing takes a while.
            val again = args.optJSONObject("slide")?.let { store.isAgain(owner(), it.toString()) } == true
            if (!again && room.make == null && store.pinned(owner()).size >= SlideStore.PINS) return refused(SlideStore.Result.LIMIT, "", false)
            val made = draw.make(args.optJSONObject("slide"), load)
            extra = made.answer
            val picture = made.picture ?: return extra.apply { remove("shown") }.put("pinned", false)
            store.addPinned(owner(), picture.id, title(picture), content(picture), room.make).also { (id, _) -> if (id != picture.id) return told(id).put("appears", "in_turn") }
        } else {
            val id = store.find(owner(), args.optString("id"))?.id ?: args.optString("id")
            id to store.pin(owner(), id, room.make)
        }
        if (result != SlideStore.Result.PINNED) return refused(result, id, room.make != null)
        room.left?.let { left -> card(left.id)?.let { slides?.update(it) } }
        // In a call, it appears there, and then not again as a new one.
        val inCall = slides != null && card(id)?.let { slides.pinned(it) } == true
        if (!fresh && !inCall) screen.updated(id) { card(id) }
        val appears = appears(id, fresh, inCall)
        told(id).put("appears", appears).apply { for (key in listOf("usage", "hint", "used_up")) put(key, extra.opt(key)) }.also { tell(room, it) }
    }

    /** Shows a new slide outside a call. [slides] gives those of a call that has started meanwhile. */
    suspend fun show(slide: JSONObject?, pinned: Slides.Pin?, slides: () -> Slides?, load: suspend (String) -> Drawable): JSONObject = order.withLock {
        val (picture, answer) = draw.make(slide, load)
        if (picture == null) return answer
        val kept = keep(picture)
        if (!kept) {
            answer.remove("id")
            if (pinned != null) answer.put("pinned", false).put("pin_problem", JSONObject().put("reason", "storage_error"))
        } else if (pinned != null) pinShown(picture, pinned.replaceOldest, answer)
        val now = if (kept) card(picture.id) ?: picture else picture
        if (slides()?.show(now) == true) return answer.put("shown", true).put("appears", "in_call")
        showOutside(answer, picture.id.takeIf { kept }, answer.optBoolean("pinned")) { if (kept) card(picture.id) else picture }
    }

    /** The old content stays if the new one cannot be drawn. */
    suspend fun update(args: JSONObject, load: suspend (String) -> Drawable): JSONObject = order.withLock {
        val id = args.optString("id")
        if (id.isEmpty() || store.find(owner(), id) == null) return unknown("updated", id)
        val made = draw.make(args.optJSONObject("slide"), load)
        val picture = made.picture ?: return (store.find(owner(), id) ?: return unknown("updated", id)).let { told(made.answer.apply { remove("shown") }.put("updated", false), it) }
        // The user can have deleted it meanwhile.
        val entry = store.update(owner(), id, title(picture), content(picture)) ?: return unknown("updated", id)
        screen.updated(id) { card(id) }
        told(JSONObject().put("updated", true), entry).apply { for (key in listOf("usage", "hint", "used_up")) put(key, made.answer.opt(key)) }
    }

    private fun describe(entry: SlideEntry, content: SlideContent) = describe(entry).put("slide", JSONObject(content.slide)).put("usage", content.usage?.let(::JSONArray))

    private fun read(id: String): JSONObject = store.read(owner(), id)?.let { (entry, content) -> describe(entry, content).put("read", true) } ?: unknown("read", id)

    private suspend fun open(id: String, slides: Slides?): JSONObject {
        val (entry, content) = store.read(owner(), id) ?: return unknown("shown", id)
        if (slides == null) return showOutside(describe(entry, content), entry.id, pinned = false) { card(entry.id) }.put("note", "The slide is as it was at made_at.")
        if (!slides.show(draw.card(entry, content))) return not("shown", "too_many", "Too many slides wait. Open it after these.")
        return describe(entry, content).put("shown", true).put("note", "The slide is as it was at made_at.")
    }

    private suspend fun image(id: String, upload: suspend (String, ByteArray) -> String): JSONObject {
        val (entry, content) = store.read(owner(), id) ?: return unknown("saved", id)
        val path = upload("$DIR${FILE_TIME.format(LocalDateTime.now(zone()))}-${entry.id}.png", draw.whole(entry, content))
        return describe(entry).put("saved", true).put("path", path).put("format", "png").put("width", MusePictures.WIDTH).put("height", MusePictures.HEIGHT)
    }

    /** Runs a command by its name. Muse gets every refusal as a result, because it does not see the reason of a failure. */
    suspend fun run(command: String, args: JSONObject, slides: Slides?, load: suspend (String) -> Drawable, upload: suspend (String, ByteArray) -> String): JSONObject {
        val id = args.optString("id")
        return when (command) {
            PIN -> pin(args, slides, load)
            UPDATE -> update(args, load)
            LIST -> list()
            READ -> read(id)
            EXTEND -> extend(id)
            UNPIN -> take(id) { card(id)?.let { slides?.update(it) } }
            OPEN -> open(id, slides)
            IMAGE -> image(id, upload)
            else -> throw CommandFailure("unsupported", "unknown command: $command")
        }
    }

    companion object {
        /** The start of the names of the views, followed by the id. */
        const val VIEW = "pin_"
        const val PIN = "echo_muse.slide.pin"
        const val UPDATE = "echo_muse.slide.update"
        const val LIST = "echo_muse.slide.list"
        const val READ = "echo_muse.slide.read"
        const val EXTEND = "echo_muse.slide.extend_pin"
        const val UNPIN = "echo_muse.slide.unpin"
        const val OPEN = "echo_muse.slide.open"
        const val IMAGE = "echo_muse.slide.image"
        val COMMANDS = listOf(PIN, UPDATE, LIST, READ, EXTEND, UNPIN, OPEN, IMAGE)
        private const val DIR = "workspace/devices/slides/echo-show-"
        private val FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

        fun bitmap(content: SlideContent): Bitmap = checkNotNull(BitmapFactory.decodeByteArray(content.png, 0, content.png.size))

        /** [slides] gives those of the present call, or null without one. */
        fun commands(session: LinkSession, allowed: () -> Unit, kept: () -> KeptSlides?, slides: () -> Slides?): List<Command> {
            val any = Parameter(JsonType.STRING, "The id of a slide from echo_muse.slide.show, $PIN or $LIST.")
            val last = mapOf("id" to Parameter(JsonType.STRING, "The id of a slide, see $LIST. Without it, the last one made."))
            val pinned = mapOf("id" to Parameter(JsonType.STRING, "The id of a pinned slide, see $LIST."))
            fun command(name: String, description: String, required: Map<String, Parameter> = emptyMap(), optional: Map<String, Parameter> = emptyMap()) =
                Command(name, description, required, optional, timeoutMs = 60_000L) { args ->
                    allowed()
                    val result = try {
                        withContext(Dispatchers.IO) {
                            (kept() ?: throw CommandFailure("unavailable", "The app is still starting")).run(
                                name, args, slides(), { MusePictures.decode(MusePictures.download(session, it)) }, { path, png -> MuseFiles.upload(session, path, "image/png", png) },
                            )
                        }
                    } catch (_: SQLiteException) {
                        CallDiagnostics.record(name, "storage_error")
                        throw CommandFailure("storage_error", "The device could not save or read the slide")
                    } catch (e: CommandFailure) {
                        CallDiagnostics.record(name, e.code)
                        throw e
                    }
                    result.also { CallDiagnostics.record(name, it.optString("reason").ifEmpty { "ok" }) }
                }
            return listOf(
                command(
                    PIN, "Keep a slide on the standby screen for ${SlideStore.KEPT.toHours()} hours (ピン止め), also outside a call. Give the id of any kept slide, or a new slide, which then appears with a sound. In a call, the slide appears at once. " +
                        "With neither, it is the last one made. See echo_muse.slide.guide.",
                    optional = mapOf(
                        "id" to any,
                        "slide" to Parameter(JsonType.OBJECT, "A new slide as described by echo_muse.slide.guide, instead of id."),
                        REPLACE to replace("slide"),
                    ),
                ),
                command(
                    UPDATE, "Replace the content of a kept slide, pinned or not, also outside a call. It keeps its id. A pinned one (ピン止め) stays pinned for ${SlideStore.KEPT.toHours()} hours from now, and the screen changes without a sound. " +
                        "pinned and pinned_until tell how it is now.",
                    required = mapOf("id" to any, "slide" to Parameter(JsonType.OBJECT, "The whole new slide as described by echo_muse.slide.guide.")),
                ),
                command(LIST, "List the slides that this device keeps, with their ids: pins are on the standby screen until pinned_until (ピン止めしたカード), earlier are the others (過去のカード), of which the last is deleted first."),
                command(READ, "Read the JSON of a kept slide, for example to change it with $UPDATE.", required = mapOf("id" to any)),
                command(EXTEND, "Let a pinned slide stay pinned for ${SlideStore.KEPT.toHours()} hours from now. Its content stays as it is.", required = pinned),
                command(UNPIN, "Take a pinned slide off the standby screen (ピン止めを外す). It stays among the earlier slides for a while.", required = pinned),
                command(OPEN, "Open a kept slide again, pinned or not, and read what is on it. Outside a call, it appears once on the standby screen with a sound. Use it when the user asks about a pinned card (ピン止めしたカード) or an earlier slide.", optional = last),
                command(IMAGE, "Save the picture of a kept slide, pinned or not, as a PNG on this VM and return its path, also outside a call. Use it when the user wants to see the card on the phone, and post the picture in the chat.", optional = last),
            )
        }
    }
}
