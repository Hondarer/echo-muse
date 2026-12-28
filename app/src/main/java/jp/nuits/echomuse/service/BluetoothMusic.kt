package jp.nuits.echomuse.service

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The current track. [detail] is the artist, or the album when the phone names no artist. */
data class NowPlaying(val title: String, val detail: String, val playing: Boolean) {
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

/**
 * Music that a phone plays through this device over Bluetooth. The Bluetooth app of LineageOS publishes the
 * phone's player as a media browser service, so no notification access is needed to show and control it.
 * Everything here runs on the main thread.
 */
@SuppressLint("StaticFieldLeak") // Holds the application context only.
internal object BluetoothMusic {
    private const val TAG = "BluetoothMusic"
    private const val RETRY_MIN_MS = 2_000L
    private const val RETRY_MAX_MS = 60_000L
    private val SERVICE = ComponentName(
        "com.android.bluetooth", "com.android.bluetooth.avrcpcontroller.BluetoothMediaBrowserService",
    )

    private val _state = MutableStateFlow<NowPlaying?>(null)
    val state: StateFlow<NowPlaying?> = _state

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var context: Context? = null
    private var browser: MediaBrowser? = null
    private var controller: MediaController? = null
    private var retryMs = RETRY_MIN_MS
    private var pausedAt: Long? = null

    fun start(ctx: Context) {
        val app = ctx.applicationContext
        main.post {
            if (context != null) return@post
            context = app
            connect()
        }
    }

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
        main.removeCallbacks(expire)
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
}
