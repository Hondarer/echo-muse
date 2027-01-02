package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.LiveReplies
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Shows the pictures of the chat of the current call: images, link cards, and links in the text of a reply.
 * The SDK does not document these events, so unknown shapes are only described in the diagnostics.
 */
internal class ChatPictures(
    private val threadId: String?,
    private val load: suspend (ChatPicture) -> Loaded,
    private val isNew: (String) -> Boolean,
    private val turn: () -> Turn,
    private val commandLoading: () -> Boolean,
    private val phase: () -> CallPhase,
    /** Whether another sound should be over before a picture appears with its own. */
    private val soundFirst: () -> Boolean = { false },
    private val show: (Drawable) -> Boolean,
    private val isShown: (Drawable) -> Boolean,
    /** Puts the second picture in the place of the first one, if that is still shown. */
    private val swap: (Drawable, Drawable) -> Boolean,
    private val progress: () -> ReplyProgress,
    /** Called when another picture has taken the place of one. */
    private val swapped: () -> Unit = {},
    /** Told whether a picture is loading or waiting that will take the place of the shown ones. */
    private val replacing: (Boolean) -> Unit = {},
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    data class Turn(val number: Int, val working: Boolean)
    /** [content] is the same for the same picture. */
    class Loaded(
        @Volatile var picture: Drawable, val content: Int,
        /** The file of a picture that moves. */
        val moving: ByteArray? = null,
    )
    /** [together] is how many pictures arrived at once. A [prompt] one belongs to what Muse says at that time. */
    private class Arrival(val picture: ChatPicture, val turn: Turn, val atMs: Long, val together: Int, val prompt: Boolean = false)

    /** [key] is null for the picture of a command. */
    private class Entry(val loaded: Loaded, val key: String?, var place: PicturePlace)

    /** The pictures of one reply, in the order of the chat. */
    private class Group(first: Entry, val turn: Turn, val atMs: Long, val prompt: Boolean = false, val command: Boolean = false) {
        val pictures = mutableListOf(first)
        val contents = mutableSetOf(first.loaded.content)
        /** When it should have appeared, if it still waits for pictures before it. */
        var dueMs: Long? = null
        /** Muse has begun to speak about it, but another sound comes first. */
        var cued = false
    }

    private class HeldCard(val turn: Turn, val atMs: Long, val open: () -> Unit) {
        var cued = false
    }

    private val arrivals = Channel<Arrival>(16)
    private var replies = LiveReplies(threadId)
    private val slides = PictureSlides(clock)
    private val cue = PictureCue()
    private val order = PictureOrder()
    /** By key, for the pictures of this call. */
    private val places = mutableMapOf<String, PicturePlace>()
    /** What Muse said about the pictures, by address. */
    private val captions = mutableMapOf<String, String>()
    /** The addresses for which Muse used the command. */
    private val told = mutableSetOf<String>()
    /** Keys of pictures that have arrived, but are not loaded yet. */
    private val coming = mutableSetOf<String>()
    /** Pictures that wait until Muse speaks about them. */
    private var held: Group? = null
    /** A card that is no picture, and waits in the same way. */
    private var heldCard: HeldCard? = null
    private var shown: Group? = null
    /** Everything that was on the screen in this call, in its order, and where the user is in it. A page that the user opens belongs to the card there. */
    private val seen = mutableListOf<Loaded>()
    private var at = -1
    /** What the user went back to, while it is not the picture whose turn it is. */
    private var chosen: Drawable? = null
    /** When the user last went to a picture by hand. */
    private var chosenMs: Long? = null
    @Volatile private var loadingNext = false
    /** The latest arrival that belongs to these pictures. */
    private var last: Arrival? = null
    @Volatile var loading = false
        private set
    /** Whether the user has not seen all pictures yet, or the last one only for a moment. Silence should not end the call meanwhile. */
    @Volatile var unseen = false
        private set

    /** Call for each new subscription. */
    fun opened() {
        replies = LiveReplies(threadId)
    }

    fun feed(event: JSONObject) {
        for (shape in ChatPicture.shapes(event)) CallDiagnostics.shape(shape)
        val inText = replies.feed(event)?.takeIf { it.done }?.let { reply ->
            ChatPicture.textShape(reply.text)?.let(CallDiagnostics::shape)
            ChatPicture.inText(reply.messageId, reply.text)
        }.orEmpty()
        val new = synchronized(slides) {
            order.feed(event)
            val found = inText.mapIndexed { i, picture -> picture to order.ofText(picture.messageId, i) } +
                ChatPicture.inEvent(event).map { it to order.ofCard(event) }
            found.distinctBy { it.first.key }.filter { (picture, place) ->
                isNew(picture.key).also { if (it) expect(picture, place) else move(picture, place) }
            }.map { it.first }
        }
        for (picture in new) {
            CallDiagnostics.record(OPERATION, "received")
            send(Arrival(picture, turn(), clock(), new.size))
        }
    }

    /** Shows pictures that did not arrive during the call, but that Muse speaks about now. */
    fun add(pictures: List<ChatPicture>) {
        for (picture in pictures) {
            synchronized(slides) { expect(picture, order.next()) }
            send(Arrival(picture, turn(), clock(), pictures.size, prompt = true))
        }
    }

    private fun send(arrival: Arrival) {
        if (arrivals.trySend(arrival).isFailure) synchronized(slides) { coming.remove(arrival.picture.key) }
    }

    private fun expect(picture: ChatPicture, place: PicturePlace) {
        places[picture.key] = place
        coming.add(picture.key)
    }

    /** The text of a message can name a picture that has already arrived as a card. */
    private fun move(picture: ChatPicture, place: PicturePlace) {
        // It can also have the words that the card lacked.
        if (picture.caption.isNotEmpty() && captions.putIfAbsent(picture.address, picture.caption) == null) {
            for (entry in listOfNotNull(held, shown).flatMap { it.pictures }.filter { it.key == picture.key }) {
                (entry.loaded.picture as? PhotoCard)?.let { if (it.caption.isEmpty()) it.caption = picture.caption }
            }
        }
        if (places[picture.key]?.let { place < it } != true) return
        places[picture.key] = place
        for (group in listOfNotNull(held, shown)) {
            val entry = group.pictures.find { it.key == picture.key } ?: continue
            entry.place = minOf(entry.place, place)
            group.arrange()
        }
    }

    /** The call has begun with [picture] on the screen. */
    fun begin(picture: Drawable?) = synchronized(slides) { if (picture != null) saw(Loaded(picture, System.identityHashCode(picture))) }

    /** What was on the screen in this call after [from], which is there now, or before it if it is not [onward]. After the last one comes the next of the reply that has not had its turn. */
    fun beside(from: Drawable, onward: Boolean): Drawable? = synchronized(slides) {
        if (!isShown(from)) null else if (onward) seen.getOrNull(at + 1)?.picture ?: unseenSlides().firstOrNull() else seen.getOrNull(at - 1)?.picture
    }

    /** The user goes from [from] to [to], which [beside] has found. The others follow after its time. Returns false if something else has come meanwhile. */
    fun goBeside(from: Drawable, to: Drawable): Boolean = synchronized(slides) {
        val new = to in unseenSlides()
        val loaded = (if (new) shown?.pictures?.find { it.loaded.picture === to }?.loaded else seen.find { it.picture === to }) ?: return@synchronized false
        if (!swap(from, to)) return@synchronized false
        // One that had its turn already does not change whose turn comes next.
        chosen = if (new || to === slides.current) null.also { slides.choose(to) } else to
        chosenMs = clock()
        unseen = true
        saw(loaded)
        true
    }

    private fun saw(loaded: Loaded) {
        if (seen.none { it === loaded }) {
            // Muse can show the same one again.
            seen.removeAll { it.content == loaded.content || id(it) != null && id(it) == id(loaded) }
            if (seen.size == MAX_SEEN) seen.removeAt(0)
            seen += loaded
        }
        at = seen.indexOfFirst { it === loaded }
    }

    private fun id(loaded: Loaded) = loaded.picture.let { (it as? SlidePicture)?.id ?: (it as? PhotoCard)?.id }

    private fun unseenSlides() = slides.left.filter { picture -> seen.none { it.picture === picture } }

    /** What of these pictures should be on the screen. */
    private fun present() = chosen ?: slides.current

    /** The user has just gone there, so it stays for a while. */
    private fun looking() = chosenMs?.let { clock() - it < CHOSEN_MS } == true

    /** Whether something follows by itself, or the user has just begun to look at what is there. After going back, only what is new follows. */
    private fun goesOn() = looking() || if (chosen != null) unseenSlides().isNotEmpty() else slides.fresh || slides.left.isNotEmpty() && !touched()

    /** The user goes to [picture] of the same reply. Returns false if the shown one does not belong to it. */
    fun choose(picture: Drawable): Boolean = synchronized(slides) {
        val current = visible()?.let { present() } ?: return@synchronized false
        val loaded = shown?.pictures?.find { it.loaded.picture === picture }?.loaded ?: return@synchronized false
        (slides.choose(picture) && (current === picture || swap(current, picture))).also {
            if (it) saw(loaded)
            if (it) chosen = null
        }
    }

    /** Muse gives words for pictures of the chat by their addresses, before or after they have arrived. Returns how many are there already. */
    fun caption(words: Map<String, String>): Int = synchronized(slides) {
        captions += words
        told += words.keys
        listOfNotNull(held, shown).flatMap { it.pictures }.count { entry ->
            val text = entry.key?.let { words[it.substringAfter('\n')] } ?: return@count false
            (entry.loaded.picture as? PhotoCard)?.caption = text
            true
        }
    }

    /** Takes a picture that Muse sent with a command. */
    fun command(loaded: Loaded): Boolean = synchronized(slides) {
        val group = Group(Entry(loaded, null, PicturePlace.FIRST), turn(), clock(), command = true)
        val current = held ?: visible()
        val waiting = withWaitingSlides(group.turn)
        if (loaded.picture is SlidePicture && waiting != null && waitingSlides(waiting) >= Slides.LIMIT) return@synchronized false
        when {
            waiting != null -> waiting.add(Entry(loaded, null, order.next()))
            current?.turn?.number != group.turn.number -> hold(group)
            current === held -> current.add(Entry(loaded, null, order.next()))
            loaded.content !in current.contents -> hold(group)
        }
        true
    }

    /** Puts a new drawing of a slide in the place of the one that waits or is shown. Returns whether it is shown, or null if it is neither. */
    fun redraw(picture: SlidePicture): Boolean? = synchronized(slides) {
        fun Group.find() = pictures.lastOrNull { (it.loaded.picture as? SlidePicture)?.id == picture.id }?.loaded
        held?.find()?.let {
            it.picture = picture
            return@synchronized false
        }
        // The user can go back to one that has had its turn.
        val loaded = visible()?.find() ?: seen.lastOrNull { (it.picture as? SlidePicture)?.id == picture.id } ?: return@synchronized null
        val old = loaded.picture
        val current = isShown(old)
        if (current && !swap(old, picture)) return@synchronized null
        val waits = visible() != null && old in slides.left
        loaded.picture = picture
        slides.redraw(old, picture)
        if (chosen === old) chosen = picture
        // It does not come again by itself.
        if (current || waits) current else null
    }

    /** Whether the photo that the device keeps as [id] is shown, or null if it does not wait either. */
    fun photo(id: String): Boolean? = synchronized(slides) {
        fun Drawable?.same() = (this as? PhotoCard)?.id == id
        when {
            held?.pictures?.any { it.loaded.picture.same() } == true -> false
            visible() == null -> null
            present().same() -> true
            slides.left.any { it.same() } -> false
            else -> null
        }
    }

    /** Runs until cancelled. */
    suspend fun run() = coroutineScope<Unit> {
        launch {
            while (true) {
                cue.sample(phase(), clock())
                synchronized(slides) {
                    held?.let(::revealInTime)
                    heldCard?.let(::openInTime)
                    if (!soundFirst()) turnPage()
                    unseen = held != null || heldCard != null || visible() != null && goesOn()
                }
                delay(TICK_MS)
            }
        }
        for (arrival in arrivals) {
            val result = try {
                handle(arrival)
            } finally {
                synchronized(slides) { coming.remove(arrival.picture.key) }
            }
            CallDiagnostics.record(OPERATION, result)
        }
    }

    private suspend fun handle(arrival: Arrival): String {
        val joins = last?.let { together(it, arrival) } == true
        // The page behind a picture has the same picture or one that says less.
        val source = arrival.picture.page && last?.picture?.page == false
        if (joins && (source || synchronized(slides) { (held ?: shown)?.pictures?.size ?: 0 } >= MAX_TOGETHER)) return "skipped"
        val loaded = try {
            loading = true
            loadingNext = !joins
            tellReplacing()
            load(arrival.picture)
        } catch (e: CancellationException) {
            throw e
        } catch (e: CommandFailure) {
            return e.code
        } catch (_: Exception) {
            return "failed"
        } finally {
            loading = false
            loadingNext = false
            tellReplacing()
        }
        if (joins) return synchronized(slides) {
            last = arrival
            if ((held ?: visible())?.add(entry(arrival, loaded)) == true) "ok" else "skipped"
        }
        // A picture that Muse is about to show with a command comes first.
        val waitUntil = clock() + WAIT_MS
        while (commandLoading()) {
            if (clock() >= waitUntil) return "skipped"
            delay(TICK_MS)
        }
        if (outdated(arrival.turn)) return "skipped"
        return synchronized(slides) {
            last = arrival
            val group = Group(entry(arrival, loaded), arrival.turn, arrival.atMs, prompt = arrival.prompt)
            val command = (held ?: visible())?.takeIf { it.command && it.turn.number == arrival.turn.number }
            val waiting = withWaitingSlides(arrival.turn)
            when {
                waiting != null -> waiting.add(entry(arrival, loaded))
                command == null -> hold(group)
                // Muse often shows one picture with a command and then posts all of them, in the order it speaks about them.
                // A single picture follows the one of the command instead, unless it is the same.
                arrival.together == 1 -> command.add(entry(arrival, loaded))
                else -> hold(group)
            }
            "ok"
        }
    }

    /** The user has moved on. A picture from between turns still belongs to the turn it opened. */
    private fun outdated(arrived: Turn) = arrived.working && turn().number != arrived.number

    /** Whether both belong to one reply. Muse can also look for pictures one by one while it works on a turn. */
    private fun together(before: Arrival, next: Arrival) = next.atMs - before.atMs < TOGETHER_MS ||
        before.turn.working && next.turn == before.turn

    /** The next reply can have removed the pictures, or something else replaced them. */
    private fun visible(): Group? = shown?.takeIf { present()?.let(isShown) == true }

    /** How many slides of [group] the user has not seen. */
    private fun waitingSlides(group: Group) =
        (if (group === held) group.pictures.map { it.loaded.picture } else slides.left).count { it is SlidePicture }

    /** The pictures of [turn] with slides that the user has not seen. What comes next joins them, because it would remove them otherwise. */
    private fun withWaitingSlides(turn: Turn): Group? =
        (held ?: visible())?.takeIf { it.turn.number == turn.number && waitingSlides(it) > 0 }

    private fun hold(group: Group) {
        group.cued = held?.let { it.cued && it.turn.number == group.turn.number } == true
        held = group
        tellReplacing()
    }

    private fun tellReplacing() = replacing(loadingNext || held != null)

    private fun entry(arrival: Arrival, loaded: Loaded): Entry {
        // The words of the chat are those of the photo already. Only what Muse said with the command comes before them.
        (loaded.picture as? PhotoCard)?.let { photo -> captions[arrival.picture.address]?.let { if (arrival.picture.address in told || photo.caption.isEmpty()) photo.caption = it } }
        return Entry(loaded, arrival.picture.key, places.getValue(arrival.picture.key))
    }

    private fun Group.add(next: Entry): Boolean {
        val new = contents.add(next.loaded.content)
        if (new) {
            pictures.add(next)
        } else {
            // The chat tells where the picture of a command belongs.
            val same = pictures.first { it.loaded.content == next.loaded.content }
            val words = (next.loaded.picture as? PhotoCard)?.caption.orEmpty()
            (same.loaded.picture as? PhotoCard)?.let { if (it.caption.isEmpty()) it.caption = words }
            same.place = if (same.key == null && next.key != null) next.place else minOf(same.place, next.place)
        }
        arrange()
        return new
    }

    private fun Group.arrange() {
        val before = pictures.toList()
        pictures.sortBy { it.place }
        if (pictures != before) CallDiagnostics.record(OPERATION, "reordered")
        PhotoCards.together(pictures.map { it.loaded.picture })
        if (this === shown) slides.arrange(pictures.map { it.loaded.picture })
    }

    /** Whether [group] should wait a little for pictures that stand before its first one in the chat. */
    private fun incomplete(group: Group): Boolean {
        val first = group.pictures.first().place
        val now = clock()
        if (order.isOpen(first) && now - group.atMs < UNFINISHED_MS) return true
        val due = group.dueMs ?: now.also { group.dueMs = it }
        return now - due < LOADING_MS && coming.any { places.getValue(it) < first }
    }

    /** [open]s a card that is no picture, once Muse speaks about it and no other sound comes first. A later one takes its place. */
    fun openCard(open: () -> Unit) = synchronized(slides) { heldCard = HeldCard(turn(), clock(), open) }

    private fun openInTime(card: HeldCard) {
        if (outdated(card.turn)) {
            heldCard = null
            CallDiagnostics.record(OPERATION, "dropped")
        } else if (!card.cued && !cue.due(card.atMs, clock())) {
            // Muse does not speak about it yet.
        } else if (soundFirst()) {
            card.cued = phase() != CallPhase.THINKING
        } else {
            heldCard = null
            card.open()
        }
    }

    private fun revealInTime(group: Group) {
        if (outdated(group.turn)) {
            held = null
            CallDiagnostics.record(OPERATION, "dropped")
        } else if (group.dueMs == null && !group.cued && !cue.due(if (group.prompt) 0 else group.atMs, clock())) {
            // Muse does not speak about it yet.
        } else if (chosen == null && slides.fresh && visible()?.let { showsSame(it, group) } == false) {
            group.cued = true
        } else if (soundFirst()) {
            // If Muse goes back to work meanwhile, the picture belongs to its next words.
            group.cued = phase() != CallPhase.THINKING
            if (!group.cued) group.dueMs = null
        } else if (!incomplete(group)) {
            held = null
            reveal(group, visible()?.takeIf { it.turn.number == group.turn.number }?.let { present() })
        }
        tellReplacing()
    }

    /** Shows [group], in the place of [before] if that is a picture of the same turn. */
    private fun reveal(group: Group, before: Drawable?) {
        val first = group.pictures.first().loaded
        val known = before != null && shown?.contents?.contains(first.content) == true
        if (!(if (before == null) show(first.picture) else swap(before, first.picture))) return
        shown = group
        chosen = null
        chosenMs = null
        saw(first)
        slides.start(first.picture, progress())
        slides.arrange(group.pictures.map { it.loaded.picture })
        if (before != null && !known) swapped()
        CallDiagnostics.record(OPERATION, "shown")
        CallTimeline.record("picture")
    }

    /** The user goes through the photos by hand, so none follows by itself. */
    private fun touched() = (slides.current as? PhotoCard)?.touched == true

    /** Whether [next] begins with the picture that [group] shows now. Muse often posts the picture of a command again. */
    private fun showsSame(group: Group, next: Group) =
        group.pictures.find { it.loaded.picture === slides.current }?.loaded?.content == next.pictures.first().loaded.content

    /** Changes to the next picture of the reply when its time has come. */
    private fun turnPage() {
        if (visible() == null) return
        val current = present() ?: return
        if (touched() || looking() || chosen != null && unseenSlides().isEmpty()) return
        val next = slides.next(progress()) ?: return
        if (swap(current, next)) {
            chosen = null
            shown?.pictures?.find { it.loaded.picture === next }?.let { saw(it.loaded) }
            CallDiagnostics.record(OPERATION, "shown")
            CallTimeline.record("next picture")
            swapped()
        }
    }

    companion object {
        const val OPERATION = "chat.picture"
        private const val TOGETHER_MS = 5_000L
        private const val WAIT_MS = 20_000L
        private const val UNFINISHED_MS = 3_000L
        private const val LOADING_MS = 5_000L
        private const val TICK_MS = 100L
        private const val MAX_TOGETHER = 8
        /** As long as a slide or a photo that comes by itself. */
        private const val CHOSEN_MS = 8_000L
        /** Each takes at least 1 MiB. */
        private const val MAX_SEEN = 30
    }
}

private fun JSONObject.text(key: String) = (opt(key) as? String)?.takeIf { it.isNotEmpty() }

/**
 * A picture in a chat event: a file on the VM, or, if [web], an image or a page on the web.
 * [page] is a page linked in the text of a reply, which may only be the source of what Muse says.
 * [caption] are the words that the chat has for it.
 */
internal data class ChatPicture(val messageId: String, val address: String, val web: Boolean, val page: Boolean = false, val caption: String = "") {
    /** Identifies the message and the picture. */
    val key get() = messageId.removePrefix("assistant-msg-") + "\n" + address

    companion object {
        private const val PRESENTATION = "delta.presentation"
        private const val SANDBOX = "sandbox:"
        private val finished = setOf("message.assistant", "delta.message_done")
        private const val MAX_DEPTH = 8
        private const val MAX_PER_MESSAGE = 8
        private const val EXTENSIONS = "png|jpe?g|webp|gif"
        private val ignoreCase = RegexOption.IGNORE_CASE
        private val imageFile = Regex(""".+\.($EXTENSIONS)""", ignoreCase)
        private val fileInText = Regex("""sandbox:/[^\s()\[\]"'<>]+\.($EXTENSIONS)\b""", ignoreCase)
        private val vmImageInText = Regex("""!\[[^\]]*]\(\s*<?((?![A-Za-z][A-Za-z0-9+.-]*:)[^\s()<>"']+\.($EXTENSIONS))\b""", ignoreCase)
        /** One level of parentheses is common in addresses, for example on Wikipedia. */
        private const val ADDRESS = """https?://(?:[^\s()<>\]"]|\([^\s()<>]*\))+"""
        private val imageInText = Regex("""!\[[^\]]*]\(\s*<?($ADDRESS)""", ignoreCase)
        /** Of a Markdown image or link, up to its address. */
        private val wordsBefore = Regex("""\[([^\[\]]*)]\(\s*<?$""")
        private val addressInText = Regex(ADDRESS, ignoreCase)
        private val webImageFile = Regex("""https?://[^?#]+\.($EXTENSIONS)([?#].*)?""", ignoreCase)
        private val linkLine = Regex("""\s*(?:[-*]\s+)?(?:\[[^\]]*]\(\s*<?($ADDRESS)>?[^)]*\)|<?($ADDRESS)>?)\s*""", ignoreCase)
        private val fileKeys = listOf("path", "uri", "url", "src")
        private val webImageKeys = setOf(
            "image", "images", "image_url", "imageUrl", "thumbnail", "thumbnail_url", "thumbnailUrl", "preview_image", "og_image",
        )
        /** The first one is the best. The others can be those of a website. */
        private val wordKeys = listOf("caption", "alt", "alt_text", "title")
        private val otherMedia = setOf("video", "videos", "audio", "html")
        /** Kinds without a picture of their own, or whose links are not meant as pictures. */
        private val otherKinds = otherMedia +
            setOf("browser_task", "voice_options", "option", "internal_link_action_card", "space_build_completed")
        private val knownKinds = otherKinds + setOf("external_link", "image", "file")

        private fun messageId(event: JSONObject, payload: JSONObject) =
            payload.text("message_id") ?: event.text("message_id") ?: payload.text("id") ?: ""

        /** The cards of an event: the event itself, or a list in a message. */
        private fun cards(event: JSONObject, payload: JSONObject): List<JSONObject> = buildList {
            if (event.opt("event") == PRESENTATION) add(payload)
            val list = payload.optJSONArray("presentations") ?: return@buildList
            for (i in 0 until minOf(list.length(), 16)) list.optJSONObject(i)?.let(::add)
        }

        fun inEvent(event: JSONObject): List<ChatPicture> {
            val payload = event.optJSONObject("payload") ?: return emptyList()
            if (payload.opt("role") == "user" || event.opt("event") == "message.user") return emptyList()
            val id = messageId(event, payload)
            val found = cards(event, payload).flatMap { card -> inCard(id, card).let { found -> found.map { it.copy(caption = words(card, single = found.size == 1)) } } }.distinctBy { it.address }
            if (found.isNotEmpty() || event.opt("event") !in finished) return found.take(MAX_PER_MESSAGE)
            return files(payload, image = false, depth = 0).distinct().take(MAX_PER_MESSAGE).map { ChatPicture(id, it, web = false) }
        }

        /** What a card says about its picture. Nothing tells which of several pictures a word belongs to. */
        private fun words(card: JSONObject, single: Boolean): String {
            if (!single) return ""
            val places = listOfNotNull(card.optJSONObject("data"), card).flatMap { place ->
                listOfNotNull(place.optJSONObject("image"), place.optJSONArray("images")?.optJSONObject(0), place)
            }
            return wordKeys.firstNotNullOfOrNull { key -> places.firstNotNullOfOrNull { it.text(key)?.let(Captions::clean)?.ifEmpty { null } } }.orEmpty()
        }

        private fun inCard(id: String, card: JSONObject): List<ChatPicture> {
            val kind = card.text("kind")
            if (kind in otherKinds) return emptyList()
            files(card, image = false, depth = 0).ifEmpty { null }?.let { found -> return found.map { ChatPicture(id, it, web = false) } }
            webImages(card, 0).ifEmpty { null }?.let { found -> return found.map { ChatPicture(id, it, web = true) } }
            card.text("image_path")?.let { path ->
                vmPath(path)?.let { return listOf(ChatPicture(id, it, web = false)) }
                address(path)?.let { return listOf(ChatPicture(id, it, web = true)) }
            }
            if (kind != "external_link") return emptyList()
            val page = card.optJSONObject("data")?.text("url") ?: card.text("url")
            return listOfNotNull(page?.takeIf(addressInText::matches)?.let { ChatPicture(id, it, web = true) })
        }

        /** Pictures named in the text of a finished reply. The official app shows links as cards, too. */
        fun inText(id: String, text: String): List<ChatPicture> {
            fun address(match: MatchResult) = match.groups[1]!!.let { it.range.first to it.value }
            fun words(at: Int) = Captions.clean(wordsBefore.find(text.substring(text.lastIndexOf('\n', at - 1) + 1, at))?.groupValues?.get(1).orEmpty())
            val files = fileInText.findAll(text).map { it.range.first to it.value } + vmImageInText.findAll(text).map(::address)
            val addresses = imageInText.findAll(text).map(::address) +
                addressInText.findAll(text).map { it.range.first to it.value }.filter { webImageFile.matches(it.second) }
            val images = (files.mapNotNull { (at, file) -> vmPath(file)?.let { at to ChatPicture(id, it, web = false, caption = words(at)) } } +
                addresses.map { (at, address) -> at to ChatPicture(id, address, web = true, caption = words(at)) }).sortedBy { it.first }.map { it.second }
            val pages = text.lineSequence().mapNotNull { line ->
                linkLine.matchEntire(line)?.groups?.drop(1)?.firstNotNullOfOrNull { it }?.let { it.value to wordsBefore.find(line.substring(0, it.range.first))?.groupValues?.get(1).orEmpty() }
            }.map { (address, words) -> ChatPicture(id, address, web = true, page = true, caption = Captions.clean(words)) }
            return images.distinctBy { it.address }.take(MAX_PER_MESSAGE).toList().ifEmpty { pages.distinctBy { it.address }.take(MAX_PER_MESSAGE).toList() }
        }

        private fun children(node: Any?, depth: Int): Sequence<Pair<String, Any?>> = when {
            depth > MAX_DEPTH -> emptySequence()
            node is JSONArray -> (0 until minOf(node.length(), 16)).asSequence().map { "" to node.opt(it) }
            node is JSONObject -> node.keys().asSequence().filter { it !in otherMedia }.sorted().map { it to node.opt(it) }
            else -> emptySequence()
        }

        /** Every item of a list counts, but an object is one picture, perhaps in several sizes. */
        private fun <T> inChildren(node: Any?, found: Sequence<List<T>>): List<T> =
            if (node is JSONArray) found.flatten().toList() else found.firstOrNull { it.isNotEmpty() }.orEmpty()

        private fun files(node: Any?, image: Boolean, depth: Int): List<String> {
            var isImage = image
            if (node is JSONObject) {
                val mime = node.text("mime") ?: node.text("mime_type")
                if (mime != null && !mime.startsWith("image/")) return emptyList()
                isImage = image || mime != null
                for (key in fileKeys) {
                    val path = node.text(key)?.let(::vmPath) ?: continue
                    if (isImage || imageFile.matches(path)) return listOf(path)
                }
            }
            return inChildren(node, children(node, depth).map { (key, child) ->
                files(child, isImage || key == "image" || key == "images", depth + 1)
            })
        }

        private fun webImages(node: Any?, depth: Int): List<String> = inChildren(node, children(node, depth).map { (key, child) ->
            when {
                key !in webImageKeys -> webImages(child, depth + 1)
                child is JSONArray -> children(child, depth).mapNotNull { address(it.second) }.toList()
                else -> listOfNotNull(address(child))
            }
        })

        private fun address(node: Any?): String? = when (node) {
            is String -> node.takeIf(addressInText::matches)
            is JSONArray -> address(node.opt(0))
            is JSONObject -> listOf("url", "src", "uri").firstNotNullOfOrNull { node.text(it)?.let(::address) }
            else -> null
        }

        /** How [ChatPicture.address] has an address that Muse gives. */
        fun named(address: String) = vmPath(address) ?: address

        private fun vmPath(address: String): String? = when {
            address.startsWith(SANDBOX) -> address.removePrefix(SANDBOX).trimStart('/')
            Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(address) || address.startsWith("//") -> null
            else -> address
        }?.takeIf { it.isNotEmpty() }

        private val fieldName = Regex("[a-z][A-Za-z0-9_]{0,31}")

        /** Field names and value types of the cards in an event, never the values. */
        fun shapes(event: JSONObject): List<String> {
            val payload = event.optJSONObject("payload") ?: return emptyList()
            return cards(event, payload).take(MAX_PER_MESSAGE).map { card ->
                val kind = card.text("kind")
                "card " + (kind?.takeIf(knownKinds::contains) ?: if (kind == null) "none" else "other") + " " + shape(card, 0)
            }
        }

        private fun shape(node: Any?, depth: Int): String = when {
            node is JSONObject && depth > 4 || node is JSONArray && depth > 4 -> "deep"
            node is JSONObject -> node.keys().asSequence().sorted().take(24).joinToString(",", "{", "}") { key ->
                (if (fieldName.matches(key)) key else "key") + ":" + shape(node.opt(key), depth + 1)
            }
            node is JSONArray -> if (node.length() == 0) "[]" else "[" + shape(node.opt(0), depth + 1) + "]"
            node is String -> when {
                node.isEmpty() -> "empty"
                node.startsWith("https://", true) -> "https"
                node.startsWith("http://", true) -> "http"
                node.startsWith(SANDBOX) -> "sandbox"
                else -> "text"
            }
            node is Number -> "number"
            node is Boolean -> "boolean"
            else -> "null"
        }

        /** How a finished reply names pictures and links, as counts only. */
        fun textShape(text: String): String? {
            val links = addressInText.findAll(text).count()
            val files = fileInText.findAll(text).count()
            // Other ways in which a picture may be attached, not understood yet.
            val others = listOf("vm_image" to vmImageInText.findAll(text).count(), "widget" to text.split("[[hatch_widget:").size - 1,
                "file_line" to text.lineSequence().count { it.startsWith("[file:") }).filter { it.second > 0 }
            if (links + files == 0 && others.isEmpty()) return null
            val images = addressInText.findAll(text).count { webImageFile.matches(it.value) }
            val lines = text.lineSequence().count(linkLine::matches)
            return "text {markdown_image:${imageInText.findAll(text).count()},image_address:$images,link_line:$lines,link:$links,vm_file:$files" +
                others.joinToString("") { (name, count) -> ",$name:$count" } + "}"
        }
    }
}
