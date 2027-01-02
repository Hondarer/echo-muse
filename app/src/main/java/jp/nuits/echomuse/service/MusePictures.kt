package jp.nuits.echomuse.service

import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.LinkSession
import jp.nuits.muse.protocol.NoiseHeader
import jp.nuits.muse.protocol.Parameter
import jp.nuits.muse.protocol.ResponseSizeException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

/** Pictures Muse shows during a call. The captions are hidden meanwhile. */
internal object MusePictures {
    const val COMMAND = "echo_muse.display.draw_file"
    const val URL_COMMAND = "echo_muse.display.draw_url"
    const val CAPTION_COMMAND = "echo_muse.display.caption"
    /** Picture area of the call screen in pixels. */
    const val WIDTH = 740
    const val HEIGHT = 364
    /** Width to height of a crop that fills the area, in numbers that are easy to follow. */
    const val CROP_WIDTH = 2
    const val CROP_HEIGHT = 1
    const val MAX_BYTES = 4 * 1024 * 1024
    private const val MAX_PIXELS = 50_000_000L
    private const val MAX_CAPTIONS = 16
    private const val PART_BYTES = 256 * 1024
    private const val OUTSIDE = "Outside a call, it appears once on the standby screen with a sound, several one after another, and is kept as an earlier photo. Do so only when the user asks for it, or for a task that they asked for, and with nothing private. " +
        "appears tells when: now, after_other_cards or later. In night mode, shown is false and it is only kept, so do not send it again. "
    private val CONTENT_RANGE = Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)

    /** Path of a VM file for the daemon's file API, or null if it is not acceptable. */
    fun rawPath(path: String): String? {
        val file = path.trimStart('/')
        if (file.isEmpty() || path.toByteArray().size > 1024 || ".." in file.split('/')) return null
        if (path.any { it.code < 32 || it.code == 127 || it == '\\' }) return null
        return buildString {
            append("/fs/raw/")
            for (byte in file.toByteArray()) {
                val c = byte.toInt().toChar()
                if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~/") append(c)
                else append("%%%02X".format(byte.toInt() and 255))
            }
        }
    }

    /** Largest size within the picture area that keeps the shape. Small pictures are not enlarged here. */
    fun fit(width: Int, height: Int): Pair<Int, Int> {
        val scale = minOf(1.0, WIDTH.toDouble() / width, HEIGHT.toDouble() / height)
        return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
    }

    /**
     * [beginShow] refuses when no picture can be shown now. The function it returns shows the picture, or returns false if the call it was meant for has ended.
     * Without a call, it returns null, and the photo goes to [outside], which answers. [card] makes a card of a photo, and pins it if Muse wants that in the arguments.
     */
    fun command(session: LinkSession, card: (NewPhoto, args: JSONObject, answer: JSONObject) -> Drawable, outside: (NewPhoto, args: JSONObject) -> JSONObject, beginShow: () -> ((ChatPictures.Loaded) -> Boolean)?) = Command(
        name = COMMAND,
        description = "Show an image file from this VM on the screen, in a call or not. $OUTSIDE" +
            "Use it for pictures you made on this VM, such as drawings and charts, when the user says \"show me\" or \"見せて\" in a call, " +
            "even without naming a device, and whenever you offer such a picture " +
            "or read out a message that you sent with one. " +
            "For a picture from the web in a call, post a card in the chat instead: it appears on this screen automatically. " +
            "Link the original image file itself when you can. For a link to a page, this screen shows the preview image of the website, " +
            "which often cuts off the top and bottom of an upright photo. " +
            "Several cards are shown one after another while you talk, so talk about them in the order you post them. " +
            "It stays until you answer the user's next request, or the call ends. JPEG, PNG, WebP or GIF, up to 4 MiB. " +
            "The area is ${WIDTH}x$HEIGHT pixels. The device fits the whole image into it, so send a photo as it is, also an upright one: never stretch or pad it, and do not crop it on your own. " +
            "Only when the user asks to crop it, or to see it larger by cutting off the edges, crop it to $CROP_WIDTH:$CROP_HEIGHT (width:height). " +
            "That fills the area in voice and video calls. Keep the main subject inside and the result at least $WIDTH pixels wide if the original allows it. " +
            "To crop a picture from the web, save it on this VM first and show the result with this command. " +
            "For a drawing or chart that you make for this screen, use landscape with large details. Replies when the image is ready. " +
            "It appears as soon as you speak, so talk about it next.",
        required = mapOf("path" to Parameter(JsonType.STRING, "Image path on the VM, e.g. workspace/picture.jpg")),
        optional = CAPTION,
        timeoutMs = 55_000,
    ) { args ->
        val path = rawPath(args.getString("path")) ?: throw CommandFailure("bad_params", "Invalid image path")
        run(beginShow, args, args.getString("path"), card, outside) { download(session, path) }
    }

    fun urlCommand(web: WebPictures, card: (NewPhoto, args: JSONObject, answer: JSONObject) -> Drawable, outside: (NewPhoto, args: JSONObject) -> JSONObject, beginShow: () -> ((ChatPictures.Loaded) -> Boolean)?) = Command(
        name = URL_COMMAND,
        description = "Show a picture from the web on the screen, in a call or not. $OUTSIDE" +
            "In a call, this is a fallback for when you cannot post the picture in the chat: cards and image links in the chat appear on this screen automatically then, " +
            "so do not send the same picture again. " +
            "The device reads the address itself: https only, public servers only, JPEG, PNG, WebP or GIF up to 4 MiB. " +
            "Prefer the address of the original image itself. For a web page, its preview image is shown, which is often cropped.",
        required = mapOf("url" to Parameter(JsonType.STRING, "https:// address of the image, or of a web page with a preview image.")),
        optional = CAPTION,
        timeoutMs = 35_000,
    ) { args -> run(beginShow, args, args.getString("url"), card, outside) { web.load(args.getString("url")) } }

    private val CAPTION = mapOf("caption" to Parameter(JsonType.STRING, "Always give it: what the picture shows, in the user's language, up to about 20 characters, no full stop. It stands at the lower right.")) + PinWish.PIN

    private fun caption(args: JSONObject) = Captions.clean(args.optString("caption"))

    /** [tell] passes on the captions by address in the current call, and returns how many of the pictures are there. It pins them if Muse wants that in the arguments. */
    fun captionCommand(tell: (Map<String, String>, args: JSONObject, answer: JSONObject) -> Int) = Command(
        CAPTION_COMMAND,
        "Write captions on the pictures that you post in the chat during a call (cards, image links). Call it once per reply, right after posting them, with all pictures of the reply. " +
            "Not for pictures of draw_file and draw_url, which take a caption themselves. With pin, it also pins all of these photos to the standby screen (ピン止め), each as a card of its own. To pin only some of them, or for different times, use ${KeptPhotos.PIN}.",
        required = mapOf("captions" to Parameter(JsonType.OBJECT, "The address of each picture exactly as posted, with its caption: what it shows, in the user's language, up to about 20 characters. {\"https://...\": \"...\"}")),
        optional = PinWish.PIN,
    ) { args ->
        val words = args.getJSONObject("captions").let { given ->
            given.keys().asSequence().take(MAX_CAPTIONS).mapNotNull { address ->
                (given.opt(address) as? String)?.let(Captions::clean)?.ifEmpty { null }?.let { ChatPicture.named(address) to it }
            }.toMap()
        }
        if (words.isEmpty()) throw CommandFailure("bad_params", "captions must have an address and a text for each picture")
        JSONObject().put("accepted", words.size).also { it.put("on_screen_or_waiting", tell(words, args, it)) }
    }

    private val running = AtomicInteger()
    /** Whether a command is loading a picture now. */
    val loading get() = running.get() > 0

    private suspend fun run(
        beginShow: () -> ((ChatPictures.Loaded) -> Boolean)?, args: JSONObject, address: String,
        card: (NewPhoto, JSONObject, JSONObject) -> Drawable, outside: (NewPhoto, JSONObject) -> JSONObject, load: suspend () -> ByteArray,
    ): JSONObject {
        val show = beginShow()
        running.incrementAndGet()
        try {
            val bytes = load()
            val picture = picture(bytes, COMMAND)
            val answer = JSONObject()
            val photo = NewPhoto(picture, caption(args), ChatPicture.named(address), moving(picture, bytes))
            if (show == null) return withContext(Dispatchers.Default) { outside(photo, args) }.put("bytes", bytes.size)
            val card = withContext(Dispatchers.Default) { card(photo, args, answer) }
            if (!show(ChatPictures.Loaded(card, bytes.contentHashCode()))) {
                // Muse should know of the pin.
                if (!answer.optBoolean("pinned")) throw callEnded()
                return answer.put("shown", false).put("reason", "call_ended")
            }
            return answer.put("shown", true).put("bytes", bytes.size)
        } finally {
            running.decrementAndGet()
        }
    }

    /** Records the shape under [operation], because Muse or a website may have cropped the picture before. */
    private suspend fun picture(bytes: ByteArray, operation: String) = withContext(Dispatchers.IO) { decode(bytes) }
        .also { CallDiagnostics.record(operation, shape(it.intrinsicWidth, it.intrinsicHeight)) }

    fun shape(width: Int, height: Int) = when {
        width > height -> "landscape"
        width < height -> "portrait"
        else -> "square"
    }

    /** Loads a picture of the chat. */
    suspend fun load(session: LinkSession, web: WebPictures, picture: ChatPicture): ChatPictures.Loaded {
        val bytes = if (picture.web) web.load(picture.address)
        else download(session, rawPath(picture.address) ?: throw CommandFailure("bad_params", "Invalid image path"))
        return picture(bytes, ChatPictures.OPERATION).let { ChatPictures.Loaded(it, bytes.contentHashCode(), moving(it, bytes)) }
    }

    fun moving(picture: Drawable, bytes: ByteArray) = bytes.takeIf { picture is Animatable }

    fun noCall() = CommandFailure("no_call", "Captions are for the pictures of a call. Outside one, use $COMMAND or $URL_COMMAND.")
    private fun callEnded() = CommandFailure("call_ended", "The call ended before the image could be shown")
    private fun changed(what: String) = CommandFailure("download_failed", "Incomplete or changed $what")
    private fun tooLarge() = CommandFailure("too_large", "The image exceeds 4 MiB or 50 megapixels")
    private fun tooLarge(what: String, maxBytes: Int) =
        CommandFailure("too_large", "The $what exceeds ${maxBytes / (1024 * 1024)} MiB")

    /** Total size from the Content-Range of a part starting at [offset], or null if it does not match. */
    fun totalBytes(contentRange: String?, offset: Int): Long? {
        val (first, last, total) = CONTENT_RANGE.matchEntire(contentRange.orEmpty())?.destructured ?: return null
        val size = total.toLongOrNull() ?: return null
        return size.takeIf { first.toLongOrNull() == offset.toLong() && last.toLongOrNull() == minOf(size, offset + PART_BYTES.toLong()) - 1 }
    }

    /** Reads the file in parts, as the official SDK does. */
    suspend fun download(
        session: LinkSession, path: String, maxBytes: Int = MAX_BYTES, accept: String = "image/*", what: String = "image",
    ): ByteArray = try {
        val data = ByteArrayOutputStream()
        var etag: String? = null
        do {
            val offset = data.size()
            val headers = listOf(
                NoiseHeader("Accept", accept),
                NoiseHeader("Range", "bytes=$offset-${offset + PART_BYTES - 1}"),
            )
            val total = session.streamHttp("GET", path, headers = headers, maxBufferBytes = maxBytes) { status, stream ->
                fun header(name: String) = stream.responseHeaders.firstOrNull { it.key.equals(name, true) }?.value?.trim()
                if (status == 404) throw CommandFailure("not_found", "Check the $what path on this VM")
                if (status != 206 && !(status == 200 && offset == 0)) {
                    throw CommandFailure("download_failed", "VM returned HTTP $status")
                }
                val size = if (status == 200) null else totalBytes(header("Content-Range"), offset) ?: throw changed(what)
                if (size != null && size > maxBytes) throw tooLarge(what, maxBytes)
                if (offset == 0) etag = header("ETag") else if (etag != header("ETag")) throw changed(what)
                while (true) {
                    val chunk = stream.readChunk() ?: break
                    if (chunk.size > maxBytes - data.size()) throw tooLarge(what, maxBytes)
                    data.write(chunk)
                }
                if (size != null && data.size().toLong() != minOf(size, offset + PART_BYTES.toLong())) throw changed(what)
                size ?: data.size().toLong()
            }
        } while (data.size() < total)
        data.toByteArray()
    } catch (_: ResponseSizeException) {
        throw tooLarge(what, maxBytes)
    } catch (_: IOException) {
        throw CommandFailure("download_failed", "Could not download the $what")
    }

    fun decode(bytes: ByteArray): Drawable = try {
        ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val size = info.size
            if (size.width.toLong() * size.height > MAX_PIXELS) throw tooLarge()
            val (width, height) = fit(size.width, size.height)
            decoder.setTargetSize(width, height)
            // The standby screen is also drawn into a bitmap, where hardware bitmaps cannot be used.
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } catch (_: IOException) {
        throw CommandFailure("not_image", "Provide a JPEG, PNG, WebP or GIF image")
    }
}

/**
 * Decides which reply removes the picture. Muse usually explains a picture right after showing it,
 * so that explanation keeps it and the reply of the next turn removes it.
 */
internal class PictureTurns {
    private var picture: Drawable? = null
    private var following: Drawable? = null
    private var explained = false
    private var working = false
    private var arrivedWorking = false
    private var newTurn = false
    private var videoSpokeMs: Long? = null
    private var replied = false
    private var number = 0

    /** The turn that something arriving now belongs to. After a long silence in a video call, that is the next reply. */
    @Synchronized
    fun turnAt(nowMs: Long) = ChatPictures.Turn(if (videoSilent(nowMs)) number + 1 else number, working)

    private fun videoSilent(nowMs: Long) = videoSpokeMs?.let { nowMs - it >= VIDEO_REPLY_GAP_MS } ?: false

    /** Call before handling each event, so that a picture is tied to the turn it arrived in. */
    @Synchronized
    fun notice(current: Drawable?, fromChat: Boolean) {
        if (current === picture) return
        picture = current
        if (current != null && current === following) return
        explained = false
        newTurn = false
        // A picture of the chat can load until after the reply it belongs to. The next reply removes it.
        arrivedWorking = working || fromChat && replied
    }

    /** Call before [next] takes the place of a picture of the same reply. */
    @Synchronized
    fun follow(next: Drawable) {
        following = next
    }

    @Synchronized
    fun follows(shown: Drawable) = shown === following

    /** Voice calls report when Muse starts and finishes working on a turn. */
    @Synchronized
    fun working(now: Boolean) {
        if (now && !working) {
            newTurn = true
            replied = false
            number++
        }
        working = now
    }

    /** Returns true if this reply removes the picture. */
    @Synchronized
    fun voiceReply(): Boolean {
        // A picture that arrives between turns comes from background work, whose result opens the next turn.
        val remove = picture != null && newTurn && (explained || arrivedWorking)
        newTurn = false
        explained = true
        replied = true
        return remove
    }

    /** Video calls only report sound, so a long silence separates replies. */
    @Synchronized
    fun videoReply(nowMs: Long): Boolean {
        val newReply = videoSpokeMs == null || videoSilent(nowMs)
        if (newReply) number++
        videoSpokeMs = nowMs
        val remove = picture != null && explained && newReply
        explained = true
        return remove
    }

    private companion object {
        const val VIDEO_REPLY_GAP_MS = 3_000L
    }
}
