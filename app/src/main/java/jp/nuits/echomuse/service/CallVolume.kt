package jp.nuits.echomuse.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Turns the music down during a call without making Muse quieter.
 *
 * On Android 11, music from a phone over Bluetooth ignores audio focus ducking, so the call lowers the music
 * stream itself. Muse's voice and the chimes play on the voice call stream, as loud as the music was before.
 * A change on the phone during the call becomes the chosen volume, unless it only undoes the lowering.
 * The approach comes from MuseRooms, see THIRD_PARTY_NOTICES.md.
 */
internal object CallVolume {
    /** What Muse's voice and the chimes play as, to have a volume apart from the music. */
    const val VOICE_USAGE = AudioAttributes.USAGE_VOICE_COMMUNICATION
    private const val VOICE = AudioManager.STREAM_VOICE_CALL
    private const val MUSIC = AudioManager.STREAM_MUSIC
    const val DEFAULT_PERCENT = 25
    private const val HUSH = 0.15f
    private const val START_MS = 5_000L
    private const val MAX_REPEATS = 3
    private const val TAG = "EchoMuse"

    /** [level] is the volume the user chose, and [lowered] the one that the music has during the call. */
    internal data class Ducked(val level: Int, val lowered: Int)

    private var ducked: Ducked? = null
    private var musicStartedAt: Long? = null

    /** The music volume at the last change during a call. */
    private var lastMusic = 0

    /** Lowerings left before giving up on a phone that keeps raising the volume. */
    private var repeats = 0

    /** How much of its volume the music keeps during a call. 100 leaves it alone, and 0 silences it. */
    @Volatile var musicPercent = DEFAULT_PERCENT

    /** How much louder than the music Muse is, in dB. Songs are usually mastered louder than speech. */
    @Volatile var voiceBoost = 0

    /** Volume of each voice track. The steps of the voice stream alone are too coarse to match the music. */
    val voiceGain get() = matchedGain * if (hushed) HUSH else 1f

    @Volatile private var matchedGain = 1f

    /** While a notification is read: its own volume, instead of the one that the user chose for everything. */
    private var readingPercent: Int? = null

    /** Makes Muse quieter while an alarm sounds. */
    @Volatile var hushed = false

    /** The music that the voice was last matched to: its level and whether it is muted. */
    private var matchedTo: Pair<Int, Boolean>? = null

    /** An iPhone call is talked here. Its card sets the voice stream itself. */
    private var phoneHere = false

    /** Rounding alone never silences the music. */
    internal fun lowered(level: Int, percent: Int): Int =
        if (level == 0 || percent == 0) 0 else (level * percent / 100.0).roundToInt().coerceAtLeast(1)

    /**
     * The volume to return to, or null to keep [current], which changed while the app was away or before its
     * broadcast arrived. A phone may answer the change with its own rounded volume, so one step is not a change.
     */
    internal fun levelAfterCall(current: Int, ducked: Ducked): Int? =
        ducked.level.takeIf { abs(current - ducked.lowered) <= 1 }

    /** What a change of the music volume during a call means. */
    internal enum class Change {
        /** Rounding by the phone, or no change. */
        NONE,
        /** A phone undid the lowering. The chosen volume stays. */
        LOWER_AGAIN,
        /** Somebody used the phone. Its volume becomes the chosen one. */
        CHOSEN,
    }

    /**
     * Whether [current] is only a phone rounding [Ducked.lowered]. One step while the music is really lowered or
     * has just started, and none otherwise, as the app then changed nothing.
     */
    internal fun rounding(current: Int, ducked: Ducked, justStarted: Boolean): Boolean =
        abs(current - ducked.lowered) <= if (justStarted || ducked.level != ducked.lowered) 1 else 0

    /**
     * A phone that starts to play sends its own volume, which undoes the lowering. So does a phone that jumps from
     * [previous] back to about the volume before the call. Any other change to [current] comes from somebody at the phone.
     */
    internal fun change(current: Int, previous: Int, ducked: Ducked, justStarted: Boolean): Change {
        val quiet = ducked.lowered + 1
        return when {
            rounding(current, ducked, justStarted) -> Change.NONE
            justStarted -> Change.LOWER_AGAIN
            abs(current - ducked.level) <= 1 && current > quiet && previous <= quiet -> Change.LOWER_AGAIN
            else -> Change.CHOSEN
        }
    }

    /** A phone that keeps raising the volume keeps it. The chosen volume stays for the voice and after the call. */
    internal fun givenUp(current: Int, ducked: Ducked) = Ducked(ducked.level, current)

    /** The music where somebody set it on the phone, as the chosen volume. */
    internal fun chosen(current: Int) = Ducked(current, current)

    /** The quietest index that reaches [target] dB, and the gain that takes away the excess. */
    internal fun voiceLevel(target: Float, indices: IntRange, db: (Int) -> Float): Pair<Int, Float> {
        val index = indices.firstOrNull { db(it) >= target } ?: indices.last
        val gain = 10f.pow((target - db(index)) / 20f)
        return index to if (gain.isNaN()) 1f else gain.coerceIn(0f, 1f)
    }

    /** Restores the music if the app stopped during a call. */
    @Synchronized
    fun recover(ctx: Context) {
        val prefs = prefs(ctx)
        val level = prefs.getInt("level", -1)
        if (level >= 0) ducked = Ducked(level, prefs.getInt("lowered", level))
        end(ctx)
    }

    @Synchronized
    fun begin(ctx: Context) {
        val audio = ctx.getSystemService(AudioManager::class.java) ?: return
        if (ducked != null || audio.isVolumeFixed) return
        repeats = MAX_REPEATS
        lower(ctx, audio, audio.getStreamVolume(MUSIC))
    }

    @Synchronized
    fun end(ctx: Context) {
        val last = ducked ?: return
        ducked = null
        prefs(ctx).edit().clear().apply()
        val audio = ctx.getSystemService(AudioManager::class.java) ?: return
        levelAfterCall(audio.getStreamVolume(MUSIC), last)?.let { set(audio, MUSIC, it) }
        // The music may keep the volume of the phone.
        followMusic(ctx)
    }

    /** The volume may change shortly before or after this. */
    @Synchronized
    fun musicStarted(ctx: Context) {
        musicStartedAt = SystemClock.elapsedRealtime()
        repeats = MAX_REPEATS
        volumeChanged(ctx)
    }

    /** Lowers music that started during a call, or takes a change on the phone as the chosen volume. */
    @Synchronized
    fun volumeChanged(ctx: Context) {
        val last = ducked ?: return followMusic(ctx)
        val audio = ctx.getSystemService(AudioManager::class.java) ?: return
        val justStarted = musicStartedAt?.let { SystemClock.elapsedRealtime() - it < START_MS } == true
        val current = audio.getStreamVolume(MUSIC)
        val previous = lastMusic
        lastMusic = current
        when (change(current, previous, last, justStarted)) {
            Change.NONE -> Unit
            Change.LOWER_AGAIN -> if (repeats == 0) keep(ctx, givenUp(current, last)) else {
                repeats--
                // Muse keeps the chosen volume.
                lower(ctx, audio, last.level, withVoice = false)
            }
            Change.CHOSEN -> {
                keep(ctx, chosen(current))
                matchVoice(ctx)
            }
        }
    }

    /** The volume as Muse sees it: [level] is the chosen one, and [music] what the music stream has now. */
    internal data class Reading(val level: Int, val max: Int, val muted: Boolean, val lowering: Boolean, val music: Int) {
        fun percent(level: Int) = (level * 100.0 / max.coerceAtLeast(1)).roundToInt()
    }

    /** All at once, so that a change in between cannot mix two volumes. */
    @Synchronized
    fun read(audio: AudioManager): Reading {
        val last = ducked
        return Reading(
            level(audio), audio.getStreamMaxVolume(MUSIC), muted(audio),
            lowering = last != null && last.level != last.lowered, music = audio.getStreamVolume(MUSIC),
        )
    }

    /** The music volume that the user chose, even while a call lowers it. */
    @Synchronized
    fun level(audio: AudioManager): Int = ducked?.level ?: audio.getStreamVolume(MUSIC)

    /** Whether the user has turned the sound off, and not only a call the music. */
    @Synchronized
    fun muted(audio: AudioManager): Boolean =
        ducked?.let { it.level == 0 } ?: (audio.isStreamMute(MUSIC) || audio.getStreamVolume(MUSIC) == 0)

    /** Sets the volume that the user hears Muse at, and the music after the call. */
    @Synchronized
    fun setLevel(ctx: Context, audio: AudioManager, level: Int) {
        if (ducked == null) {
            set(audio, MUSIC, level)
            followMusic(ctx)
        } else {
            lower(ctx, audio, level)
        }
    }

    /** A volume key during a call. Returns the new volume in percent, or null outside a call. */
    @Synchronized
    fun step(ctx: Context, up: Boolean): Int? {
        val level = ducked?.level ?: return null
        val audio = ctx.getSystemService(AudioManager::class.java) ?: return null
        val max = audio.getStreamMaxVolume(MUSIC)
        val next = (level + if (up) 1 else -1).coerceIn(0, max)
        setLevel(ctx, audio, next)
        return (next * 100.0 / max).roundToInt()
    }

    /** Gives the voice a volume of its own until [endReading]. Null leaves it alone. */
    @Synchronized
    fun beginReading(ctx: Context, percent: Int?) {
        readingPercent = percent ?: return
        matchVoice(ctx)
    }

    /** A call may have begun by now, so that Muse must be as loud as usual again. */
    @Synchronized
    fun endReading(ctx: Context) {
        if (readingPercent == null) return
        readingPercent = null
        matchVoice(ctx)
    }

    /** The volume of the device in percent, even while a call lowers the music. */
    fun percent(audio: AudioManager) = (level(audio) * 100.0 / audio.getStreamMaxVolume(MUSIC).coerceAtLeast(1)).roundToInt()

    /** How loud the music would be at [percent] of its volume. Between two steps of the stream, it is in between. */
    internal fun shareDb(percent: Int, max: Int, db: (Int) -> Float): Float {
        val level = (percent * max / 100f).coerceIn(1f, max.toFloat())
        val below = level.toInt()
        val low = db(below)
        return if (below == max) low else low + (db(below + 1) - low) * (level - below)
    }

    /** Makes the voice stream as loud as the music is without a call, plus [voiceBoost]. */
    @Synchronized
    fun matchVoice(ctx: Context) {
        val audio = ctx.getSystemService(AudioManager::class.java) ?: return
        val music = music(audio)
        matchedTo = music
        val (level, muted) = music
        val percent = readingPercent
        if (level == 0 || percent == 0 || muted) {
            matchedGain = 0f
            return
        }
        val indices = audio.getStreamMinVolume(VOICE)..audio.getStreamMaxVolume(VOICE)
        val (index, gain) = try {
            val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            val wanted = if (percent == null) audio.getStreamVolumeDb(MUSIC, level, speaker)
                else shareDb(percent, audio.getStreamMaxVolume(MUSIC)) { audio.getStreamVolumeDb(MUSIC, it, speaker) }
            voiceLevel(wanted + voiceBoost, indices) {
                audio.getStreamVolumeDb(VOICE, it, speaker)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Volume curves unavailable, matching the voice by its share of the range", e)
            val share = percent?.let { it / 100f } ?: (level / audio.getStreamMaxVolume(MUSIC).coerceAtLeast(1).toFloat())
            (share * indices.last).toInt().coerceIn(indices) to 1f
        }
        set(audio, VOICE, index)
        matchedGain = gain
    }

    /** The music as [matchVoice] follows it. During a call, only the chosen level counts. */
    private fun music(audio: AudioManager) = level(audio) to (ducked == null && audio.isStreamMute(MUSIC))

    /**
     * Matches the voice again if the music changed since the last match. A change of the voice stream alone does
     * not count, so that its own broadcast does not match again. Not while an iPhone call is talked here.
     */
    @Synchronized
    fun followMusic(ctx: Context) {
        if (phoneHere) return
        val audio = ctx.getSystemService(AudioManager::class.java) ?: return
        if (music(audio) != matchedTo) matchVoice(ctx)
    }

    /** An iPhone call is talked here from now on. Its volume is left to the call. */
    @Synchronized
    fun phoneBegins() {
        phoneHere = true
    }

    /**
     * Matches the voice after an iPhone call talked here, as the voice stream still has the call's volume.
     * Returns false if there was none.
     */
    @Synchronized
    fun phoneEnds(ctx: Context): Boolean {
        if (!phoneHere) return false
        phoneHere = false
        matchVoice(ctx)
        return true
    }

    /** Android may restore its own volume shortly after an iPhone call. Nothing while the next one is talked here. */
    @Synchronized
    fun afterPhone(ctx: Context) {
        if (!phoneHere) matchVoice(ctx)
    }

    private fun lower(ctx: Context, audio: AudioManager, level: Int, withVoice: Boolean = true) {
        val next = Ducked(level, lowered(level, musicPercent))
        // Saved before the change, so that an app that stops in between still restores the music.
        keep(ctx, next)
        if (withVoice) matchVoice(ctx)
        lastMusic = next.lowered
        set(audio, MUSIC, next.lowered)
    }

    private fun keep(ctx: Context, next: Ducked) {
        prefs(ctx).edit().putInt("level", next.level).putInt("lowered", next.lowered).apply()
        ducked = next
    }

    private fun set(audio: AudioManager, stream: Int, index: Int) {
        if (audio.getStreamVolume(stream) == index) return
        try {
            audio.setStreamVolume(stream, index, 0)
        } catch (e: SecurityException) {
            Log.w(TAG, "Volume change refused", e) // Do Not Disturb
        }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("call_volume", Context.MODE_PRIVATE)
}
