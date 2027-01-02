package jp.nuits.echomuse.service

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * The volume of Echo Muse, and the music that follows it.
 *
 * The volume of Echo Muse is how loud Muse's voice, the notices and the chimes are, the same in and out of a call.
 * They play on the voice call stream, with a gain for the steps in between. Only the Echo changes it: its volume
 * keys and set_volume.
 *
 * The music stream is the music, mostly from a phone over Bluetooth. It passes four stages in series: the volume that
 * the phone last asked for, [voiceBoost] dB less, [musicPercent] during a call, and the volume of Echo Muse. Its step
 * is computed from these alone and written after every change of any of them. A step that the app did not write
 * changes the phone's volume or mutes, and the computed step is written over it at once. The phone is never told,
 * so its slider stays where it was.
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
    /** The notifications are read at up to this share of the volume of Echo Muse, in percent, in steps of [NOTICE_RATIO_STEP]. */
    const val MAX_NOTICE_RATIO = 200
    const val NOTICE_RATIO_STEP = 10
    /** The choices of the music level: its sound pressure in percent of Echo Muse's. */
    val MUSIC_LEVELS = listOf(10, 15, 20, 25, 30, 35, 40, 45, 50, 60, 70, 80, 90, 100)
    const val DEFAULT_MUSIC_LEVEL = 100
    private const val HUSH = 0.15f
    /**
     * How often the phone may send the same step again before the music stays there for [REPEAT_MS]. A slow finger on
     * its slider sends about 8 volumes for each step, so only a phone that answers every write gets this far.
     */
    const val MAX_REPEATS = 20
    /** A step sent again later than this counts anew. */
    const val REPEAT_MS = 5_000L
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

    /**
     * What is kept of the volume. [v] is the volume of Echo Muse and [p] the volume that the phone last asked for,
     * both in percent of the music's range. [silent] is whether the music was set to 0 outside the app, and [before]
     * the step that a mute left, or -1 when the phone set 0. [written] is the step that the app last wrote or read back.
     */
    internal data class Saved(
        val v: Float, val p: Float = 100f, val silent: Boolean = false, val before: Int = -1, val written: Int = -1,
        val inCall: Boolean = false,
    )

    /** Rounding alone never silences the music. */
    internal fun lowered(level: Int, percent: Int): Int =
        if (level == 0 || percent == 0) 0 else (level * percent / 100.0).roundToInt().coerceAtLeast(1)

    /** The music in dB: the volume of Echo Muse, less what the phone took from its maximum, and [boost] dB less. */
    internal fun musicDb(v: Float, p: Float, boost: Float, music: Curve) = music.dbAt(v) + music.dbAt(p) - music.db(music.max) - boost

    /** The volume of the phone at which the music is [db] loud. At most 100. */
    internal fun phoneFor(db: Float, v: Float, boost: Float, music: Curve) = music.percentOf(db - music.dbAt(v) + music.db(music.max) + boost)

    /** The music step outside a call. */
    internal fun step(saved: Saved, boost: Float, music: Curve): Int =
        if (saved.v == 0f || saved.silent) 0 else music.nearest(musicDb(saved.v, saved.p, boost, music))

    /**
     * The step to write. While [parked], it is the phone's own, as a phone that connects learns the step from the
     * Bluetooth stack.
     */
    internal fun output(saved: Saved, boost: Float, percent: Int, parked: Boolean, music: Curve): Int = when {
        parked -> if (saved.silent) 0 else (saved.p * music.max / 100f).roundToInt().coerceIn(1, music.max)
        saved.inCall -> lowered(step(saved, boost, music), percent)
        else -> step(saved, boost, music)
    }

    /**
     * Whether the step [s] that the app did not write is a volume of the phone. One step away from the written one,
     * and far from the phone's own, it is a volume key that Android handled outside the app's screen. While parked,
     * the written step is the phone's own.
     */
    internal fun fromPhone(saved: Saved, s: Int, parked: Boolean, max: Int): Boolean = when {
        s == 0 -> false
        saved.silent -> s != saved.before
        else -> parked || abs(s - saved.written) != 1 || abs(s - saved.p * max / 100f) < 1.001f
    }

    /**
     * What the step [s] that the app did not write changes. [zeroSent] is whether Android announced a volume of 0
     * for the music, which a mute does not.
     */
    internal fun foreign(saved: Saved, s: Int, zeroSent: Boolean, parked: Boolean, boost: Float, music: Curve): Saved = when {
        // A mute, or a key down from the first step, comes back at the step that it left.
        s == 0 -> saved.copy(silent = true, before = if (zeroSent && saved.written != 1) -1 else saved.written)
        fromPhone(saved, s, parked, music.max) -> saved.copy(p = 100f * s / music.max, silent = false)
        saved.silent -> saved.copy(silent = false)
        saved.v == 0f -> saved
        // A key moves the music outside a call by one step, also during one.
        else -> {
            val next = (step(saved, boost, music) + (s - saved.written).sign).coerceIn(1, music.max)
            saved.copy(p = phoneFor(music.db(next), saved.v, boost, music))
        }
    }

    /** The volume after a volume key: the next multiple of one music step. */
    internal fun keyed(v: Float, max: Int, up: Boolean): Float {
        val position = v * max / 100f
        val next = if (up) floor(position + 0.001f) + 1 else ceil(position - 0.001f) - 1
        return next.coerceIn(0f, max.toFloat()) * 100f / max
    }

    /**
     * Takes over the version that kept what the phone changed as [t] dB and the music outside a call as [m]. The
     * music stays as loud unless the phone's volume would be above 100.
     */
    internal fun migrated(v: Float, t: Float, silent: Boolean, m: Int, boost: Float, music: Curve): Saved {
        val p = if (m > 0 && v > 0f) phoneFor(music.db(m), v, boost, music) else music.percentOf(music.db(music.max) + t)
        return Saved(v, p, silent, before = -1, written = m)
    }

    /** The first volume after an upgrade from a version in which Muse was [boost] dB louder than the music at [step]. */
    internal fun upgraded(step: Int, boost: Float, music: Curve): Saved {
        if (step == 0) return Saved(0f, written = 0)
        val v = music.percentOf(music.db(step) + boost)
        return Saved(v, phoneFor(music.db(step), v, boost, music), written = step)
    }

    /** An own notification volume after an upgrade, as loud as before. */
    internal fun upgradedNotice(percent: Int, boost: Float, music: Curve): Int =
        if (percent <= 0 || boost == 0f) percent else music.percentOf(music.dbAt(percent.toFloat()) + boost).roundToInt()

    /**
     * The share of the volume of Echo Muse that an own notification volume [own] becomes, at the volume [v]. A silent
     * Echo Muse counts as [lastV], its last volume above 0, or else as 100. 0 stays 0, and none is 100.
     */
    internal fun noticeRatio(own: Int?, v: Float, lastV: Float?): Int {
        if (own == null || own < 0) return 100
        if (own == 0) return 0
        val base = if (v > 0f) v else lastV?.takeIf { it > 0f } ?: 100f
        return ((own * 100f / base / NOTICE_RATIO_STEP).roundToInt() * NOTICE_RATIO_STEP).coerceIn(NOTICE_RATIO_STEP, MAX_NOTICE_RATIO)
    }

    /** How much quieter the music is than Echo Muse at [level] percent, in dB. */
    internal fun levelDb(level: Int) = (20 * log10(100.0 / level)).toFloat()

    /** The music level nearest in dB to [db], a difference that the versions before kept. */
    internal fun levelFor(db: Float) = MUSIC_LEVELS.minBy { abs(levelDb(it) - db) }

    /** The quietest step of [voice] that reaches [target] dB, and the gain that takes away the excess. */
    internal fun voiceLevel(target: Float, voice: Curve): Pair<Int, Float> {
        val index = (voice.first..voice.max).firstOrNull { voice.db(it) >= target } ?: voice.max
        val gain = 10f.pow((target - voice.db(index)) / 20f)
        return index to if (gain.isNaN()) 1f else gain.coerceIn(0f, 1f)
    }

    private var saved: Saved? = null
    private var curves: Pair<Curve, Curve>? = null

    /** Whether the music waits at the phone's own step. Not known at the start, and then not parked. */
    private var park = MusicPark()
    private var parked = false
    private var timer: Handler? = null
    private var again: Runnable? = null
    private var retry: Runnable? = null

    /** The step that the phone sent too often. The music stays there until [retry] or another change. */
    private var held: Int? = null
    private var sent: Int? = null
    private var sentAt = 0L
    private var repeats = 0

    /** How much of its volume the music keeps during a call. 100 leaves it alone, and 0 silences it. */
    @Volatile var musicPercent = DEFAULT_PERCENT
        private set

    /** How much quieter the music is than Echo Muse, in dB. Set by [start] and [changeMusicLevel]. */
    @Volatile var voiceBoost = 0f

    /** Volume of each voice track. The steps of the voice stream alone are too coarse. */
    val voiceGain get() = matchedGain * if (hushed) HUSH else 1f

    @Volatile private var matchedGain = 1f

    /** While a notification is read: its share of the volume of Echo Muse, in percent. */
    private var readingRatio: Int? = null

    /** Makes Muse quieter while an alarm sounds. */
    @Volatile var hushed = false

    /** An iPhone call is talked here. Its card sets the voice stream itself. */
    private var phoneHere = false

    /**
     * At the start of the app, after [musicPercent]: the music level kept in [call], and then [recover]. Returns the
     * level and what [recover] returns.
     *
     * The versions before kept how many dB quieter the music was, as voice_boost. [recover] takes that in exactly, and
     * then the music moves to the nearest level as with the setting. Only then music_level replaces it, once.
     */
    @Synchronized
    fun start(ctx: Context, call: SharedPreferences): Pair<Int, Int?> {
        // The versions before allowed 0 to 20.
        val old = if (call.contains("music_level")) null else call.getInt("voice_boost", 0).coerceIn(0, 20)
        val level = old?.let { levelFor(it.toFloat()) }
            ?: call.getInt("music_level", DEFAULT_MUSIC_LEVEL).takeIf { it in MUSIC_LEVELS } ?: DEFAULT_MUSIC_LEVEL
        voiceBoost = old?.toFloat() ?: levelDb(level)
        val ratio = recover(ctx, call)
        if (old != null) changeMusicLevel(ctx, call, level)
        return level to ratio
    }

    /**
     * At the start of the app, after [voiceBoost] and [musicPercent]: takes a change while the app was away as it would
     * have then, in the call if there was one, and writes the music without a call. Then, once, turns an own
     * notification volume in [call] into a share of the volume of Echo Muse. Returns that share, or null if there was
     * nothing to turn.
     */
    @Synchronized
    fun recover(ctx: Context, call: SharedPreferences): Int? {
        val audio = audio(ctx) ?: return null
        // Taking over the last version removes it.
        val lastV = volumePrefs(ctx).getFloat("last_v", 0f)
        saved = null
        park = MusicPark()
        parked = false
        release()
        val upgrade = load(ctx, audio)
        take(ctx, audio, zeroSent = false)
        saved = state(ctx, audio).copy(inCall = false)
        write(ctx, audio)
        follow(ctx)
        if (call.contains("notice_ratio") || !call.contains("notice_volume")) return null
        val own = call.getInt("notice_volume", -1).let { if (upgrade) upgradedNotice(it, voiceBoost, musicCurve(audio)) else it }
        val ratio = noticeRatio(own, state(ctx, audio).v, lastV)
        call.edit().putInt("notice_ratio", ratio).remove("notice_volume").apply()
        return ratio
    }

    /** Also matches the voice, which Android may have changed for the call. */
    @Synchronized
    fun begin(ctx: Context) {
        if (call(ctx, true)) follow(ctx)
    }

    @Synchronized
    fun end(ctx: Context) {
        call(ctx, false)
    }

    /** A step that the app did not write is taken in, and the computed step is written over it at once. */
    @Synchronized
    fun volumeChanged(ctx: Context, zeroSent: Boolean = false) {
        val audio = audio(ctx) ?: return
        if (take(ctx, audio, zeroSent)) write(ctx, audio)
    }

    /** The volume as Muse reads it. [musicPercent] is what the music stream has now. */
    internal data class Reading(
        val percent: Int, val level: Int, val max: Int, val muted: Boolean, val lowering: Boolean, val musicPercent: Int,
    )

    /** All at once, so that a change in between cannot mix two volumes. */
    @Synchronized
    fun read(ctx: Context, audio: AudioManager): Reading {
        val now = state(ctx, audio)
        val curve = musicCurve(audio)
        val v = now.v
        val max = curve.max
        val m = step(now, voiceBoost, curve)
        val lowering = now.inCall && !parked && !now.silent && held == null && lowered(m, musicPercent) != m
        return Reading(
            v.roundToInt(), if (v == 0f) 0 else (v * max / 100f).roundToInt().coerceAtLeast(1), max, muted = v == 0f,
            lowering = lowering, musicPercent = (music(audio) * 100f / max).roundToInt(),
        )
    }

    /** Whether Echo Muse is silent. The music does not count. */
    @Synchronized
    fun muted(ctx: Context): Boolean = audio(ctx)?.let { state(ctx, it).v == 0f } ?: false

    /** Sets the volume of Echo Muse. The music follows it. */
    @Synchronized
    fun setPercent(ctx: Context, percent: Float) {
        change(ctx) { it.copy(v = percent) }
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

    /**
     * Changes how loud the music is to [level] percent of Echo Muse, and keeps it in [call] instead of the difference
     * of the versions before. The volume of Echo Muse and the phone's stay. Before [recover], it is only kept for it.
     */
    @Synchronized
    fun changeMusicLevel(ctx: Context, call: SharedPreferences, level: Int) {
        val db = levelDb(level)
        if (db != voiceBoost) {
            if (saved == null) voiceBoost = db
            else change(ctx) {
                voiceBoost = db
                it
            }
        }
        call.edit().putInt("music_level", level).remove("voice_boost").apply()
    }

    /** Changes how much of its volume the music keeps during a call. Before [recover], it is only kept for it. */
    @Synchronized
    fun changePercent(ctx: Context, percent: Int) {
        if (percent == musicPercent) return
        if (saved == null) musicPercent = percent
        else change(ctx) {
            musicPercent = percent
            it
        }
    }

    /** Whether a phone is connected for its music, or null before that is known. */
    @Synchronized
    fun linked(ctx: Context, linked: Boolean?) {
        park.follow(linked, SystemClock.elapsedRealtime())
        repark(ctx)
    }

    /** Whether the phone says that it plays. Music that starts lets the phone's steps count anew. */
    @Synchronized
    fun phonePlays(ctx: Context, plays: Boolean) {
        if (park.phone(plays)) change(ctx) { it }
        repark(ctx)
    }

    /** Whether something else plays on the music stream here. Muse's own sounds play on the voice stream. */
    @Synchronized
    fun othersPlay(ctx: Context, plays: Boolean) {
        park.local(plays, SystemClock.elapsedRealtime())
        repark(ctx)
    }

    /** On [handler], the park looks again when one of its waits is over, and a held step ends. */
    @Synchronized
    fun watch(ctx: Context, handler: Handler) {
        timer = handler
        again = Runnable { repark(ctx) }
        retry = Runnable { endHold(ctx) }
    }

    /**
     * Reads a notification at [ratio] percent of the volume of Echo Muse until [endReading], at most at 100%. Only
     * the speech: the sound before it keeps the volume of Echo Muse.
     */
    @Synchronized
    fun beginReading(ctx: Context, ratio: Int) {
        readingRatio = ratio
        follow(ctx)
    }

    /** A call may have begun by now, so that Muse must be as loud as usual again. */
    @Synchronized
    fun endReading(ctx: Context) {
        if (readingRatio == null) return
        readingRatio = null
        follow(ctx)
    }

    /**
     * Sets the voice stream and [voiceGain] to the volume of Echo Muse, or to the share of it for the notification
     * that is read, from the volume now. Also during an iPhone call, which starts at that volume. Everything else
     * uses [follow].
     */
    @Synchronized
    fun matchVoice(ctx: Context) {
        val audio = audio(ctx) ?: return
        val v = state(ctx, audio).v
        val percent = readingRatio?.let { min(100f, v * it / 100f) } ?: v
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

    /** Returns whether the call has begun or ended by this. */
    private fun call(ctx: Context, on: Boolean): Boolean {
        val audio = audio(ctx) ?: return false
        if (state(ctx, audio).inCall == on) return false
        change(ctx) { it.copy(inCall = on) }
        return true
    }

    /** Parks or unparks the music when that has changed, and looks again when the next wait is over. */
    @Synchronized
    private fun repark(ctx: Context) {
        val now = SystemClock.elapsedRealtime()
        again?.let { look ->
            timer?.removeCallbacks(look)
            park.nextMs(now)?.let { timer?.postDelayed(look, it) }
        }
        val next = park.parked(now)
        if (next != parked) change(ctx) {
            parked = next
            it
        }
    }

    /**
     * A change of the volume of Echo Muse, the difference, the percentage, the call or the park. A step that the app
     * did not write comes first, as its broadcast may still be on the way. Afterwards, the phone's steps count anew.
     */
    private inline fun change(ctx: Context, next: (Saved) -> Saved) {
        val audio = audio(ctx) ?: return
        take(ctx, audio, zeroSent = false)
        saved = next(state(ctx, audio))
        release()
        write(ctx, audio)
    }

    /** Takes in a step of the music that the app did not write. Returns false if there is none. */
    private fun take(ctx: Context, audio: AudioManager, zeroSent: Boolean): Boolean {
        val now = state(ctx, audio)
        val s = music(audio)
        if (s == now.written) return false
        val curve = musicCurve(audio)
        val phone = fromPhone(now, s, parked, curve.max)
        saved = foreign(now, s, zeroSent, parked, voiceBoost, curve)
        if (!phone) {
            release()
            return true
        }
        // The same step again soon counts. After too many, the music stays there.
        val time = SystemClock.elapsedRealtime()
        repeats = if (s == sent && time - sentAt <= REPEAT_MS) repeats + 1 else 0
        sent = s
        sentAt = time
        held = s.takeIf { repeats > MAX_REPEATS }
        if (held != null) retry?.let { timer?.postDelayed(it, REPEAT_MS) }
        // A phone that sends its volume knows it already.
        if (park.phoneVolume()) parked = park.parked(time)
        return true
    }

    /** Writes the computed step again after a while, so that the music never stays at the phone's step. */
    @Synchronized
    internal fun endHold(ctx: Context) {
        if (held != null) change(ctx) { it }
    }

    private fun release() {
        retry?.let { timer?.removeCallbacks(it) }
        held = null
        sent = null
        repeats = 0
    }

    /** Writes the computed step first, and then keeps the step that Android has, also when it refused. */
    private fun write(ctx: Context, audio: AudioManager) {
        val now = state(ctx, audio)
        set(audio, MUSIC, held ?: output(now, voiceBoost, musicPercent, parked, musicCurve(audio)))
        keep(ctx, now.copy(written = music(audio)))
    }

    private fun state(ctx: Context, audio: AudioManager): Saved {
        saved?.let { return it }
        load(ctx, audio)
        return checkNotNull(saved)
    }

    /**
     * Reads what is kept, or takes over what an older version kept. A call that it kept counts until [recover] has
     * taken in what changed meanwhile. Returns whether the version was one before the volume of Echo Muse.
     */
    private fun load(ctx: Context, audio: AudioManager): Boolean {
        val kept = volumePrefs(ctx)
        if (kept.contains("p")) {
            saved = Saved(
                kept.getFloat("v", 0f), kept.getFloat("p", 100f), kept.getBoolean("silent", false),
                kept.getInt("before", -1), kept.getInt("written", -1), kept.getBoolean("in_call", false),
            )
            return false
        }
        val call = prefs(ctx)
        val level = call.getInt("level", -1).takeIf { it >= 0 }
        val upgrade = !kept.contains("v")
        val curve = musicCurve(audio)
        val taken = if (upgrade) upgraded(level ?: music(audio), voiceBoost, curve) else migrated(
            kept.getFloat("v", 0f), kept.getFloat("t", 0f), kept.getBoolean("silent", false), kept.getInt("m", 0), voiceBoost, curve,
        )
        val next = if (level == null) taken else taken.copy(written = call.getInt("lowered", level), inCall = true)
        kept.edit().remove("t").remove("m").remove("last_v").apply()
        call.edit().clear().apply()
        keep(ctx, next)
        return upgrade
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

    private fun keep(ctx: Context, next: Saved) {
        volumePrefs(ctx).edit().putFloat("v", next.v).putFloat("p", next.p).putBoolean("silent", next.silent)
            .putInt("before", next.before).putInt("written", next.written).putBoolean("in_call", next.inCall).apply()
        saved = next
    }

    /** Also skips 0 over a muted stream, which would lose the step that Android keeps for its unmute. */
    private fun set(audio: AudioManager, stream: Int, index: Int) {
        if ((if (stream == MUSIC) music(audio) else audio.getStreamVolume(stream)) == index) return
        try {
            audio.setStreamVolume(stream, index, 0)
        } catch (e: SecurityException) {
            Log.w(TAG, "Volume change refused", e) // Do Not Disturb
        }
    }

    private fun audio(ctx: Context) = ctx.getSystemService(AudioManager::class.java)

    /** What the version before kept during a call. Only read to take it over. */
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("call_volume", Context.MODE_PRIVATE)

    private fun volumePrefs(ctx: Context) = ctx.getSharedPreferences("volume", Context.MODE_PRIVATE)
}
