package jp.nuits.echomuse.service

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executors

/**
 * The current track. [detail] is the artist, or the album when the phone names no artist. [awaitingCover] keeps the
 * place of the cover for a moment when the track changes, because the cover arrives after the title.
 */
data class NowPlaying(
    val title: String,
    val detail: String,
    val playing: Boolean,
    val cover: Bitmap? = null,
    val awaitingCover: Boolean = false,
) {
    companion object {
        /** How long a paused track stays, so that it can be resumed from the screen. */
        const val PAUSED_MS = 2 * 60_000L

        /** Null when there is nothing to show. [state] is one of the PlaybackState constants. */
        fun of(title: String?, artist: String?, album: String?, state: Int?): NowPlaying? {
            if (title.isNullOrBlank()) return null
            val playing = when (state) {
                PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING,
                PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_REWINDING,
                PlaybackState.STATE_SKIPPING_TO_NEXT, PlaybackState.STATE_SKIPPING_TO_PREVIOUS -> true
                PlaybackState.STATE_PAUSED -> false
                else -> return null
            }
            return NowPlaying(title.trim(), (artist?.ifBlank { null } ?: album).orEmpty().trim(), playing)
        }
    }
}

/** Which cover belongs to the current track. Covers arrive after the title, and some tracks have none. */
internal class CoverSlot<T : Any> {
    var cover: T? = null
        private set
    private var track: Any? = null
    private var address: String? = null
    private var due = 0L

    /** Takes over the current [track] and the [address] of its cover, and returns true when the cover has to be loaded. */
    fun follow(track: Any, address: String?, now: Long): Boolean {
        if (this.track != track) {
            due = if (cover != null || now < due) now + WAIT_MS else 0
            this.track = track
            // Tracks of one album can share a cover, so it stays while its address does.
            if (address != this.address) {
                this.address = null
                cover = null
            }
        }
        if (address == null || address == this.address) return false
        this.address = address
        return true
    }

    /** Returns false for a cover that arrives after the track has changed. */
    fun loaded(address: String, image: T?): Boolean {
        if (address != this.address) return false
        cover = image
        return true
    }

    /** How much longer the empty place stays, so that the title does not jump at every change of track. */
    fun waitMs(now: Long): Long = if (cover == null) (due - now).coerceAtLeast(0) else 0

    fun clear() {
        cover = null
        track = null
        address = null
        due = 0
    }

    companion object {
        const val WAIT_MS = 5_000L
    }
}

/**
 * Music that a phone plays through this device over Bluetooth. The Bluetooth app of LineageOS publishes the
 * phone's player as a media browser service, so no notification access is needed to show and control it.
 * Everything here runs on the main thread, except [phone].
 */
@SuppressLint("StaticFieldLeak") // Holds the application context only.
internal object BluetoothMusic {
    private const val TAG = "BluetoothMusic"
    private const val RETRY_MIN_MS = 2_000L
    private const val RETRY_MAX_MS = 60_000L
    private const val COVER_MAX_PIXELS = 400
    private const val COVERS = "com.android.bluetooth.avrcpcontroller.AvrcpCoverArtProvider"
    private val SERVICE = ComponentName(
        "com.android.bluetooth", "com.android.bluetooth.avrcpcontroller.BluetoothMediaBrowserService",
    )

    private val _state = MutableStateFlow<NowPlaying?>(null)
    val state: StateFlow<NowPlaying?> = _state

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var context: Context? = null
    private var browser: MediaBrowser? = null
    @Volatile private var controller: MediaController? = null
    private var retryMs = RETRY_MIN_MS
    private var pausedAt: Long? = null

    private val coverLoader by lazy { Executors.newSingleThreadExecutor() }
    private val slot = CoverSlot<Bitmap>()

    fun start(ctx: Context) {
        val app = ctx.applicationContext
        main.post {
            if (context != null) return@post
            context = app
            connect()
        }
    }

    /** The player of the connected phone, or null without a phone. Safe on any thread. */
    fun phone(): MediaController? = controller?.takeIf { isConnected(it.playbackState?.state) }

    /** The Bluetooth app reports an error state while no phone is connected. */
    internal fun isConnected(state: Int?): Boolean = state != null && state != PlaybackState.STATE_ERROR

    fun togglePlay() {
        val controls = controller?.transportControls ?: return
        if (_state.value?.playing == true) controls.pause() else controls.play()
    }

    fun next() {
        controller?.transportControls?.skipToNext()
    }

    fun previous() {
        controller?.transportControls?.skipToPrevious()
    }

    private val retry = Runnable { connect() }
    private val expire = Runnable { publish() }
    private val coverExpire = Runnable { publish() }

    private val connection = object : MediaBrowser.ConnectionCallback() {
        override fun onConnected() {
            val token = browser?.sessionToken ?: return
            controller = MediaController(context ?: return, token).also { it.registerCallback(changes, main) }
            retryMs = RETRY_MIN_MS
            publish()
        }

        override fun onConnectionSuspended() = reconnectLater()
        override fun onConnectionFailed() = reconnectLater()
    }

    private val changes = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = publish()
        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()
        override fun onSessionDestroyed() = reconnectLater()
    }

    private fun connect() {
        if (browser != null) return
        val next = MediaBrowser(context ?: return, SERVICE, connection, null)
        browser = next
        try {
            next.connect()
        } catch (e: RuntimeException) {
            Log.w(TAG, "cannot use the Bluetooth media service: ${e.javaClass.simpleName}")
            reconnectLater()
        }
    }

    /** The service is missing while Bluetooth is off or restarts. */
    private fun reconnectLater() {
        controller?.unregisterCallback(changes)
        controller = null
        browser?.let { old -> runCatching { old.disconnect() } }
        browser = null
        publish()
        main.removeCallbacks(retry)
        main.postDelayed(retry, retryMs)
        retryMs = (retryMs * 2).coerceAtMost(RETRY_MAX_MS)
    }

    private fun publish() {
        val metadata = controller?.metadata
        val track = NowPlaying.of(
            metadata?.getString(MediaMetadata.METADATA_KEY_TITLE),
            metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST),
            metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM),
            controller?.playbackState?.state,
        )
            ?.let { withCover(it, metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)) }
        main.removeCallbacks(expire)
        if (track == null) slot.clear()
        if (track == null || track.playing) {
            pausedAt = null
            _state.value = track
            return
        }
        val now = SystemClock.elapsedRealtime()
        val left = (pausedAt ?: now.also { pausedAt = it }) + NowPlaying.PAUSED_MS - now
        _state.value = track.takeIf { left > 0 }
        if (left > 0) main.postDelayed(expire, left)
    }

    /**
     * The Bluetooth app names a cover only after it has received it. That needs the overlay in
     * docs/bluetooth-cover-art.md; without it there is never a cover and the card shows the text alone.
     */
    private fun withCover(track: NowPlaying, address: String?): NowPlaying {
        val now = SystemClock.elapsedRealtime()
        if (slot.follow(track.title to track.detail, address, now)) load(address.orEmpty())
        val wait = slot.waitMs(now)
        main.removeCallbacks(coverExpire)
        if (wait > 0) main.postDelayed(coverExpire, wait)
        return track.copy(cover = slot.cover, awaitingCover = wait > 0)
    }

    private fun load(address: String) {
        val uri = Uri.parse(address)
        val resolver = context?.contentResolver ?: return
        if (uri.scheme != "content" || uri.authority != COVERS) return
        coverLoader.execute {
            val image = try {
                resolver.openInputStream(uri)?.use(BitmapFactory::decodeStream)?.let(::shrink)
            } catch (e: Exception) {
                Log.w(TAG, "cannot read the cover: ${e.javaClass.simpleName}")
                null
            }
            main.post { if (slot.loaded(address, image)) publish() }
        }
    }

    private fun shrink(image: Bitmap): Bitmap {
        val scale = COVER_MAX_PIXELS / maxOf(image.width, image.height).toFloat()
        if (scale >= 1) return image
        val width = (image.width * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(image, width, (image.height * scale).toInt().coerceAtLeast(1), true)
    }
}
