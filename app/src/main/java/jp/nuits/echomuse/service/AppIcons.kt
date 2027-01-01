package jp.nuits.echomuse.service

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** The icons that are known, by the bundle ID of the app. */
class AppIconSet(private val icons: Map<String, Bitmap> = emptyMap()) {
    operator fun get(id: String) = icons[id]

    /** Which apps someone uses must not end up in a log. */
    override fun toString() = "AppIconSet(${icons.size})"
}

/**
 * The icons of the apps of the iPhone. The iPhone does not pass them on, so each is read once from the App Store and kept in [dir].
 * Apple learns the bundle ID of the app, and nothing of a notification.
 */
internal class AppIcons(
    private val dir: () -> File?,
    private val country: () -> String,
    /** A new icon is there, or the old ones have gone. */
    private val changed: (AppIconSet) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val get: suspend (HttpUrl) -> ByteArray = WebText::bytes,
) {
    private val icons = HashMap<String, Bitmap>()
    private val lock = Mutex()
    private var loaded = false
    /** Without an answer, the next notification does not ask again right away. */
    private var failedMs: Long? = null

    /** Gets what is missing for the apps that are there [now], one after the other, and forgets the others. Not on the main thread. */
    suspend fun update(now: () -> List<String>) = lock.withLock {
        val folder = dir() ?: return@withLock
        val wanted = now().filter(ID::matches)
        val first = !loaded
        if (first) load(folder, wanted)
        val gone = icons.keys - wanted.toSet()
        icons -= gone
        folder.listFiles()?.filter { it.name.removeSuffix(NONE).removeSuffix(ICON) !in wanted }?.forEach { it.delete() }
        if (first || gone.isNotEmpty()) tell()
        if (failedMs?.let { clock() - it in 0 until RETRY_MS } == true) return@withLock
        for (id in wanted) {
            // The user may have cleared the list in the meantime.
            if (id in icons || isMissing(folder, id) || id !in now()) continue
            try {
                folder.mkdirs()
                val bytes = find(id)
                val icon = bytes?.let(::decode)
                if (icon == null) {
                    File(folder, id + NONE).writeBytes(ByteArray(0))
                    continue
                }
                val fresh = File(folder, "$id.new")
                fresh.writeBytes(bytes)
                if (!fresh.renameTo(File(folder, id + ICON))) throw IOException("The icon was not kept")
                icons[id] = icon
                tell()
            } catch (_: IOException) {
                failedMs = clock()
                return@withLock
            }
        }
        failedMs = null
    }

    private fun tell() = changed(AppIconSet(icons.toMap()))

    private fun load(folder: File, wanted: List<String>) {
        for (id in wanted) {
            val file = File(folder, id + ICON)
            if (!file.exists()) continue
            val icon = try { decode(file.readBytes()) } catch (_: IOException) { null }
            if (icon != null) icons[id] = icon
        }
        loaded = true
    }

    /** The App Store did not have it, and that was not long ago. */
    private fun isMissing(folder: File, id: String) = File(folder, id + NONE).let { it.exists() && clock() - it.lastModified() < MISSING_MS }

    /** Null if the App Store does not have the app. */
    private suspend fun find(id: String): ByteArray? {
        val url = LOOKUP.newBuilder().addQueryParameter("bundleId", id).addQueryParameter("country", country()).build()
        val address = try {
            JSONObject(get(url).decodeToString()).getJSONArray("results").optJSONObject(0)?.optString("artworkUrl100").orEmpty()
        } catch (_: JSONException) {
            throw IOException("Not an answer of the App Store")
        }
        val picture = address.toHttpUrlOrNull()?.takeIf { it.isHttps && it.host.endsWith(PICTURES) } ?: return null
        return get(picture)
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        if (size.outWidth !in 1..MAX_SIZE || size.outHeight !in 1..MAX_SIZE) return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    companion object {
        const val FOLDER = "app-icons"
        const val RETRY_MS = 10 * 60_000L
        const val MISSING_MS = 30L * 24 * 3_600_000
        private const val ICON = ".jpg"
        private const val NONE = ".none"
        private const val MAX_SIZE = 512
        private const val PICTURES = ".mzstatic.com"
        private val LOOKUP = "https://itunes.apple.com/lookup".toHttpUrl()
        /** It is also the name of a file. */
        private val ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,154}")
    }
}
