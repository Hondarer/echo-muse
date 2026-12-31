package jp.nuits.echomuse.service

import jp.nuits.echomuse.phone.PhoneNotice
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.LinkSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** The speech that was made for notifications. It has hashes instead of the texts, which must not stay on the device. */
internal class NoticeVoiceCache(private val dir: () -> File?, private val clock: () -> Long = System::currentTimeMillis) {
    private class Entry(val uses: Int, val usedMs: Long)

    private val entries = linkedMapOf<String, Entry>()
    private var loaded = false

    /** The voice that all the speech here has. Empty if that is not known yet. */
    @get:Synchronized
    var voice = ""
        get() { load(); return field }
        private set

    /** Speech in another voice is of no use. */
    @Synchronized
    fun useVoice(id: String) {
        load()
        if (id == voice) return
        removeAll(entries.keys.toList())
        voice = id
        save()
    }

    /** Counts as a use. */
    @Synchronized
    fun get(key: String): ByteArray? {
        load()
        prune(null)
        val entry = entries[key] ?: return null
        val bytes = try { file(key)?.readBytes() } catch (_: IOException) { null }
        if (bytes == null || bytes.isEmpty()) entries.remove(key) else entries[key] = Entry(entry.uses + 1, clock())
        save()
        return bytes?.takeIf { it.isNotEmpty() }
    }

    @Synchronized
    fun put(key: String, mp3: ByteArray) {
        load()
        val target = file(key) ?: return
        try {
            target.parentFile?.mkdirs()
            if ((target.parentFile?.usableSpace ?: 0L) < MIN_FREE_BYTES) return
            replace(target, mp3)
        } catch (_: IOException) {
            return
        }
        entries[key] = Entry(1, clock())
        prune(key)
        save()
    }

    @Synchronized
    fun clear() {
        load()
        removeAll(entries.keys.toList())
        voice = ""
        save()
    }

    /** For dumpsys. */
    @Synchronized
    fun report(): String {
        load()
        return "notice voice: ${entries.size} kept, ${entries.keys.sumOf { file(it)?.length() ?: 0L } / 1024} KB, ${entries.values.count { it.uses > 1 }} used again"
    }

    /** Drops what has not been used for long, then the least used beyond [MAX]. [fresh] stays: it had no chance to be used again. */
    private fun prune(fresh: String?) {
        val now = clock()
        // A clock that was set back makes everything look new, which is harmless.
        removeAll(entries.filter { now - it.value.usedMs > KEEP_MS }.keys.toList())
        removeAll(entries.filter { it.key != fresh }.entries.sortedWith(compareBy({ it.value.uses }, { it.value.usedMs }))
            .take((entries.size - MAX).coerceAtLeast(0)).map { it.key })
    }

    private fun removeAll(keys: List<String>) = keys.forEach { file(it)?.delete(); entries.remove(it) }

    private fun file(key: String) = dir()?.let { File(it, "$key.mp3") }

    private fun load() {
        if (loaded) return
        val folder = dir() ?: return
        loaded = true
        try {
            val saved = JSONObject(File(folder, INDEX).readText())
            voice = saved.optString("voice")
            val all = saved.getJSONObject("entries")
            for (key in all.keys()) all.getJSONArray(key).let { entries[key] = Entry(it.getInt(0), it.getLong(1)) }
        } catch (_: IOException) {
        } catch (_: JSONException) {
            entries.clear()
        }
        // Without the index, nobody would ever remove them.
        folder.listFiles()?.filter { it.name != INDEX && it.name.removeSuffix(".mp3") !in entries }?.forEach { it.delete() }
    }

    private fun save() {
        val folder = dir() ?: return
        val all = JSONObject()
        entries.forEach { (key, entry) -> all.put(key, org.json.JSONArray(listOf(entry.uses, entry.usedMs))) }
        try {
            folder.mkdirs()
            replace(File(folder, INDEX), JSONObject().put("voice", voice).put("entries", all).toString().toByteArray())
        } catch (_: IOException) {
        }
    }

    private fun replace(target: File, bytes: ByteArray) {
        val fresh = File(target.path + ".new")
        fresh.writeBytes(bytes)
        Files.move(fresh.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {
        const val FOLDER = "notice-voice"
        const val MAX = 100
        const val KEEP_MS = 30L * 24 * 3_600_000
        private const val INDEX = "index.json"
        private const val MIN_FREE_BYTES = 200L * 1024 * 1024
    }
}

/**
 * Gets notifications of the iPhone as speech in the voice of Muse. A small program on the VM makes it (scripts/notice-voice/server.py),
 * so Muse itself does not have to answer, and nothing appears in a chat.
 */
internal class NoticeVoice(
    private val cache: NoticeVoiceCache,
    /** Null while Muse cannot be reached. */
    private val server: () -> Server?,
    private val record: (String) -> Unit = {},
) {
    interface Server {
        /** Null if there is no such file. */
        suspend fun read(path: String): ByteArray?
        suspend fun write(path: String, bytes: ByteArray)
    }

    /** An MP3, or null if there is none in time. */
    suspend fun load(text: String): ByteArray? = try {
        find(text)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        record("failed")
        null
    }

    private suspend fun find(text: String): ByteArray? {
        val link = server()
        // Without an answer, the voice is probably still the one of the last time.
        if (link != null) currentVoice(link)?.let(cache::useVoice)
        val voice = cache.voice
        if (voice.isEmpty()) return null.also { record("unavailable") }
        val key = key(voice, text)
        cache.get(key)?.let { record("cached"); return it }
        if (link == null) return null.also { record("disconnected") }
        record("requested")
        var refused = false
        val mp3 = withTimeoutOrNull(WAIT_MS) {
            link.write("$DIR/in/$key.txt", text.toByteArray())
            var tries = 0
            while (true) {
                delay(POLL_MS)
                link.read("$DIR/out/$key.mp3")?.let { return@withTimeoutOrNull it }
                if (++tries % 4 == 0 && link.read("$DIR/out/$key.err") != null) {
                    refused = true
                    return@withTimeoutOrNull null
                }
            }
            @Suppress("UNREACHABLE_CODE") null
        }
        record(if (mp3 != null) "received" else if (refused) "rejected" else "timeout")
        return mp3?.takeIf { it.isNotEmpty() }?.also { cache.put(key, it) }
    }

    private suspend fun currentVoice(link: Server): String? = try {
        withTimeoutOrNull(STATUS_MS) { link.read("$DIR/status.json") }
            ?.let { JSONObject(it.decodeToString()).optString("voice") }?.takeIf { it.isNotEmpty() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** Files on the VM, over the connection of the device. */
    class Vm(private val session: LinkSession) : Server {
        override suspend fun read(path: String): ByteArray? = try {
            MusePictures.download(session, checkNotNull(MusePictures.rawPath(path)), MAX_BYTES, "*/*", "file")
        } catch (e: CommandFailure) {
            if (e.code == "not_found") null else throw e
        }

        override suspend fun write(path: String, bytes: ByteArray) {
            MuseFiles.upload(session, path, "text/plain", bytes)
        }
    }

    companion object {
        const val OPERATION = "iphone.voice"
        const val DIR = "workspace/echo-muse-tts"
        const val MAX_MESSAGE = 100
        private const val MAX_BYTES = 4 * 1024 * 1024
        private const val POLL_MS = 250L
        private const val STATUS_MS = 1_500L
        /** Later, the notification has left the screen. */
        const val WAIT_MS = 15_000L
        private val link = Regex("""https?://[!-~]+""")

        /** The program on the VM calculates the same, so it notices an incomplete text or another voice. */
        fun key(voice: String, text: String) = MessageDigest.getInstance("SHA-256").digest("$voice\n$text".toByteArray())
            .joinToString("") { "%02x".format(it) }

        /** What to say: the app, the title, which is mostly the sender, and the beginning of the message. [linkWord] stands for addresses, [more] for the rest. */
        fun words(notice: PhoneNotice, linkWord: String, more: String): String {
            val message = plain(notice.message.replace(link, linkWord))
            val cut = message.codePointCount(0, message.length) > MAX_MESSAGE
            val body = if (cut) message.substring(0, message.offsetByCodePoints(0, MAX_MESSAGE)) + "…" else message
            return listOf(plain(notice.appName), plain(notice.title), body, if (cut) more else "")
                .filter { it.isNotEmpty() }.joinToString("") { if (it.last() in "。.!?！？…") it else "$it。" }
        }

        /** Without emoji and control characters, which are not for the ear. */
        private fun plain(text: String) = buildString {
            text.codePoints().forEach {
                // Variation selectors belong to emoji.
                if (it !in 0xFE00..0xFE0F) when (Character.getType(it).toByte()) {
                    Character.OTHER_SYMBOL, Character.MODIFIER_SYMBOL, Character.SURROGATE, Character.PRIVATE_USE, Character.FORMAT -> Unit
                    Character.CONTROL -> append(' ')
                    else -> appendCodePoint(it)
                }
            }
        }.replace(Regex("""\s+"""), " ").trim()
    }
}
