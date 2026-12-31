package jp.nuits.echomuse.service

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * A clip of the avatar that Muse made. [kind] and [scene] are what the device asked for. It does not look at the picture
 * to find out. [scene] is a key of [MotionScenes].
 */
data class Motion(val file: File, val addedMs: Long, val kind: Kind = Kind.AWAKE, val scene: String = "") {
    enum class Kind {
        AWAKE, ASLEEP, MUSIC,
        /** The avatar takes a photo, or films, while the camera of the device does. See [CameraAct]. */
        PHOTO, VIDEO;

        val camera get() = this == PHOTO || this == VIDEO
    }

    companion object {
        /**
         * Music comes before sleep. While a [paused] track is still on the screen, the avatar waits, awake.
         * Until there is a clip of the kind that fits, the usual ones go on.
         */
        fun wanted(clips: List<Motion>, playing: Boolean, paused: Boolean, rested: Boolean): Kind {
            val kind = if (playing) Kind.MUSIC else if (rested && !paused) Kind.ASLEEP else Kind.AWAKE
            return if (clips.any { it.kind == kind }) kind else Kind.AWAKE
        }

        /** The clip of [kind] to show after [current]. Null stands for the official one, which counts as awake. */
        fun next(clips: List<Motion>, current: Motion?, kind: Kind): Motion? {
            val fitting = clips.filter { it.kind == kind }
            val choices = if (kind == Kind.AWAKE) listOf(null) + fitting else fitting
            return (choices - current).ifEmpty { choices }.random()
        }
    }
}

/**
 * The standby clips of one avatar, and what has been asked of Muse.
 * Three clips are made at first, one of each [Motion.Kind]. After that one is added each day, and from [MAX] on it replaces the oldest.
 * One in [CYCLE] shows the avatar asleep, and one in [CYCLE] shows it listening to music.
 * The two clips for the camera are apart from these: each is made once and stays as long as the look does.
 */
internal data class MotionSet(
    val owner: String,
    /** Clips of an earlier look are not used. */
    val look: Look,
    /** The side chat for the requests. Muse sees the earlier ones there, so it can choose something new. */
    val thread: String,
    /** The background that Muse is asked for: black, or white. */
    val black: Boolean = false,
    val clips: List<Motion> = emptyList(),
    val pending: Request? = null,
    val failures: Int = 0,
    val retryAtMs: Long = 0L,
    /** At most one clip of each kind for the camera. */
    val shots: List<Motion> = emptyList(),
    /** How often Muse was asked for a kind for the camera in vain. */
    val tries: Map<Motion.Kind, Int> = emptyMap(),
    /** Requests that took too long. Muse may still be at work on them, so their clips are welcome. */
    val late: List<Request> = emptyList(),
    /** Clips for the camera that the user wants to have made anew. The present ones stay until then. */
    val remakes: Set<Motion.Kind> = emptySet(),
) {
    /**
     * Identifies the look of the avatar. The [clip] hash alone changes with the background color,
     * and the [revision] alone may change without a new look, so one of them has to match.
     */
    data class Look(val clip: String, val revision: String) {
        fun matches(other: Look) = clip == other.clip || revision.isNotEmpty() && revision == other.revision
    }

    data class Request(val id: String, val sentMs: Long, val rejections: Int = 0, val kind: Motion.Kind = Motion.Kind.AWAKE, val scene: String = "")

    /** Whether Muse has not delivered in time. A clock that was set back counts, too. */
    fun overdue(nowMs: Long) = pending != null && nowMs !in pending.sentMs..pending.sentMs + if (pending.kind.camera) CAMERA_LIMIT_MS else LIMIT_MS

    /** [camera]: whether the clips for the camera are of use. */
    fun due(nowMs: Long, zone: ZoneId, camera: Boolean = false): Boolean {
        if (pending != null) return false
        // After a failure, wait. The upper bound keeps a clock that was wrong from blocking this for long.
        if (retryAtMs - nowMs in 1..MAX_WAIT_MS) return false
        if (clips.size < INITIAL || camera && missingShot != null) return true
        return day(clips.maxOf { it.addedMs }, zone) < day(nowMs, zone)
    }

    private val missingShot: Motion.Kind? get() = Motion.Kind.entries.firstOrNull { kind ->
        kind.camera && (kind in remakes || shots.none { it.kind == kind && it.scene == SHOT_VERSION }) && (tries[kind] ?: 0) < MAX_TRIES
    }

    /** The clips for the camera come right after the first ones for the standby screen. */
    fun nextKind(camera: Boolean): Motion.Kind = missingShot?.takeIf { camera && (clips.size >= INITIAL || it in remakes) } ?: nextKind

    /** The user asks, so earlier failures do not count. */
    fun remake(kind: Motion.Kind) = copy(remakes = remakes + kind, tries = tries - kind, failures = 0, retryAtMs = 0L)

    /** The first [INITIAL] clips are one of each kind. */
    val nextKind: Motion.Kind get() {
        val last = clips.takeLast(CYCLE - 1).map { it.kind }
        return when {
            last.isEmpty() -> Motion.Kind.AWAKE
            Motion.Kind.ASLEEP !in last -> Motion.Kind.ASLEEP
            Motion.Kind.MUSIC !in last -> Motion.Kind.MUSIC
            else -> Motion.Kind.AWAKE
        }
    }

    fun requested(id: String, nowMs: Long, scene: String = "", kind: Motion.Kind = nextKind) =
        copy(pending = Request(id, nowMs, kind = kind, scene = scene))

    /** The request with this [id] whose clip is still of use. */
    fun request(id: String): Request? = pending?.takeIf { it.id == id }
        ?: late.find { it.id == id && shots.none { shot -> shot.kind == it.kind && shot.addedMs >= it.sentMs } }

    /** Gives up waiting for Muse, but still takes the clip if it comes. */
    fun missed(nowMs: Long) = failed(nowMs, inVain = true).copy(late = (late + listOfNotNull(pending)).takeLast(MAX_LATE))

    /** The usage limit of Muse may be reached, so each failure doubles the wait, up to a day. */
    fun failed(nowMs: Long, inVain: Boolean = false): MotionSet {
        // Without an end, a kind that Muse cannot make would use up the allowance and hold up the standby clips.
        val tries = pending?.kind?.takeIf { inVain && it.camera }?.let { tries + (it to (tries[it] ?: 0) + 1) } ?: tries
        return copy(
            pending = null,
            tries = tries,
            remakes = remakes.filter { (tries[it] ?: 0) < MAX_TRIES }.toSet(),
            failures = failures + 1,
            retryAtMs = nowMs + (HOUR_MS shl failures.coerceIn(0, 5)).coerceAtMost(MAX_WAIT_MS),
        )
    }

    /** Muse may correct a clip once. */
    fun rejected(nowMs: Long, id: String? = pending?.id) = when {
        id != pending?.id -> copy(late = late.mapNotNull {
            if (it.id != id) it else if (it.rejections == 0) it.copy(rejections = 1) else null
        })
        pending == null -> this
        pending.rejections == 0 -> copy(pending = pending.copy(rejections = 1))
        else -> failed(nowMs, inVain = true)
    }

    /** Clips on another background are made anew. The chat stays, so that Muse still knows what it made. */
    fun withBackground(black: Boolean) = if (black == this.black) this else MotionSet(owner, look, thread, black)

    /** A late clip leaves the open request alone, unless both are the same one for the camera. */
    fun accepted(motion: Motion, id: String? = pending?.id) = copy(
        clips = if (motion.kind.camera) clips else (clips + motion).sortedBy { it.addedMs }.takeLast(MAX),
        shots = if (motion.kind.camera) shots.filter { it.kind != motion.kind } + motion else shots,
        tries = tries - motion.kind,
        remakes = remakes - motion.kind,
        pending = pending?.takeIf { it.id != id && !(motion.kind.camera && it.kind == motion.kind) },
        late = late.filter { it.id != id },
        failures = 0, retryAtMs = 0L,
    )

    fun save(dir: File) {
        fun list(clips: List<Motion>) = JSONArray().apply {
            for (clip in clips) put(JSONObject().put("file", clip.file.name).put("added", clip.addedMs).put("kind", clip.kind.name).put("scene", clip.scene))
        }
        val data = JSONObject().put("owner", owner).put("avatar", look.clip).put("revision", look.revision).put("thread", thread).put("black", black).put("clips", list(clips))
            .put("shots", list(shots)).put("tries", JSONObject(tries.mapKeys { it.key.name }))
            .put("failures", failures).put("retry_at", retryAtMs)
        fun row(it: Request) = JSONObject().put("id", it.id).put("sent", it.sentMs)
            .put("rejections", it.rejections).put("kind", it.kind.name).put("scene", it.scene)
        pending?.let { data.put("pending", row(it)) }
        data.put("remakes", JSONArray(remakes.map { it.name }))
        data.put("late", JSONArray().apply { late.forEach { put(row(it)) } })
        dir.mkdirs()
        val temp = File.createTempFile("motions-", ".tmp", dir)
        try {
            temp.outputStream().use {
                it.write(data.toString().encodeToByteArray())
                it.fd.sync()
            }
            Files.move(temp.toPath(), File(dir, FILE).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    companion object {
        const val INITIAL = 3
        const val MAX = 40
        const val CYCLE = 4
        const val MAX_TRIES = 3
        /** Saved with the clips for the camera. Raise it with their directions, and they are made anew. The old ones play until then. */
        const val SHOT_VERSION = "2"
        private const val HOUR_MS = 3_600_000L
        private const val LIMIT_MS = 45 * 60_000L
        /** On 31 December 2026, Muse was still at work on the first one after 10 minutes. These have no hurry. */
        private const val CAMERA_LIMIT_MS = 3 * HOUR_MS
        private const val MAX_LATE = 5
        private const val MAX_WAIT_MS = 24 * HOUR_MS
        private const val FILE = "motions.json"
        private val clipName = Regex("motion-[a-f0-9-]{36}\\.mp4")

        fun newFile(dir: File, id: String) = File(dir, "motion-$id.mp4")

        /** Before there was music, only sleep was saved, and before that nothing. */
        private fun kind(row: JSONObject) = Motion.Kind.entries.find { it.name == row.optString("kind") }
            ?: if (row.optBoolean("asleep", false)) Motion.Kind.ASLEEP else Motion.Kind.AWAKE

        private fun day(ms: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

        /** Null if nothing usable is saved for this owner and avatar. Clips on the other background are left out. */
        fun load(dir: File, owner: String, look: Look, black: Boolean): MotionSet? =
            load(dir, owner)?.takeIf { it.look.matches(look) }?.copy(look = look)?.withBackground(black)

        private fun load(dir: File, owner: String): MotionSet? = try {
            val data = JSONObject(File(dir, FILE).readText())
            if (data.getString("owner") != owner) null
            else {
                // Clips from before the choice are on white.
                val black = data.optBoolean("black", false)
                fun clips(list: JSONArray?) = (0 until (list?.length() ?: 0)).map { list!!.getJSONObject(it) }.mapNotNull { row ->
                    val file = row.getString("file").takeIf(clipName::matches)?.let { File(dir, it) }
                    if (file?.isFile != true) null
                    else Motion(file, row.getLong("added"), kind(row), row.optString("scene"))
                }
                val tries = data.optJSONObject("tries")?.let { all ->
                    Motion.Kind.entries.filter { all.has(it.name) }.associateWith { all.getInt(it.name) }
                }.orEmpty()
                fun request(it: JSONObject) = Request(it.getString("id"), it.getLong("sent"), it.getInt("rejections"), kind(it), it.optString("scene"))
                val pending = data.optJSONObject("pending")?.let(::request)
                val late = data.optJSONArray("late")?.let { rows -> (0 until rows.length()).map { request(rows.getJSONObject(it)) } }.orEmpty()
                val remakes = data.optJSONArray("remakes")?.let { names ->
                    Motion.Kind.entries.filter { kind -> kind.camera && (0 until names.length()).any { names.getString(it) == kind.name } }.toSet()
                }.orEmpty()
                MotionSet(owner, Look(data.getString("avatar"), data.optString("revision")), data.getString("thread"), black,
                    clips(data.getJSONArray("clips")), pending, data.getInt("failures"), data.getLong("retry_at"), clips(data.optJSONArray("shots")), tries, late, remakes)
            }
        } catch (_: Exception) {
            null
        }

        /** Removes clips that are no longer in [keep], and files left over from an interrupted transfer. */
        fun clean(dir: File, keep: List<Motion>) {
            val names = keep.map { it.file.name }.toSet() + FILE
            dir.listFiles()?.filter { it.name !in names }?.forEach { it.delete() }
        }
    }
}
