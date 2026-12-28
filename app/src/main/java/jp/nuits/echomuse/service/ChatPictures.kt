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
    class Loaded(val picture: Drawable, val content: Int)
    /** [together] is how many pictures arrived at once. A [prompt] one belongs to what Muse says at that time. */
    private class Arrival(val picture: ChatPicture, val turn: Turn, val atMs: Long, val together: Int, val prompt: Boolean = false)

    /** The pictures of one reply. */
    private class Group(first: Loaded, val turn: Turn, val atMs: Long, val prompt: Boolean = false, val command: Boolean = false) {
        val pictures = mutableListOf(first)
        val contents = mutableSetOf(first.content)
    }

    private val arrivals = Channel<Arrival>(16)
    private var replies = LiveReplies(threadId)
    private val slides = PictureSlides(clock)
    private val cue = PictureCue()
    /** Pictures that wait until Muse speaks about them. */
    private var held: Group? = null
    private var shown: Group? = null
    @Volatile private var loadingNext = false
    /** The latest arrival that belongs to these pictures. */
    private var last: Arrival? = null
    @Volatile var loading = false
        private set

    /** Call for each new subscription. */
    fun opened() {
        replies = LiveReplies(threadId)
    }

    fun feed(event: JSONObject) {
        for (shape in ChatPicture.shapes(event)) CallDiagnostics.shape(shape)
        val found = ChatPicture.inEvent(event) + replies.feed(event)?.takeIf { it.done }?.let { reply ->
            ChatPicture.textShape(reply.text)?.let(CallDiagnostics::shape)
            ChatPicture.inText(reply.messageId, reply.text)
        }.orEmpty()
        val new = found.distinct().filter { isNew(it.key) }
        for (picture in new) {
            CallDiagnostics.record(OPERATION, "received")
            arrivals.trySend(Arrival(picture, turn(), clock(), new.size))
        }
    }

    /** Shows pictures that did not arrive during the call, but that Muse speaks about now. */
    fun add(pictures: List<ChatPicture>) {
        for (picture in pictures) arrivals.trySend(Arrival(picture, turn(), clock(), pictures.size, prompt = true))
    }

    /** Takes a picture that Muse sent with a command. */
    fun command(loaded: Loaded) = synchronized(slides) {
        val group = Group(loaded, turn(), clock(), command = true)
        val current = held ?: visible()
        when {
            current?.turn?.number != group.turn.number -> hold(group)
            current === held -> current.add(loaded)
            loaded.content !in current.contents -> hold(group)
        }
    }

    /** Runs until cancelled. */
    suspend fun run() = coroutineScope<Unit> {
        launch {
            while (true) {
                cue.sample(phase(), clock())
                synchronized(slides) {
                    held?.let(::revealInTime)
                    turnPage()
                }
                delay(TICK_MS)
            }
        }
        for (arrival in arrivals) CallDiagnostics.record(OPERATION, handle(arrival))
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
            if ((held ?: visible())?.add(loaded) == true) "ok" else "skipped"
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
            val group = Group(loaded, arrival.turn, arrival.atMs, prompt = arrival.prompt)
            val command = (held ?: visible())?.takeIf { it.command && it.turn.number == arrival.turn.number }
            when {
                command == null -> hold(group)
                // Muse often shows one picture with a command and then posts all of them, in the order it speaks about them.
                // A single picture follows the one of the command instead, unless it is the same.
                arrival.together == 1 -> command.add(loaded)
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
    private fun visible(): Group? = shown?.takeIf { slides.current?.let(isShown) == true }

    private fun hold(group: Group) {
        held = group
        tellReplacing()
    }

    private fun tellReplacing() = replacing(loadingNext || held != null)

    private fun Group.add(next: Loaded): Boolean {
        if (!contents.add(next.content)) return false
        pictures.add(next)
        if (this === shown) slides.add(next.picture)
        return true
    }

    private fun revealInTime(group: Group) {
        if (outdated(group.turn)) {
            held = null
            CallDiagnostics.record(OPERATION, "dropped")
        } else if (cue.due(if (group.prompt) 0 else group.atMs, clock())) {
            held = null
            reveal(group, visible()?.takeIf { it.turn.number == group.turn.number }?.let { slides.current })
        }
        tellReplacing()
    }

    /** Shows [group], in the place of [before] if that is a picture of the same turn. */
    private fun reveal(group: Group, before: Drawable?) {
        val first = group.pictures.first()
        val known = before != null && shown?.contents?.contains(first.content) == true
        if (!(if (before == null) show(first.picture) else swap(before, first.picture))) return
        shown = group
        slides.start(first.picture, progress())
        group.pictures.drop(1).forEach { slides.add(it.picture) }
        if (before != null && !known) swapped()
        CallDiagnostics.record(OPERATION, "shown")
        CallTimeline.record("picture")
    }

    /** Changes to the next picture of the reply when its time has come. */
    private fun turnPage() {
        if (visible() == null) return
        val current = slides.current ?: return
        val next = slides.next(progress()) ?: return
        if (swap(current, next)) {
            CallDiagnostics.record(OPERATION, "shown")
            CallTimeline.record("next picture")
            swapped()
        }
    }

    companion object {
        const val OPERATION = "chat.picture"
        private const val TOGETHER_MS = 5_000L
        private const val WAIT_MS = 20_000L
        private const val TICK_MS = 100L
        private const val MAX_TOGETHER = 8
    }
}

private fun JSONObject.text(key: String) = (opt(key) as? String)?.takeIf { it.isNotEmpty() }

/**
 * A picture in a chat event: a file on the VM, or, if [web], an image or a page on the web.
 * [page] is a page linked in the text of a reply, which may only be the source of what Muse says.
 */
internal data class ChatPicture(val messageId: String, val address: String, val web: Boolean, val page: Boolean = false) {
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
        private val addressInText = Regex(ADDRESS, ignoreCase)
        private val webImageFile = Regex("""https?://[^?#]+\.($EXTENSIONS)([?#].*)?""", ignoreCase)
        private val linkLine = Regex("""\s*(?:[-*]\s+)?(?:\[[^\]]*]\(\s*<?($ADDRESS)>?[^)]*\)|<?($ADDRESS)>?)\s*""", ignoreCase)
        private val fileKeys = listOf("path", "uri", "url", "src")
        private val webImageKeys = setOf(
            "image", "images", "image_url", "imageUrl", "thumbnail", "thumbnail_url", "thumbnailUrl", "preview_image", "og_image",
        )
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
            val found = cards(event, payload).flatMap { inCard(id, it) }.distinct()
            if (found.isNotEmpty() || event.opt("event") !in finished) return found.take(MAX_PER_MESSAGE)
            return files(payload, image = false, depth = 0).distinct().take(MAX_PER_MESSAGE).map { ChatPicture(id, it, web = false) }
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
            val files = fileInText.findAll(text).map { it.value } + vmImageInText.findAll(text).map { it.groupValues[1] }
            val images = files.mapNotNull(::vmPath).map { ChatPicture(id, it, web = false) } +
                imageInText.findAll(text).map { ChatPicture(id, it.groupValues[1], web = true) } +
                addressInText.findAll(text).map { it.value }.filter(webImageFile::matches).map { ChatPicture(id, it, web = true) }
            val pages = text.lineSequence().mapNotNull { line ->
                linkLine.matchEntire(line)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
            }.map { ChatPicture(id, it, web = true, page = true) }
            return images.distinct().take(MAX_PER_MESSAGE).toList().ifEmpty { pages.distinct().take(MAX_PER_MESSAGE).toList() }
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
