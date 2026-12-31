package jp.nuits.echomuse.service

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import jp.nuits.muse.protocol.CommandFailure
import org.json.JSONObject

// Android grants session access to enabled notification listeners. No notification callbacks are needed.
class MediaAccessService : NotificationListenerService()

internal object MediaControls {
    /** Muse reads these when it looks up the commands. It does not read device.guide by itself. */
    private const val FIRST = " On this device, use this before Spotify or other services, even if those are connected. " +
        "Use them only if the user names one, asks for a particular song, artist or playlist, or this returns no_active_media_session. "

    val descriptions = mapOf(
        "echo_muse.media.play" to "Play or resume music on the phone connected over Bluetooth, or in the active Android player. " +
            "\"Play music\" or \"音楽をかけて\" means this. It continues what was paused and cannot choose a song." +
            FIRST + CommandPermissions.HINT,
        "echo_muse.media.pause" to "Pause the music of the phone connected over Bluetooth, or of the active Android player. " +
            "Use it also when the user asks to stop the music." + FIRST + CommandPermissions.HINT,
        "echo_muse.media.next" to "Skip to the next track on the phone connected over Bluetooth, or in the active Android player." +
            FIRST + CommandPermissions.HINT,
        "echo_muse.media.previous" to "Go back to the previous track on the phone connected over Bluetooth, or in the active " +
            "Android player. Many players return to the start of the current track first." + FIRST + CommandPermissions.HINT,
        "echo_muse.media.now_playing" to "Get playback state, track title and artist from the phone connected over Bluetooth, " +
            "or from the active Android player, when available." + FIRST + CommandPermissions.HINT,
    )

    fun hasAccess(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java)
            ?.isNotificationListenerAccessGranted(ComponentName(context, MediaAccessService::class.java)) == true

    /** Whether a command goes to the phone rather than to an app on this device. Both are PlaybackState constants. */
    internal fun prefersPhone(phone: Int?, app: Int?): Boolean =
        BluetoothMusic.isConnected(phone) && (phone == PlaybackState.STATE_PLAYING || app != PlaybackState.STATE_PLAYING)

    /** The phone needs no notification access, so that is only required for an app that plays on this device. */
    fun execute(context: Context, name: String): JSONObject {
        val phone = BluetoothMusic.phone()
        val app = if (hasAccess(context)) activeApp(context, phone) else null
        if (phone != null && prefersPhone(phone.playbackState?.state, app?.playbackState?.state)) {
            return control(phone, name, isPhone = true)
        }
        if (app != null) return control(app, name, isPhone = false)
        // Muse tries these commands before other music services, so settings only open when there is an app to control.
        if (!hasAccess(context) && context.getSystemService(AudioManager::class.java)?.isMusicActive == true) {
            throw CommandPermissions.missingAccess()
        }
        throw CommandFailure("no_active_media_session", "No phone is connected over Bluetooth and no player is active")
    }

    private fun activeApp(context: Context, phone: MediaController?): MediaController? {
        val manager = context.getSystemService(MediaSessionManager::class.java)
            ?: throw CommandFailure("unavailable", "media service unavailable")
        return try {
            manager.getActiveSessions(ComponentName(context, MediaAccessService::class.java))
                .firstOrNull { it.sessionToken != phone?.sessionToken }
        } catch (_: SecurityException) {
            null // Access was taken away in the meantime.
        }
    }

    private fun control(controller: MediaController, name: String, isPhone: Boolean): JSONObject {
        val state = controller.playbackState
        val payload = JSONObject().put("package", controller.packageName)
        if (isPhone) payload.put("source", "bluetooth_phone")
        if (name == "echo_muse.media.now_playing") {
            val metadata = controller.metadata
            val status = when (state?.state) {
                PlaybackState.STATE_PLAYING -> "playing"
                PlaybackState.STATE_PAUSED -> "paused"
                PlaybackState.STATE_STOPPED -> "stopped"
                PlaybackState.STATE_BUFFERING -> "buffering"
                PlaybackState.STATE_ERROR -> "error"
                else -> "unknown"
            }
            if (isPhone && !BluetoothMusic.isLinked) {
                return payload.put("state", status)
                    .put("note", "The phone is not connected to this device for its music, so there is no current track here.")
            }
            if (isPhone && !BluetoothMusic.isHere) {
                if (!NowPlaying.isPlaying(state?.state)) {
                    return payload.put("state", status)
                        .put("note", "The phone has not played through this device, so there is no current track.")
                }
                payload.put("note", "The phone plays this on its own speaker or elsewhere, not through this device.")
            }
            return payload.put("state", status)
                .put("title", metadata?.getString(MediaMetadata.METADATA_KEY_TITLE))
                .put("artist", metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST))
        }
        if (state == null) throw CommandFailure("unavailable", "playback state unavailable")
        // A phone can report an old state or too few actions, so it gets every command, as from the buttons on the screen.
        if (!isPhone && ((name == "echo_muse.media.play" && state.state == PlaybackState.STATE_PLAYING) ||
            (name == "echo_muse.media.pause" && state.state == PlaybackState.STATE_PAUSED))
        ) return payload.put("result", "already in requested state")
        val action = when (name) {
            "echo_muse.media.play" -> PlaybackState.ACTION_PLAY
            "echo_muse.media.pause" -> PlaybackState.ACTION_PAUSE
            "echo_muse.media.next" -> PlaybackState.ACTION_SKIP_TO_NEXT
            "echo_muse.media.previous" -> PlaybackState.ACTION_SKIP_TO_PREVIOUS
            else -> throw CommandFailure("unsupported", "unknown media command")
        }
        if (!isPhone && state.actions and action == 0L) throw CommandFailure("unsupported", "player does not support $name")
        val controls = controller.transportControls
        when (action) {
            PlaybackState.ACTION_PLAY -> controls.play()
            PlaybackState.ACTION_PAUSE -> controls.pause()
            PlaybackState.ACTION_SKIP_TO_NEXT -> controls.skipToNext()
            PlaybackState.ACTION_SKIP_TO_PREVIOUS -> controls.skipToPrevious()
        }
        return payload.put("result", "sent")
    }
}
