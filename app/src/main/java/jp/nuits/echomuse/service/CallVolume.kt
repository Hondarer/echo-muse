package jp.nuits.echomuse.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.util.Log
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The volume of Echo Muse, and the music that follows it.
 *
 * The volume of Echo Muse is how loud Muse's voice, the notices and the chimes are, the same in and out of a call.
 * They play on the voice call stream, with a gain for the steps in between. Only the Echo changes it: its volume
 * keys and set_volume. The music stream is the music, mostly from a phone over Bluetooth. It is [voiceBoost] dB
 * quieter, plus what the phone changed, and lower still during a call. A phone changes only the music, and is never
 * told about the changes here.
 *
 * On Android 11, music from a phone over Bluetooth ignores audio focus ducking, so a call lowers the music stream
 * itself. The approach comes from MuseRooms, see THIRD_PARTY_NOTICES.md.
 */
internal object CallVolume {
    /** What Muse's voice and the chimes play as, to have a volume apart from the music. */
    const val VOICE_USAGE = AudioAttributes.USAGE_VOICE_COMMUNICATION
    private const val VOICE = AudioManager.STREAM_VOICE_CALL
    private const val MUSIC = AudioManager.STREAM_MUSIC
    const val DEFAULT_PERCENT = 25
    private const val HUSH = 0.15f
    private const val MAX_REPEATS = 3
    /** The volume of Echo Muse that a key raises from after an upgrade with silent music. */
    private const val FIRST_LOUD = 30f
    private const val TAG = "EchoMuse"

    /** The volume of a stream in dB at each step from [first] to [max]. */
    internal class Curve(val first: Int, private val db: List<Float>) {
        val max = first + db.size - 1

        fun db(step: Int) = db[step.coerceIn(first, max) - first]

        /** Whether the steps get louder. Two steps may be the same. */
        val increasing get() = db(max) > db(first) && (first until max).all { db(it + 1) >= db(it) }

        /** How loud [percent] of the range is: step percent * max / 100, and in dB in between two steps. */
        fun dbAt(percent: Float): Float {
            val exact = percent * max / 100f
            // Float noise must not move a step to just below it.
            val near = exact.roundToInt()
            val position = (if (abs(exact - near) < 0.001f) near.toFloat() else exact).coerceIn(first.toFloat(), max.toFloat())
            val below = position.toInt()
            return if (below == max) db(max) else db(below) + (db(below + 1) - db(below)) * (position - below)
        }

        /** The percent at which [dbAt] gives [target]. At least the first step, and at most 100. */
        fun percentOf(target: Float): Float {
            if (target >= db(max)) return 100f
            val below = (first until max).lastOrNull { db(it) <= target } ?: first
            val position = below + ((target - db(below)) / (db(below + 1) - db(below))).coerceAtLeast(0f)
            return position * 100f / max
        }

        /** The step nearest to [target] dB. */
        fun nearest(target: Float) = (first..max).minBy { abs(db(it) - target) }

        companion object {
            /** 50 dB over the range, for a device that does not tell its curve. */
            fun even(first: Int, max: Int) = Curve(first, (first..max).map { -50f * (max - it) / max })
        }
    }

    /** [level] is the music outside the call, and [lowered] what it has during the call. */
    internal data class Ducked(val level: Int, val lowered: Int)

    /**
     * What is kept of the volume. [v] is the volume of Echo Muse in percent, and [lastV] the last one above 0.
     * [t] is what the phone changed in dB, and [silent] whether the music was set to 0 outside the app.
     * [m] is the music step outside a call.
     */
    internal data class Saved(val v: Float, val lastV: Float, val t: Float, val silent: Boolean, val m: Int)

    /** Rounding alone never silences the music. */
    internal fun lowered(level: Int, percent: Int): Int =
        if (level == 0 || percent == 0) 0 else (level * percent / 100.0).roundToInt().coerceAtLeast(1)

    /** The music step for [saved]: [boost] dB below the volume of Echo Muse, plus what the phone changed. */
    internal fun target(saved: Saved, boost: Int, music: Curve): Int =
        if (saved.v == 0f || saved.silent) 0 else music.nearest(music.dbAt(saved.v) - boost + saved.t)

    /** The volume of Echo Muse set to [v], and the music that follows it. */
    internal fun withVolume(saved: Saved, v: Float, boost: Int, music: Curve): Saved =
        saved.copy(v = v, lastV = if (v > 0f) v else saved.lastV).let { it.copy(m = target(it, boost, music)) }

    /** The phone set the music to [step]. It stays there, and the volume of Echo Muse too. */
    internal fun fromPhone(saved: Saved, step: Int, boost: Int, music: Curve): Saved {
        if (step == 0) return saved.copy(silent = true, m = 0)
        val v = if (saved.v > 0f) saved.v else saved.lastV
        return saved.copy(silent = false, t = music.db(step) - (music.dbAt(v) - boost), m = step)
    }

    /** Whether [step] during a call is only the phone rounding the lowered music. */
    internal fun rounding(step: Int, ducked: Ducked): Boolean =
        ducked.level != ducked.lowered && abs(step - ducked.lowered) <= 1 && !(step == 0 && ducked.lowered > 0)

    /** The volume after a volume key: the next multiple of one music step. */
    internal fun keyed(v: Float, max: Int, up: Boolean): Float {
        val position = v * max / 100f
        val next = if (up) floor(position + 0.001f) + 1 else ceil(position - 0.001f) - 1
        return next.coerceIn(0f, max.toFloat()) * 100f / max
    }

    /** The first volume after an upgrade, in which Muse was [boost] dB louder than the music at [step]. */
    internal fun upgraded(step: Int, boost: Int, music: Curve): Saved {
        if (step == 0) return Saved(0f, FIRST_LOUD, 0f, silent = false, m = 0)
        val v = music.percentOf(music.db(step) + boost)
        return Saved(v, v, music.db(step) - (music.dbAt(v) - boost), silent = false, m = step)
    }

    /** An own notification volume after an upgrade, as loud as before. */
    internal fun upgradedNotice(percent: Int, boost: Int, music: Curve): Int =
        if (percent <= 0 || boost == 0) percent else music.percentOf(music.dbAt(percent.toFloat()) + boost).roundToInt()

    /** The quietest step of [voice] that reaches [target] dB, and the gain that takes away the excess. */
    internal fun voiceLevel(target: Float, voice: Curve): Pair<Int, Float> {
        val index = (voice.first..voice.max).firstOrNull { voice.db(it) >= target } ?: voice.max
        val gain = 10f.pow((target - voice.db(index)) / 20f)
        return index to if (gain.isNaN()) 1f else gain.coerceIn(0f, 1f)
    }

    private var saved: Saved? = null
    private var ducked: Ducked? = null

    /** The music step read back after the app's own last change. Only another step comes from the phone. */
    private var seen = -1

    /** The step that the phone last sent during this call, and how often it sent it again since. */
    private var sent: Int? = null
    private var repeats = 0

    private var curves: Pair<Curve, Curve>? = null

    /** How much of its volume the music keeps during a call. 100 leaves it alone, and 0 silences it. */
    @Volatile var musicPercent = DEFAULT_PERCENT

    /** How much quieter the music is than Echo Muse, in dB. Set at the start, and then by [changeBoost]. */
    @Volatile var voiceBoost = 0

    /** Volume of each voice track. The steps of the voice stream alone are too coarse. */
    val voiceGain get() = matchedGain * if (hushed) HUSH else 1f

    @Volatile private var matchedGain = 1f

    /** While a notification is read: its own volume, on the scale of the volume of Echo Muse. */
    private var readingPercent: Int? = null

    /** Makes Muse quieter while an alarm sounds. */
    @Volatile var hushed = false

    /** An iPhone call is talked here. Its card sets the voice stream itself. */
    private var phoneHere = false

    /**
     * At the start of the app, after [voiceBoost]: restores the music if the app stopped during a call, and takes
     * a change while it was away as the phone's. Returns [noticeVolume], converted after an upgrade.
     */
    @Synchronized
    fun recover(ctx: Context, noticeVolume: Int?): Int? {
        val audio = audio(ctx) ?: return noticeVolume
        val prefs = prefs(ctx)
        val level = prefs.getInt("level", -1)
        ducked = if (level >= 0) Ducked(level, prefs.getInt("lowered", level)) else null
        saved = null
        val upgrade = load(ctx, audio)
        if (ducked != null) end(ctx) else volumeChanged(ctx)
        follow(ctx)
        return if (upgrade && noticeVolume != null) upgradedNotice(noticeVolume, voiceBoost, musicCurve(audio)) else noticeVolume
    }

    @Synchronized
    fun begin(ctx: Context) {
        val audio = audio(ctx) ?: return
        if (ducked != null || audio.isVolumeFixed) return
        var now = state(ctx, audio)
        val step = music(audio)
        if (step != seen) now = keep(ctx, fromPhone(now, step, voiceBoost, musicCurve(audio)))
        sent = null
        repeats = 0
        lower(ctx, audio, now.m)
        follow(ctx)
    }

    /** The music returns to its volume outside the call, or to where the phone set it meanwhile. */
    @Synchronized
    fun end(ctx: Context) {
        val last = ducked ?: return
        val audio = audio(ctx) ?: return
        var now = state(ctx, audio)
        val step = music(audio)
        if (step != seen && !rounding(step, last)) now = keep(ctx, fromPhone(now, step, voiceBoost, musicCurve(audio)))
        setMusic(audio, now.m)
        ducked = null
        prefs(ctx).edit().clear().apply()
    }

    /** The volume may change shortly before or after this. */
    @Synchronized
    fun musicStarted(ctx: Context) {
        sent = null
        repeats = 0
        volumeChanged(ctx)
    }

    /** A step of the music that the app did not set comes from the phone. In a call, the music is lowered again. */
    @Synchronized
    fun volumeChanged(ctx: Context) {
        val audio = audio(ctx) ?: return
        val now = state(ctx, audio)
        val step = music(audio)
        if (step == seen) return
        val last = ducked
        if (last == null) {
            keep(ctx, fromPhone(now, step, voiceBoost, musicCurve(audio)))
            seen = step
            return
        }
        if (rounding(step, last)) return
        repeats = if (step == sent) repeats + 1 else 0
        sent = step
        val next = keep(ctx, fromPhone(now, step, voiceBoost, musicCurve(audio)))
        if (repeats <= MAX_REPEATS) return lower(ctx, audio, next.m)
        // A phone that keeps sending it keeps it until the call ends.
        duck(ctx, Ducked(next.m, step))
        seen = step
    }

    /** The volume as Muse reads it. [musicPercent] is what the music stream has now. */
    internal data class Reading(
        val percent: Int, val level: Int, val max: Int, val muted: Boolean, val lowering: Boolean, val musicPercent: Int,
    )

    /** All at once, so that a change in between cannot mix two volumes. */
    @Synchronized
    fun read(ctx: Context, audio: AudioManager): Reading {
        val v = state(ctx, audio).v
        val max = musicCurve(audio).max
        val last = ducked
        return Reading(
            v.roundToInt(), if (v == 0f) 0 else (v * max / 100f).roundToInt().coerceAtLeast(1), max, muted = v == 0f,
            lowering = last != null && last.level != last.lowered, musicPercent = (music(audio) * 100f / max).roundToInt(),
        )
    }

    /** The volume of Echo Muse in percent. */
    @Synchronized
    fun percent(ctx: Context): Int = audio(ctx)?.let { state(ctx, it).v.roundToInt() } ?: 0

    /** Whether Echo Muse is silent. The music does not count. */
    @Synchronized
    fun muted(ctx: Context): Boolean = audio(ctx)?.let { state(ctx, it).v == 0f } ?: false

    /** Sets the volume of Echo Muse. The music follows it. */
    @Synchronized
    fun setPercent(ctx: Context, percent: Float) {
        val audio = audio(ctx) ?: return
        // A change on the phone just before counts, although its broadcast may still be on the way.
        volumeChanged(ctx)
        val next = keep(ctx, withVolume(state(ctx, audio), percent, voiceBoost, musicCurve(audio)))
        applyMusic(ctx, audio, next.m)
        follow(ctx)
    }

    /** A volume key. Returns the volume of Echo Muse in percent afterwards. */
    @Synchronized
    fun step(ctx: Context, up: Boolean): Int? {
        val audio = audio(ctx) ?: return null
        val v = state(ctx, audio).v
        val next = keyed(v, musicCurve(audio).max, up)
        // At either end, nothing changes.
        if (next != v) setPercent(ctx, next)
        return next.roundToInt()
    }

    /** Changes how much quieter the music is. The volume of Echo Muse and the phone's change stay. */
    @Synchronized
    fun changeBoost(ctx: Context, db: Int) {
        if (db == voiceBoost) return
        volumeChanged(ctx)
        voiceBoost = db
        val audio = audio(ctx) ?: return
        val now = state(ctx, audio)
        applyMusic(ctx, audio, keep(ctx, now.copy(m = target(now, db, musicCurve(audio)))).m)
    }

    /** Gives the voice the volume of a notification until [endReading]. Null keeps the volume of Echo Muse. */
    @Synchronized
    fun beginReading(ctx: Context, percent: Int?) {
        readingPercent = percent ?: return
        follow(ctx)
    }

    /** A call may have begun by now, so that Muse must be as loud as usual again. */
    @Synchronized
    fun endReading(ctx: Context) {
        if (readingPercent == null) return
        readingPercent = null
        follow(ctx)
    }

    /**
     * Sets the voice stream and [voiceGain] to the volume of Echo Muse, or of the notification that is read.
     * Also during an iPhone call, which starts at that volume. Everything else uses [follow].
     */
    @Synchronized
    fun matchVoice(ctx: Context) {
        val audio = audio(ctx) ?: return
        val v = state(ctx, audio).v
        val percent = readingPercent?.toFloat() ?: v
        if (v == 0f || percent == 0f) {
            matchedGain = 0f
            return
        }
        val (music, voice) = curves(audio)
        val (index, gain) = voiceLevel(music.dbAt(percent), voice)
        set(audio, VOICE, index)
        matchedGain = gain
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

    /** Matches the voice, but not while an iPhone call is talked here: that one has a volume of its own. */
    @Synchronized
    fun follow(ctx: Context) {
        if (!phoneHere) matchVoice(ctx)
    }

    private fun state(ctx: Context, audio: AudioManager): Saved {
        saved?.let { return it }
        load(ctx, audio)
        return checkNotNull(saved)
    }

    /** Reads what is kept, or makes it from the music after an upgrade. Returns whether it did. */
    private fun load(ctx: Context, audio: AudioManager): Boolean {
        val kept = volumePrefs(ctx)
        val upgrade = !kept.contains("v")
        if (upgrade) keep(ctx, upgraded(ducked?.level ?: music(audio), voiceBoost, musicCurve(audio)))
        else saved = Saved(
            kept.getFloat("v", 0f), kept.getFloat("last_v", FIRST_LOUD), kept.getFloat("t", 0f),
            kept.getBoolean("silent", false), kept.getInt("m", 0),
        )
        seen = ducked?.lowered ?: checkNotNull(saved).m
        sent = null
        repeats = 0
        return upgrade
    }

    private fun applyMusic(ctx: Context, audio: AudioManager, m: Int) =
        if (ducked != null) lower(ctx, audio, m) else setMusic(audio, m)

    /** Saved before the change, so that an app that stops in between still restores the music. */
    private fun lower(ctx: Context, audio: AudioManager, m: Int) {
        val next = Ducked(m, lowered(m, musicPercent))
        duck(ctx, next)
        setMusic(audio, next.lowered)
    }

    /** Also when Android refuses the change, the step read back is the app's own. */
    private fun setMusic(audio: AudioManager, step: Int) {
        set(audio, MUSIC, step)
        seen = music(audio)
    }

    /** The music step. A muted stream has none. */
    private fun music(audio: AudioManager) = if (audio.isStreamMute(MUSIC)) 0 else audio.getStreamVolume(MUSIC)

    private fun musicCurve(audio: AudioManager) = curves(audio).first

    /** The curves of the music and the voice stream. Read once, as they do not change. */
    private fun curves(audio: AudioManager): Pair<Curve, Curve> = curves ?: run {
        val musicMax = audio.getStreamMaxVolume(MUSIC).coerceAtLeast(1)
        val voiceFirst = audio.getStreamMinVolume(VOICE).coerceAtLeast(1)
        val voiceMax = audio.getStreamMaxVolume(VOICE).coerceAtLeast(voiceFirst)
        val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        fun curve(stream: Int, first: Int, max: Int) = Curve(first, (first..max).map { audio.getStreamVolumeDb(stream, it, speaker) })
        val read = try {
            (curve(MUSIC, 1, musicMax) to curve(VOICE, voiceFirst, voiceMax)).takeIf { it.first.increasing && it.second.increasing }
        } catch (e: RuntimeException) {
            null
        }
        read ?: (Curve.even(1, musicMax) to Curve.even(voiceFirst, voiceMax)).also { Log.w(TAG, "Volume curves unavailable, using even ones") }
    }.also { curves = it }

    private fun keep(ctx: Context, next: Saved): Saved {
        volumePrefs(ctx).edit().putFloat("v", next.v).putFloat("last_v", next.lastV).putFloat("t", next.t)
            .putBoolean("silent", next.silent).putInt("m", next.m).apply()
        saved = next
        return next
    }

    private fun duck(ctx: Context, next: Ducked) {
        prefs(ctx).edit().putInt("level", next.level).putInt("lowered", next.lowered).apply()
        ducked = next
    }

    private fun set(audio: AudioManager, stream: Int, index: Int) {
        if ((if (stream == MUSIC) music(audio) else audio.getStreamVolume(stream)) == index) return
        try {
            audio.setStreamVolume(stream, index, 0)
        } catch (e: SecurityException) {
            Log.w(TAG, "Volume change refused", e) // Do Not Disturb
        }
    }

    private fun audio(ctx: Context) = ctx.getSystemService(AudioManager::class.java)

    /** Only during a call. [end] clears it. */
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("call_volume", Context.MODE_PRIVATE)

    private fun volumePrefs(ctx: Context) = ctx.getSharedPreferences("volume", Context.MODE_PRIVATE)
}
