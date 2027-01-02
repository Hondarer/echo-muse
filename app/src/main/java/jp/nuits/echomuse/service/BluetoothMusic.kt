package jp.nuits.echomuse.service

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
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
import java.util.Locale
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
    /** Null when the phone does not send the position or the length. */
    val progress: TrackProgress? = null,
) {
    companion object {
        /** How long a paused track stays, so that it can be resumed from the screen. */
        const val PAUSED_MS = 2 * 60_000L

        /** Also true for the short states on the way to the music. */
        fun isPlaying(state: Int?): Boolean = when (state) {
            PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING,
            PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_REWINDING,
            PlaybackState.STATE_SKIPPING_TO_NEXT, PlaybackState.STATE_SKIPPING_TO_PREVIOUS -> true
            else -> false
        }

        /** Null when there is nothing to show. [state] is one of the PlaybackState constants. */
        fun of(title: String?, artist: String?, album: String?, state: Int?): NowPlaying? {
            if (title.isNullOrBlank()) return null
            val playing = isPlaying(state)
            if (!playing && state != PlaybackState.STATE_PAUSED) return null
            return NowPlaying(title.trim(), (artist?.ifBlank { null } ?: album).orEmpty().trim(), playing)
        }
    }
}

/** Where in the track the phone was at [updatedAt], in the time of SystemClock.elapsedRealtime. */
data class TrackProgress(val positionMs: Long, val lengthMs: Long, val updatedAt: Long, val speed: Float) {
    /** Phones report the position only now and then, so the time since then is added. */
    fun at(now: Long): Long = (positionMs + ((now - updatedAt) * speed).toLong()).coerceIn(0, lengthMs)

    companion object {
        fun of(lengthMs: Long?, positionMs: Long?, updatedAt: Long?, speed: Float?): TrackProgress? {
            if (lengthMs == null || positionMs == null || updatedAt == null || speed == null) return null
            // Live programs have no length, and a phone that does not know the position sends a negative number.
            if (lengthMs < 1000 || positionMs < 0) return null
            return TrackProgress(positionMs, lengthMs, updatedAt, speed)
        }

        fun text(ms: Long): String {
            val seconds = ms / 1000
            return if (seconds < 3600) String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
            else String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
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
 * Whether the music sounds here. A connected phone also reports what it plays on its own speaker or elsewhere, but then
 * it sends no sound. Nothing sounds during a pause, so a pause keeps the answer of the music before it.
 */
internal class SoundPlace {
    var here = false
        private set

    /** Since when the sound says something else than [here]. */
    private var changedAt: Long? = null
    private var playingSince: Long? = null

    /** [sound] is whether this device plays music at this moment. Returns whether the music sounds here. */
    fun update(playing: Boolean, sound: Boolean, now: Long): Boolean {
        playingSince = if (playing) playingSince ?: now else null
        if (!playing || sound == here) {
            changedAt = null
            return here
        }
        val since = changedAt ?: now.also { changedAt = it }
        if (now - since >= if (sound) START_MS else END_MS) {
            here = sound
            changedAt = null
        }
        return here
    }

    /** When to look again while the phone plays. */
    fun nextMs(now: Long): Long =
        if (changedAt != null || now - (playingSince ?: now) < END_MS) STEP_MS else CALM_MS

    /** Another phone, or the same one later, starts over. */
    fun forget() {
        here = false
        changedAt = null
        playingSince = null
    }

    companion object {
        /** The Bluetooth app plays a short silence of its own when a phone starts to play. */
        const val START_MS = 1_000L

        /** Sound can pause between tracks, and it can end shortly before the phone reports a pause. */
        const val END_MS = 3_000L
        const val STEP_MS = 250L
        const val CALM_MS = 1_000L
    }
}

/** Whether the phone is connected for its music. It can also be here for its calls alone, and still tell what it plays. */
internal class MusicLink {
    enum class State { ON, BREAK, OFF }

    private var known: Boolean? = null
    private var lostAt: Long? = null

    /** [music] is null without a phone, and before that is known. */
    fun follow(music: Boolean?) {
        // Once it is known, null means that the phone has gone.
        if (music != null || known != null) known = music ?: false
    }

    /** [player] is whether the phone answers as a player. A device that never tells more than that goes by it alone. */
    fun state(player: Boolean, now: Long): State {
        if (player && known != false) {
            lostAt = null
            return State.ON
        }
        val since = lostAt ?: now.also { lostAt = it }
        return if (now - since < BREAK_MS) State.BREAK else State.OFF
    }

    companion object {
        /** A connection that comes back this soon does not make the card flicker. */
        const val BREAK_MS = 2_000L
    }
}

/**
 * Whether the music waits at the phone's own step. The Bluetooth stack tells a phone that connects the current step,
 * and its slider must not take the lowered one. So the music waits while no phone is connected for music and nothing
 * plays on the music stream here, and until a phone that has just connected has learned it.
 */
internal class MusicPark {
    /** Null before it is known, and then not parked. A phone that is there at the start knows its step already. */
    private var linked: Boolean? = null
    private var connectedAt: Long? = null
    private var phonePlays = false
    private var local = false
    private var localEndedAt: Long? = null

    fun follow(linked: Boolean?, now: Long) {
        connectedAt = if (linked == true && this.linked == false && !phonePlays) now else connectedAt.takeIf { linked == true }
        this.linked = linked
    }

    /** Music from the phone ends the wait at once. Returns whether the phone has just started to play. */
    fun phone(plays: Boolean): Boolean {
        val started = plays && !phonePlays
        phonePlays = plays
        if (plays) connectedAt = null
        return started
    }

    /** Whether something else plays on the music stream here. */
    fun local(plays: Boolean, now: Long) {
        if (local && !plays) localEndedAt = now
        local = plays
    }

    /** The connected phone has sent a volume, so it knows its own. Returns whether that ends a wait. */
    fun phoneVolume(): Boolean {
        if (linked != true || connectedAt == null) return false
        connectedAt = null
        return true
    }

    fun parked(now: Long): Boolean = when {
        local || localEndedAt?.let { now - it < LOCAL_MS } == true -> false
        linked == false -> true
        else -> connectedAt?.let { now - it < SETTLE_MS } == true
    }

    /** How long until [parked] can change by time alone, or null. */
    fun nextMs(now: Long): Long? =
        listOfNotNull(connectedAt?.plus(SETTLE_MS), localEndedAt?.plus(LOCAL_MS)).map { it - now }.filter { it > 0 }.minOrNull()

    companion object {
        /** How long a phone that connects takes to learn the step. */
        const val SETTLE_MS = 3_000L

        /** Other sounds can follow each other with a gap. */
        const val LOCAL_MS = 2_000L
    }
}

/**
 * Music that a phone plays through this device over Bluetooth. The Bluetooth app of LineageOS publishes the
 * phone's player as a media browser service, so no notification access is needed to show and control it.
 * Everything here runs on the main thread, except [phone], [isHere], [isLinked] and the flows.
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

    private val place = SoundPlace()
    private val link = MusicLink()

    /** Whether the phone is connected for its music, or null before that is known. */
    private val _linked = MutableStateFlow<Boolean?>(null)
    val linked: StateFlow<Boolean?> = _linked

    /** Whether the phone says that it plays, before it is known where that sounds. */
    private val _phonePlays = MutableStateFlow(false)
    val phonePlays: StateFlow<Boolean> = _phonePlays

    /** Whether the phone is connected for its music. Safe on any thread. */
    val isLinked get() = _linked.value == true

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

    /**
     * Whether the phone plays through this device, or did before the pause. False for a phone that is paused when it
     * connects, because its last track can be very old. Safe on any thread.
     */
    @Volatile var isHere = false
        private set

    /** Whether the phone is connected for its music, or null without a phone. */
    fun follow(music: Boolean?) {
        main.post {
            link.follow(music)
            publish()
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
    private val coverExpire = Runnable { publish() }
    private val listen = Runnable { publish() }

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
        val state = controller?.playbackState
        main.removeCallbacks(listen)
        _phonePlays.value = NowPlaying.isPlaying(state?.state)
        val linkState = link.state(isConnected(state?.state), SystemClock.elapsedRealtime())
        if (linkState == MusicLink.State.BREAK) {
            main.postDelayed(listen, MusicLink.BREAK_MS)
            return
        }
        if (_linked.value != (linkState == MusicLink.State.ON)) {
            _linked.value = linkState == MusicLink.State.ON
            Log.i(TAG, "the phone is ${if (isLinked) "connected" else "not connected"} for its music")
        }
        findPlace(state?.state)
        val track = NowPlaying.of(
            metadata?.getString(MediaMetadata.METADATA_KEY_TITLE),
            metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST),
            metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM),
            state?.state,
        )
            ?.takeIf { isHere }
            ?.let { withCover(it, metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)) }
            ?.copy(progress = TrackProgress.of(
                metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION), state?.position, state?.lastPositionUpdateTime, state?.playbackSpeed,
            ))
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

    private fun findPlace(state: Int?) {
        if (!isLinked) place.forget()
        val playing = isLinked && NowPlaying.isPlaying(state)
        // The sound of the phone is music for Android. Muse's voice and the sounds of this app are not.
        val sound = playing && context?.getSystemService(AudioManager::class.java)?.isMusicActive == true
        val now = SystemClock.elapsedRealtime()
        val here = place.update(playing, sound, now)
        if (here != isHere) Log.i(TAG, "the music plays ${if (here) "here" else "elsewhere or not at all"}")
        isHere = here
        if (playing) main.postDelayed(listen, place.nextMs(now))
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
