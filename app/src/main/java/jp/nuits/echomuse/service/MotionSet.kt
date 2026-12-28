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
 * A standby clip that Muse made. [asleep] and [scene] are what the device asked for. It does not look at the picture
 * to find out. [scene] is a key of [MotionScenes].
 */
data class Motion(val file: File, val addedMs: Long, val asleep: Boolean = false, val scene: String = "") {
    companion object {
        /**
         * The clip to show after [current]. Null stands for the official one, in which the avatar is awake.
         * While [asleep], only sleeping clips take turns. Until there is one, the others go on.
         */
        fun next(clips: List<Motion>, current: Motion?, asleep: Boolean): Motion? {
            val sleeping = clips.filter { it.asleep }
            val choices = if (asleep && sleeping.isNotEmpty()) sleeping else listOf(null) + (clips - sleeping.toSet())
            return (choices - current).ifEmpty { choices }.random()
        }
    }
}

/**
 * The standby clips of one avatar, and what has been asked of Muse.
 * Two clips are made at first. After that one is added each day, and from [MAX] on it replaces the oldest.
 * One in [SLEEP_EVERY] shows the avatar asleep.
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
) {
    /**
     * Identifies the look of the avatar. The [clip] hash alone changes with the background color,
     * and the [revision] alone may change without a new look, so one of them has to match.
     */
    data class Look(val clip: String, val revision: String) {
        fun matches(other: Look) = clip == other.clip || revision.isNotEmpty() && revision == other.revision
    }

    data class Request(val id: String, val sentMs: Long, val rejections: Int = 0, val asleep: Boolean = false, val scene: String = "")

    /** Whether Muse has not delivered in time. A clock that was set back counts, too. */
    fun overdue(nowMs: Long) = pending != null && nowMs !in pending.sentMs..pending.sentMs + LIMIT_MS

    fun due(nowMs: Long, zone: ZoneId): Boolean {
        if (pending != null) return false
        // After a failure, wait. The upper bound keeps a clock that was wrong from blocking this for long.
        if (retryAtMs - nowMs in 1..MAX_WAIT_MS) return false
        if (clips.size < INITIAL) return true
        return day(clips.maxOf { it.addedMs }, zone) < day(nowMs, zone)
    }

    /** The second clip is the first one asleep, so that there is one early on. */
    val sleepIsNext get() = clips.isNotEmpty() && clips.takeLast(SLEEP_EVERY - 1).none { it.asleep }

    fun requested(id: String, nowMs: Long, scene: String = "") =
        copy(pending = Request(id, nowMs, asleep = sleepIsNext, scene = scene))

    /** The usage limit of Muse may be reached, so each failure doubles the wait, up to a day. */
    fun failed(nowMs: Long) = copy(
        pending = null,
        failures = failures + 1,
        retryAtMs = nowMs + (HOUR_MS shl failures.coerceIn(0, 5)).coerceAtMost(MAX_WAIT_MS),
    )

    /** Muse may correct a clip once. */
    fun rejected(nowMs: Long) = when {
        pending == null -> this
        pending.rejections == 0 -> copy(pending = pending.copy(rejections = 1))
        else -> failed(nowMs)
    }

    /** Clips on another background are made anew. The chat stays, so that Muse still knows what it made. */
    fun withBackground(black: Boolean) = if (black == this.black) this else MotionSet(owner, look, thread, black)

    fun accepted(motion: Motion) = copy(
        clips = (clips + motion).sortedBy { it.addedMs }.takeLast(MAX),
        pending = null, failures = 0, retryAtMs = 0L,
    )

    fun save(dir: File) {
        val list = JSONArray()
        for (clip in clips) {
            list.put(JSONObject().put("file", clip.file.name).put("added", clip.addedMs).put("asleep", clip.asleep).put("scene", clip.scene))
        }
        val data = JSONObject().put("owner", owner).put("avatar", look.clip).put("revision", look.revision).put("thread", thread).put("black", black).put("clips", list)
            .put("failures", failures).put("retry_at", retryAtMs)
        pending?.let {
            data.put("pending", JSONObject().put("id", it.id).put("sent", it.sentMs)
                .put("rejections", it.rejections).put("asleep", it.asleep).put("scene", it.scene))
        }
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
        const val INITIAL = 2
        const val MAX = 20
        const val SLEEP_EVERY = 4
        private const val HOUR_MS = 3_600_000L
        private const val LIMIT_MS = 45 * 60_000L
        private const val MAX_WAIT_MS = 24 * HOUR_MS
        private const val FILE = "motions.json"
        private val clipName = Regex("motion-[a-f0-9-]{36}\\.mp4")

        fun newFile(dir: File, id: String) = File(dir, "motion-$id.mp4")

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
                val list = data.getJSONArray("clips")
                val clips = (0 until list.length()).map { list.getJSONObject(it) }.mapNotNull { row ->
                    val file = row.getString("file").takeIf(clipName::matches)?.let { File(dir, it) }
                    if (file?.isFile != true) null
                    // Clips from before this was saved show the avatar awake.
                    else Motion(file, row.getLong("added"), row.optBoolean("asleep", false), row.optString("scene"))
                }
                val pending = data.optJSONObject("pending")?.let {
                    Request(it.getString("id"), it.getLong("sent"), it.getInt("rejections"), it.optBoolean("asleep", false), it.optString("scene"))
                }
                MotionSet(owner, Look(data.getString("avatar"), data.optString("revision")), data.getString("thread"), black, clips, pending, data.getInt("failures"), data.getLong("retry_at"))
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
