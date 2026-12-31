package jp.nuits.echomuse.service

import android.util.Log
import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.LinkSession
import jp.nuits.muse.protocol.Parameter
import jp.nuits.muse.protocol.sendChat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.UUID

/**
 * Asks Muse for new standby clips of the avatar in the background, and keeps those that fit.
 * It also asks for the clips that go with the camera and with calls of the iPhone, once for each look.
 * Muse delivers a clip with [COMMAND]. Everything is off until the user turns it on, since it uses Muse's allowance.
 */
internal class StandbyMotions(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<EchoMuseUiState>,
    private val session: (String) -> LinkSession?,
    private val matchesOwner: (String) -> Boolean,
    private val parentDir: () -> File?,
    /** Null while the app is not ready. */
    private val scenes: () -> MotionScenes?,
    /** The text for Muse with the request ID, for a black or a white background, and for one kind of clip. [again]: it was asked for before in vain. [anew]: it replaces a clip. [flaw]: what was wrong with a clip that Muse should correct. */
    private val message: (id: String, black: Boolean, kind: Motion.Kind, scene: MotionScenes.Scene, again: Boolean, anew: Boolean, flaw: String?) -> String,
    /** Asks whether Muse can make clips again. */
    private val question: (id: String) -> String,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private var set: MotionSet? = null
    private var knownClip: File? = null
    private var knownAvatar = ""
    /** The request that came from adb. Its clip is shown as soon as it arrives. */
    private var orderedId: String? = null

    private fun dir() = parentDir()?.let { File(it, "motions") }

    fun start() {
        scope.launch {
            while (true) {
                check()
                delay(CHECK_MS)
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        state.update { it.copy(motionsEnabled = enabled) }
        if (enabled) change { it.resumed() } else refresh()
    }

    /** Applies a new background color at once. */
    fun refresh() {
        scope.launch { check() }
    }

    /** Asks for a new clip of a special kind as soon as no other request is open. */
    fun remake(kind: Motion.Kind) = change { if (it.pending?.kind == kind) it else it.remake(kind) }

    /** Deletes the clip of a special kind. */
    fun remove(kind: Motion.Kind) = change { it.remove(kind) }

    private fun change(edit: (MotionSet) -> MotionSet) {
        scope.launch {
            try {
                mutex.withLock {
                    withContext(Dispatchers.IO) {
                        val dir = dir() ?: return@withContext
                        val current = open(state.value, dir) ?: return@withContext
                        store(dir, edit(current))
                    }
                }
            } catch (e: IOException) {
                Log.w(TAG, "The change of the clips was not saved: ${e.javaClass.simpleName}")
            }
            check()
        }
    }

    private suspend fun check() = try {
        mutex.withLock { withContext(Dispatchers.IO) { update() } }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Standby clips were not updated: ${e.javaClass.simpleName}")
    }

    private suspend fun update() {
        val st = state.value
        val dir = dir() ?: return
        if (st.initialized && !st.isPaired && !st.needsPairingRepair) {
            // The clips belong to the avatar of the pairing that was removed.
            if (dir.exists()) dir.deleteRecursively()
            set = null
            publish()
            return
        }
        if (!st.motionsEnabled) {
            // Also while this is off, a new background color deletes the clips.
            if (dir.exists()) open(st, dir)
            return publish()
        }
        var current = open(st, dir) ?: return
        publish()
        if (!st.linkConnected || st.callPhase != CallPhase.IDLE) return
        if (current.overdue(now())) {
            CallDiagnostics.record(COMMAND, "not_delivered")
            current = store(dir, current.missed(now()))
        }
        if (!current.due(now(), ZoneId.systemDefault(), useful(st))) return askWhetherReady(st, dir, current)
        if (dir.usableSpace < MIN_FREE_BYTES) {
            CallDiagnostics.record(COMMAND, "storage_low")
            return
        }
        val link = session(st.pairedOwnerKey) ?: return
        val kind = current.nextKind(useful(st))
        val scene = scene(kind, current, null) ?: return
        if (!ask(link, dir, current, kind, scene, UUID.randomUUID().toString())) store(dir, current.failed(now()))
    }

    private suspend fun askWhetherReady(st: EchoMuseUiState, dir: File, current: MotionSet) {
        if (!current.questionDue(now())) return
        val link = session(st.pairedOwnerKey) ?: return
        val id = UUID.randomUUID().toString()
        // Saved first, so that nothing can ask twice on one day.
        store(dir, current.asked(id, now()))
        try {
            link.sendChat(question(id), sessionId = current.thread)
            CallDiagnostics.record(COMMAND, "limit_asked")
        } catch (_: TimeoutCancellationException) {
            CallDiagnostics.record(COMMAND, "not_sent")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CallDiagnostics.record(COMMAND, "not_sent")
        }
    }

    private fun useful(st: EchoMuseUiState) =
        Motion.Kind.entries.filter { it.camera && st.cameraEnabled || it.phone && st.phoneReach != null }.toSet()

    /** The special clips of a kind all show the same, so there is nothing to roll. Null while the app is not ready. */
    private fun scene(kind: Motion.Kind, current: MotionSet, custom: MotionScenes.Scene?): MotionScenes.Scene? {
        if (kind.special) return MotionScenes.Scene(MotionSet.version(kind), "")
        val ideas = scenes() ?: return null
        return custom?.let { ideas.complete(kind, it) } ?: ideas.roll(kind, current.clips.map { it.scene }.toSet())
    }

    /** Returns false if the request could not be sent. */
    private suspend fun ask(
        link: LinkSession, dir: File, current: MotionSet, kind: Motion.Kind, scene: MotionScenes.Scene, id: String,
    ): Boolean {
        // Saved first, so that a restart cannot ask twice.
        store(dir, current.requested(id, now(), scene.key, kind))
        return try {
            link.sendChat(message(id, current.black, kind, scene, (current.tries[kind] ?: 0) > 0 || kind.special && current.late.any { it.kind == kind }, current.shots.any { it.kind == kind } || kind in current.remakes, current.flaws[kind]?.takeIf { kind !in current.remakes }), sessionId = current.thread)
            CallDiagnostics.record(COMMAND, "requested")
            true
        } catch (_: TimeoutCancellationException) {
            // Muse may have it, so the request stays open.
            CallDiagnostics.record(COMMAND, "not_sent")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CallDiagnostics.record(COMMAND, "not_sent")
            false
        }
    }

    /**
     * Asks for a clip right now, for tests with adb. Without a [scene] the device rolls one. [replace] gives up a
     * request that Muse is still working on. Returns null when it was sent, or else the reason why not.
     */
    suspend fun order(kind: Motion.Kind, scene: MotionScenes.Scene?, replace: Boolean): String? = mutex.withLock {
        withContext(Dispatchers.IO) {
            val st = state.value
            if (!st.motionsEnabled) return@withContext "turn on new standby clips in the settings first"
            if (!st.linkConnected) return@withContext "Muse is not connected"
            if (st.callPhase != CallPhase.IDLE) return@withContext "a call is running"
            val dir = dir() ?: return@withContext "the app is not ready"
            val current = open(st, dir) ?: return@withContext "the avatar is not loaded yet"
            if (current.pending != null && !current.overdue(now()) && !replace) {
                return@withContext "Muse is still making a clip, wait for it or add --ez replace true"
            }
            if (dir.usableSpace < MIN_FREE_BYTES) return@withContext "storage is low"
            val link = session(st.pairedOwnerKey) ?: return@withContext "Muse is not connected"
            val rolled = scene(kind, current, scene) ?: return@withContext "the app is not ready"
            val id = UUID.randomUUID().toString()
            orderedId = id
            if (ask(link, dir, current, kind, rolled, id)) null
            else {
                store(dir, current)
                "the request could not be sent"
            }
        }
    }

    /** The clips of the present avatar. Null while its official clip is missing. */
    private fun open(st: EchoMuseUiState, dir: File): MotionSet? {
        val clip = st.avatarAssets.idleClip?.takeIf { it.isFile } ?: return null
        if (st.avatarAssets.ownerKey != st.pairedOwnerKey) return null
        if (clip != knownClip) {
            knownAvatar = MessageDigest.getInstance("SHA-256").digest(clip.readBytes()).joinToString("") { "%02x".format(it) }
            knownClip = clip
        }
        val look = MotionSet.Look(knownAvatar, st.avatarAssets.revision)
        set?.takeIf { it.owner == st.pairedOwnerKey && it.look == look && it.black == st.avatarBlack }?.let { return it }
        val opened = MotionSet.load(dir, st.pairedOwnerKey, look, st.avatarBlack)
            ?: MotionSet.restart(dir, st.pairedOwnerKey, look, UUID.randomUUID().toString(), st.avatarBlack)
        return store(dir, opened)
    }

    private fun store(dir: File, next: MotionSet): MotionSet {
        next.save(dir)
        set = next
        publish()
        MotionSet.clean(dir, next.clips + next.shots)
        return next
    }

    private fun publish() = state.update {
        val set = set?.takeIf { set -> it.motionsEnabled && set.owner == it.pairedOwnerKey && set.black == it.avatarBlack }
        val clips = set?.clips.orEmpty()
        val shots = set?.shots.orEmpty()
        val making = set?.pending?.kind?.takeIf { kind -> kind.special }
        val waiting = set?.remakes.orEmpty() - setOfNotNull(making)
        val removed = set?.removed.orEmpty()
        val pause = set?.takeIf { set -> set.pausedUntilMs > now() }?.let { set -> MotionPause(set.pausedUntilMs, set.limited) }
        if (it.standbyMotions == clips && it.specialMotions == shots && it.specialMaking == making && it.specialWaiting == waiting && it.specialRemoved == removed && it.motionPause == pause) it
        else it.copy(standbyMotions = clips, specialMotions = shots, specialMaking = making, specialWaiting = waiting, specialRemoved = removed, motionPause = pause)
    }

    fun command(session: LinkSession, owner: String) = Command(
        name = COMMAND,
        description = "Deliver a standby clip that this device asked for in its side chat. Call it only for such a request, " +
            "once the video is saved on this VM. The device checks the clip and reports what to correct. " +
            "If you cannot make the video, for example because of a usage limit, call it once with problem instead of path.",
        required = mapOf(
            "request_id" to Parameter(JsonType.STRING, "The ID from the request."),
        ),
        optional = mapOf(
            "path" to Parameter(JsonType.STRING, "Path of the MP4 file on the VM, e.g. workspace/standby.mp4"),
            "problem" to Parameter(JsonType.STRING, "Why there is no video: limit for a usage limit, or else failed. The device then stops asking for a while. If the request asks whether you can make videos and you can: none."),
            "until" to Parameter(JsonType.STRING, "With limit, if you know it: when you can make videos again, e.g. 2027-01-07T18:30:00+09:00"),
        ),
        timeoutMs = 420_000,
    ) { args ->
        try {
            val id = args.getString("request_id")
            val problem = args.optString("problem")
            if (problem.isNotEmpty() && args.optString("path").isEmpty()) giveUp(owner, id, problem, args.optString("until"))
            else receive(session, owner, id, args.optString("path")).also { CallDiagnostics.record(COMMAND, "ok") }
        } catch (e: CommandFailure) {
            CallDiagnostics.record(COMMAND, e.code)
            // Muse saw only "device_error: unknown" for a [CommandFailure], so a refusal is a normal result that says why.
            JSONObject().put("accepted", false).put("reason", e.code).put("message", e.message)
        }
    }

    /** Muse cannot make the clip. */
    private suspend fun giveUp(owner: String, id: String, problem: String, until: String): JSONObject = mutex.withLock {
        withContext(Dispatchers.IO) {
            val limited = problem == "limit"
            val untilMs = if (limited) time(until) else null
            val asked = set?.takeIf { it.owner == owner && it.question.isNotEmpty() && it.question == id }
            if (asked == null || !matchesOwner(owner)) expect(owner, id)
            else {
                val dir = dir() ?: throw CommandFailure("unavailable", "device unavailable")
                store(dir, asked.answered(now(), ready = problem == "none", untilMs))
                CallDiagnostics.record(COMMAND, if (problem == "none") "limit_over" else "limit")
                return@withContext JSONObject().put("noted", true)
            }
            val dir = dir() ?: throw CommandFailure("unavailable", "device unavailable")
            val current = checkNotNull(set)
            if (current.pending?.id == id) current.missed(now(), limited, untilMs).let { next ->
                // One that cannot be corrected is made anew later.
                store(dir, if (limited) next else next.copy(flaws = next.flaws - current.pending.kind))
            }
            CallDiagnostics.record(COMMAND, if (limited) "limit" else "not_delivered")
            JSONObject().put("noted", true)
        }
    }

    private fun time(text: String): Long? = try {
        OffsetDateTime.parse(text).toInstant().toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }

    private suspend fun receive(session: LinkSession, owner: String, id: String, path: String): JSONObject {
        val raw = MusePictures.rawPath(path) ?: throw CommandFailure("bad_params", "Invalid video path")
        expect(owner, id)
        val bytes = MusePictures.download(session, raw, MAX_BYTES, "video/mp4", "video")
        // Calls and the camera need the video decoder and the processor.
        state.first { it.callPhase == CallPhase.IDLE && it.callCamera == null && it.phone == null }
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                expect(owner, id)
                val dir = dir() ?: throw CommandFailure("unavailable", "device unavailable")
                val file = MotionSet.newFile(dir, UUID.randomUUID().toString())
                var kept = false
                try {
                    file.writeBytes(bytes)
                    val current = checkNotNull(set)
                    val request = checkNotNull(current.request(id))
                    val kind = request.kind
                    inspect(file, current.black, kind)
                    val clip = Motion(file, now(), kind, request.scene)
                    val next = store(dir, current.accepted(clip, id))
                    if (id == orderedId && !kind.special) state.update { it.copy(orderedMotion = clip) }
                    kept = true
                    JSONObject().put("accepted", true).put("clips", next.clips.size)
                } catch (e: Rejected) {
                    CallDiagnostics.record(COMMAND, "rejected_${e.problem.code}")
                    Log.i(TAG, "Clip refused: ${e.problem.code} ${e.problem.value ?: ""}")
                    val before = checkNotNull(set)
                    val next = store(dir, before.rejected(now(), id, e.message))
                    throw CommandFailure("rejected", "${e.message} " + if (before.pending?.id == id && next.pending == null || next.request(id) == null) {
                        "Do not try again now, but keep the file. The device asks for it later."
                    } else {
                        "Correct this file, for example by cutting it or changing its speed, and call $COMMAND again with the same request_id. " +
                            "Do not send it unchanged, and do not generate another video."
                    })
                } catch (_: IOException) {
                    throw CommandFailure("storage_error", "The device could not save the clip. Do not try again.")
                } finally {
                    if (!kept) file.delete()
                }
            }
        }
    }

    private class Rejected(val problem: MotionCheck.Problem) : Exception(problem.text) {
        override val message get() = problem.text
    }

    private fun expect(owner: String, id: String) {
        if (!matchesOwner(owner) || state.value.pairedOwnerKey != owner) throw CommandFailure("unpaired", "unpaired")
        if (!state.value.motionsEnabled) throw CommandFailure("disabled", "The user has turned new standby clips off. Do not try again.")
        if (set?.takeIf { it.owner == owner && it.black == state.value.avatarBlack }?.request(id) == null) throw CommandFailure("not_requested", "The device is not waiting for this clip. Do not try again.")
    }

    private fun inspect(file: File, black: Boolean, kind: Motion.Kind) {
        val info = try {
            MotionVideo.info(file)
        } catch (_: IOException) {
            throw Rejected(MotionCheck.Problem("format", "The file must be an MP4 video."))
        }
        MotionCheck.videoProblem(info, kind)?.let { throw Rejected(it) }
        val frames = MotionVideo.frames(file) ?: throw Rejected(MotionCheck.Problem("codec", "The device could not decode the video. Use H.264 with yuv420p."))
        MotionCheck.frameProblem(frames, black, kind)?.let { throw Rejected(it) }
    }

    companion object {
        const val COMMAND = "echo_muse.standby.add_motion"
        private const val TAG = "EchoMuse"
        private const val CHECK_MS = 60_000L
        private const val MAX_BYTES = 4 * 1024 * 1024
        /** The clips take at most 160 MiB. Below this, the device keeps the space for itself. */
        private const val MIN_FREE_BYTES = 200L * 1024 * 1024
    }
}
