package jp.nuits.echomuse.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import jp.nuits.echomuse.R
import jp.nuits.echomuse.audio.EarconPlayer
import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.LinkSession
import jp.nuits.muse.protocol.Parameter
import jp.nuits.muse.protocol.RealtimeVoiceCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentLinkedQueue

/** What the camera is doing, shown in the place of the pictures of a call. */
data class CameraShot(
    val video: Boolean,
    /** Seconds until it starts, once the countdown runs. 0 while a photo is being taken. */
    val countdown: Int? = null,
    /** Set while a clip is being recorded. */
    val secondsLeft: Int? = null,
)

/** The live picture on the call screen. The camera only runs while it is visible. */
internal interface CameraScreen {
    val texture: SurfaceTexture
    /** What the live picture shows now, or null if it is gone. */
    suspend fun frame(width: Int, height: Int): Bitmap?
}

/**
 * Takes photos and short clips with the camera of the device when Muse asks for them during a call,
 * and saves them in Muse's files. The user does not press anything: the end of Muse's words is the signal.
 */
internal class MuseCamera(
    private val state: MutableStateFlow<EchoMuseUiState>,
    private val context: () -> Context?,
    private val inCall: (Long) -> Boolean,
    /** Bytes of the microphone that the call has yet to send. */
    private val unsentSound: () -> Int,
    /** Shows a picture in the call with this number. */
    private val show: (Long, Drawable) -> Boolean,
) {
    /** Set by the call screen while it shows the live picture. */
    @Volatile var screen: CameraScreen? = null
    private val using = Mutex()
    val busy get() = using.isLocked
    @Volatile private var stopped = false

    /** What the microphone hears while a clip is being recorded, each with its [System.nanoTime]. */
    private val heard = ConcurrentLinkedQueue<Pair<ByteArray, Long>>()
    /** The clip records the microphone. The call gets the same sound afterwards, so that Muse does not talk into the clip. */
    @Volatile var listening = false
        private set
    @Volatile private var museSpokeNs = 0L

    /** Takes the sound of a call. Muse's own voice comes from the speaker, so the clip is silent meanwhile. */
    fun hear(pcm: ByteArray) {
        if (!listening) return
        val now = System.nanoTime()
        val speaking = state.value.callPhase == CallPhase.SPEAKING
        if (speaking) museSpokeNs = now
        heard.add((if (speaking || now - museSpokeNs < ECHO_NS) ByteArray(pcm.size) else pcm) to now)
    }

    /** The user does not want this shot. */
    fun stop() {
        stopped = true
    }

    /** [begin] refuses when the camera must not be used now, and returns the number of the call. */
    fun commands(session: LinkSession, begin: () -> Long) = listOf(
        Command(
            name = CAPTURE,
            description = "Take a photo with this device's front camera during a call and look at it. " +
                "Use it only when the user asks for a photo or to look at something still, such as \"take a photo\" or \"写真撮って\". " +
                TIMING + "The photo is saved as a JPEG in your files: open `path` to see it, then talk about it. " +
                "It is already on the device's screen, so do not show or post it again.",
            timeoutMs = TIMEOUT_MS,
        ) { shoot(session, begin(), seconds = null) },
        Command(
            name = RECORD,
            description = "Watch through this device's front camera during a call: records a short clip with sound. " +
                "Use it only when the user asks you to look or watch, such as \"look at this\", \"watch me\" or \"見て\". " +
                TIMING + "Two files are saved: `frames_path` is one JPEG with $SHEET_FRAMES moments of the clip in reading order, each with its time, " +
                "and `path` is the clip as an MP4 with sound. Open `frames_path` first. Open `path` too if you can watch videos and need more. " +
                "What the user says meanwhile also reaches you through the call, just after the clip ends. Answer that, once and together with what you saw, and do not examine the sound of `path` for it. The clip was on the device's screen, so do not show or post it again.",
            optional = mapOf(
                "seconds" to Parameter(JsonType.INTEGER, "Length from $MIN_SECONDS to $MAX_SECONDS seconds, $DEFAULT_SECONDS if omitted."),
            ),
            timeoutMs = TIMEOUT_MS,
        ) { args -> shoot(session, begin(), seconds = clipSeconds(args)) },
    )

    private suspend fun shoot(session: LinkSession, call: Long, seconds: Int?): JSONObject {
        if (!using.tryLock()) throw CommandFailure("busy", "The camera is already in use. Wait for that result.")
        try {
            val ctx = context() ?: throw CommandFailure("unavailable", "device unavailable")
            if (!state.value.cameraEnabled || !allowed(ctx)) throw off(ctx)
            stopped = false
            state.update { it.copy(callCamera = CameraShot(video = seconds != null)) }
            val files = try {
                val screen = awaitScreen(call)
                Lens.open(screen.texture).use { lens ->
                    waitForCue(call)
                    countDown(call, video = seconds != null)
                    if (seconds == null) photo(call, screen, lens) else clip(ctx, call, screen, lens, seconds)
                }
            } finally {
                state.update { it.copy(callCamera = null) }
            }
            check(call)
            val result = save(session, files)
            if (seconds != null) awaitWords(call)
            return result
        } finally {
            using.unlock()
        }
    }

    private class Shot(val type: String, val extension: String, val bytes: ByteArray, val width: Int, val height: Int)
    private class Files(val shot: Shot?, val sheet: Shot?, val seconds: Int?, val brightness: Int?, val sound: Boolean = false)

    /** Leaves the camera when the call has ended or the user has stopped it. */
    private fun check(call: Long) {
        if (stopped) throw CommandFailure("stopped", "The user stopped the camera. Do not use it again unless asked.")
        if (!inCall(call)) throw CommandFailure("call_ended", "The call ended before the camera was done")
    }

    /** An answer to the clip would close the microphone of the call, so the words from the clip have to get there first. */
    private suspend fun awaitWords(call: Long) {
        val until = SystemClock.elapsedRealtime() + WORDS_MS
        while (inCall(call) && unsentSound() > 2 * RealtimeVoiceCall.FRAME_BYTES && SystemClock.elapsedRealtime() < until) delay(TICK_MS)
    }

    private suspend fun awaitScreen(call: Long): CameraScreen {
        val until = SystemClock.elapsedRealtime() + SCREEN_MS
        while (true) {
            check(call)
            screen?.let { return it }
            if (SystemClock.elapsedRealtime() >= until) {
                throw CommandFailure("not_visible", "The camera works only while Echo Muse is on the screen")
            }
            delay(TICK_MS)
        }
    }

    private suspend fun waitForCue(call: Long) {
        val cue = ShutterCue(SystemClock.elapsedRealtime())
        while (true) {
            check(call)
            val now = state.value
            if (cue.due(now.callPhase == CallPhase.SPEAKING || now.replyQueued, SystemClock.elapsedRealtime())) return
            delay(TICK_MS)
        }
    }

    /** The user gets ready meanwhile. The exposure settles, too. */
    private suspend fun countDown(call: Long, video: Boolean) {
        val end = SystemClock.elapsedRealtime() + COUNTDOWN_SECONDS * 1_000L
        while (true) {
            check(call)
            val left = end - SystemClock.elapsedRealtime()
            if (left <= 0) break
            state.update { it.copy(callCamera = CameraShot(video, countdown = secondsLeft(left))) }
            delay(TICK_MS)
        }
        if (!video) state.update { it.copy(callCamera = CameraShot(video = false, countdown = 0)) }
    }

    private suspend fun photo(call: Long, screen: CameraScreen, lens: Lens): Files {
        val preview = screen.frame(Lens.WIDTH, Lens.HEIGHT)
        EarconPlayer.playShutter()
        val taken = lens.takePicture { check(call) }
        val shot = if (taken != null) Shot("image/jpeg", "jpg", taken, lens.photoWidth, lens.photoHeight)
        else {
            // The live picture is smaller, but it works even if the camera cannot take a photo.
            val frame = preview ?: throw CommandFailure("camera_failed", "The camera did not return a picture")
            jpeg(lens.upright(frame))
        }
        val picture = withContext(Dispatchers.Default) { MusePictures.decode(shot.bytes) }
        check(call)
        show(call, picture)
        return Files(shot, sheet = null, seconds = null, brightness = preview?.let(::brightness))
    }

    private suspend fun clip(ctx: Context, call: Long, screen: CameraScreen, lens: Lens, seconds: Int): Files {
        val file = File.createTempFile("clip", ".mp4", ctx.cacheDir)
        var writer = try {
            ClipWriter(file, Lens.WIDTH, Lens.HEIGHT, FRAMES_PER_SECOND, RealtimeVoiceCall.SAMPLE_RATE)
        } catch (e: Exception) {
            Log.w(TAG, "No clip: the encoder did not start", e)
            null
        }
        try {
            EarconPlayer.playRecordStart()
            heard.clear()
            museSpokeNs = System.nanoTime() - ECHO_NS
            listening = writer?.hasSound == true
            var sound = false
            val moments = mutableListOf<Pair<Bitmap, Long>>()
            val start = SystemClock.elapsedRealtime()
            val lengthMs = seconds * 1_000L
            var last: Bitmap? = null
            while (true) {
                check(call)
                val at = SystemClock.elapsedRealtime() - start
                if (at >= lengthMs) break
                state.update { it.copy(callCamera = CameraShot(video = true, secondsLeft = secondsLeft(lengthMs - at))) }
                val frame = screen.frame(Lens.WIDTH, Lens.HEIGHT)
                    ?: throw CommandFailure("not_visible", "The live picture left the screen")
                last = frame
                if (moments.size < SHEET_FRAMES && at >= moments.size * lengthMs / SHEET_FRAMES) moments.add(frame to at)
                try {
                    writer?.add(frame, lens.unmirror)
                    if (addSound(writer)) sound = true
                } catch (e: Exception) {
                    Log.w(TAG, "No clip: the encoder failed", e)
                    writer?.close()
                    writer = null
                }
                // Without sound in the clip, nothing has to wait.
                if (writer?.hasSound != true) listening = false
                delay((at + 1_000L / FRAMES_PER_SECOND - (SystemClock.elapsedRealtime() - start)).coerceAtLeast(1L))
            }
            listening = false
            EarconPlayer.playRecordEnd()
            val final = checkNotNull(last)
            show(call, BitmapDrawable(ctx.resources, lens.upright(final)))
            val clip = writer?.let {
                try {
                    withContext(Dispatchers.IO) {
                        if (addSound(it)) sound = true
                        it.finish()
                        Shot("video/mp4", "mp4", file.readBytes(), Lens.WIDTH, Lens.HEIGHT)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "No clip: the encoder did not finish", e)
                    null
                }
            }
            val sheet = withContext(Dispatchers.Default) { jpeg(sheet(moments, lens.unmirror)) }
            return Files(clip, sheet, seconds, brightness(final), sound)
        } finally {
            listening = false
            heard.clear()
            writer?.close()
            file.delete()
        }
    }

    /** Returns whether there was anything to hear. The microphone only gives zeros while it is turned off. */
    private fun addSound(writer: ClipWriter?): Boolean {
        var any = false
        while (true) {
            val (pcm, arrivedNs) = heard.poll() ?: return any
            writer?.addSound(pcm, arrivedNs)
            if (pcm.any { it != 0.toByte() }) any = true
        }
    }

    private suspend fun save(session: LinkSession, files: Files): JSONObject {
        val name = DIR + NAME_TIME.format(Instant.now())
        val result = JSONObject()
        files.sheet?.let {
            result.put("frames_path", MuseFiles.upload(session, "$name-frames.${it.extension}", it.type, it.bytes))
        }
        val shot = files.shot
        if (shot != null) {
            try {
                result.put("path", MuseFiles.upload(session, "$name.${shot.extension}", shot.type, shot.bytes))
                    .put("format", if (files.sheet == null) "jpeg" else "mp4")
                    .put("width", shot.width).put("height", shot.height).put("bytes", shot.bytes.size)
            } catch (e: CommandFailure) {
                // The moments are enough to answer.
                if (files.sheet == null) throw e
            }
        }
        if (!result.has("path")) {
            result.put("note", "The clip itself could not be saved. Use frames_path.")
        }
        files.seconds?.let { result.put("seconds", it).put("sound", files.sound && result.has("path")) }
        files.brightness?.let {
            result.put("brightness", it)
            if (it < DARK) result.put("hint", "The picture is almost black. The slider on top of the device may cover the lens, or the room is dark. Tell the user.")
        }
        return result
    }

    private fun off(ctx: Context) = CommandFailure(
        "camera_off",
        "The camera is turned off. Ask the user to turn on \"${ctx.getString(R.string.settings_row_camera)}\" " +
            "in the settings of the device under \"${ctx.getString(R.string.settings_group_chat)}\", and to ask again. Do not retry by yourself.",
    )

    companion object {
        const val CAPTURE = "echo_muse.camera.capture"
        const val RECORD = "echo_muse.camera.record"
        const val MIN_SECONDS = 2
        const val MAX_SECONDS = 10
        const val DEFAULT_SECONDS = 5
        const val SHEET_FRAMES = 6
        const val COUNTDOWN_SECONDS = 5
        private const val TAG = "EchoMuse"
        private const val DIR = "workspace/devices/camera/echo-show-"
        private const val TIMING =
            "First say in a few words that you are about to, such as \"撮るよ\" or \"うん、見せて\", and call this at once. " +
                "When you stop speaking, the device shows a countdown of $COUNTDOWN_SECONDS seconds on the live picture and then starts by itself. " +
                "So do not count down yourself, and do not ask the user to press anything. "
        private const val TIMEOUT_MS = 120_000L
        private const val TICK_MS = 50L
        /** Catching up with the longest clip takes less than 4 seconds. */
        private const val WORDS_MS = 6_000L
        private const val SCREEN_MS = 4_000L
        /** Muse's voice is still in the room for a moment after it ends. */
        private const val ECHO_NS = 400_000_000L
        private const val FRAMES_PER_SECOND = 10
        private const val SHEET_COLUMNS = 3
        private const val SHEET_WIDTH = 480
        private const val SHEET_HEIGHT = 360
        private const val JPEG_QUALITY = 85
        /** Out of 255. */
        private const val DARK = 12
        private val NAME_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss'Z'").withZone(ZoneOffset.UTC)

        fun allowed(context: Context) =
            context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        /** The number to show when [ms] are left. It reaches 1, not 0, in the last second. */
        fun secondsLeft(ms: Long) = ((ms + 999) / 1_000).toInt()

        fun noCall() = CommandFailure("no_call", "The camera is used only during a call. Ask the user to start one.")

        fun clipSeconds(args: JSONObject): Int {
            if (!args.has("seconds")) return DEFAULT_SECONDS
            val seconds = args.getLong("seconds")
            if (seconds !in MIN_SECONDS..MAX_SECONDS) {
                throw CommandFailure("invalid_params", "seconds must be from $MIN_SECONDS to $MAX_SECONDS")
            }
            return seconds.toInt()
        }

        private fun jpeg(picture: Bitmap): Shot {
            val out = ByteArrayOutputStream()
            picture.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            return Shot("image/jpeg", "jpg", out.toByteArray(), picture.width, picture.height)
        }

        /** Mean brightness from 0 to 255. */
        private fun brightness(frame: Bitmap): Int {
            val small = Bitmap.createScaledBitmap(frame, 32, 24, true)
            val pixels = IntArray(small.width * small.height)
            small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
            return pixels.sumOf { (299 * Color.red(it) + 587 * Color.green(it) + 114 * Color.blue(it)) / 1000 } / pixels.size
        }

        /** One picture with all [moments], so that Muse can follow the clip even if it cannot watch videos. */
        private fun sheet(moments: List<Pair<Bitmap, Long>>, unmirror: Matrix): Bitmap {
            val rows = (moments.size + SHEET_COLUMNS - 1) / SHEET_COLUMNS
            val sheet = Bitmap.createBitmap(SHEET_COLUMNS * SHEET_WIDTH, rows * SHEET_HEIGHT, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(sheet)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 28f
                setShadowLayer(4f, 0f, 0f, Color.BLACK)
            }
            moments.forEachIndexed { index, (frame, atMs) ->
                val x = (index % SHEET_COLUMNS) * SHEET_WIDTH.toFloat()
                val y = (index / SHEET_COLUMNS) * SHEET_HEIGHT.toFloat()
                val matrix = Matrix(unmirror)
                matrix.postScale(SHEET_WIDTH / frame.width.toFloat(), SHEET_HEIGHT / frame.height.toFloat())
                matrix.postTranslate(x, y)
                canvas.drawBitmap(frame, matrix, paint)
                canvas.drawText("%.1f s".format(java.util.Locale.ROOT, atMs / 1000f), x + 12f, y + 36f, paint)
            }
            return sheet
        }
    }
}

/**
 * Decides when to start the countdown. Muse says that it is about to, so that moment is when it stops speaking.
 * If it says nothing, or said it before the camera was ready, a short wait takes its place.
 */
internal class ShutterCue(private val startMs: Long) {
    private var spoke = false
    private var quietMs: Long? = null

    /** Call often. */
    fun due(speaking: Boolean, nowMs: Long): Boolean {
        if (speaking) {
            spoke = true
            quietMs = null
        } else if (quietMs == null) quietMs = nowMs
        if (nowMs - startMs >= MAX_MS) return true
        val quiet = quietMs ?: return false
        return nowMs - quiet >= if (spoke) PAUSE_MS else SILENT_MS
    }

    companion object {
        /** Longer than the pause between two sentences. */
        const val PAUSE_MS = 600L
        const val SILENT_MS = 3_000L
        const val MAX_MS = 12_000L
    }
}

/** The camera while it is open. All calls to it run on one thread, which also gets its answers. */
@Suppress("DEPRECATION")
internal class Lens private constructor(
    private val camera: android.hardware.Camera,
    private val thread: HandlerThread,
    mirrored: Boolean,
) {
    private val dispatcher = Handler(thread.looper).asCoroutineDispatcher()
    var photoWidth = 0
        private set
    var photoHeight = 0
        private set
    /** The live picture of a front camera is like a mirror. This turns it back, so that Muse can read text in it. */
    val unmirror = Matrix().apply { if (mirrored) setScale(-1f, 1f, WIDTH / 2f, HEIGHT / 2f) }

    fun upright(frame: Bitmap): Bitmap = Bitmap.createBitmap(frame, 0, 0, frame.width, frame.height, unmirror, true)

    /** Returns null if the camera does not answer. The live picture stops. [check] can end the wait. */
    suspend fun takePicture(check: () -> Unit): ByteArray? {
        val taken = CompletableDeferred<ByteArray?>()
        try {
            withContext(dispatcher) { camera.takePicture(null, null) { data, _ -> taken.complete(data) } }
        } catch (_: RuntimeException) {
            return null
        }
        val until = SystemClock.elapsedRealtime() + PHOTO_MS
        while (!taken.isCompleted && SystemClock.elapsedRealtime() < until) {
            check()
            delay(20)
        }
        return if (taken.isCompleted) taken.await()?.takeIf { it.isNotEmpty() } else null
    }

    suspend fun <T> use(block: suspend (Lens) -> T): T = try {
        block(this)
    } finally {
        withContext(NonCancellable) { close() }
    }

    private suspend fun close() {
        withContext(dispatcher) {
            runCatching { camera.stopPreview() }
            camera.release()
        }
        thread.quitSafely()
    }

    private suspend fun start(texture: SurfaceTexture, info: android.hardware.Camera.CameraInfo) = withContext(dispatcher) {
        val parameters = camera.parameters
        parameters.setPreviewSize(WIDTH, HEIGHT)
        val photo = photoSize(parameters.supportedPictureSizes.map { it.width to it.height })
        parameters.setPictureSize(photo.first, photo.second)
        parameters.setRotation(info.orientation)
        parameters.jpegQuality = 88
        camera.parameters = parameters
        photoWidth = photo.first
        photoHeight = photo.second
        // The screen and the camera of the Echo Show are both mounted in landscape.
        val turn = if (info.facing == android.hardware.Camera.CameraInfo.CAMERA_FACING_FRONT) (360 - info.orientation) % 360 else info.orientation
        camera.setDisplayOrientation(turn)
        camera.setPreviewTexture(texture)
        camera.startPreview()
    }

    companion object {
        /** Size of the live picture. */
        const val WIDTH = 640
        const val HEIGHT = 480
        private const val PHOTO_MS = 5_000L
        private const val MAX_PIXELS = 2_000_000

        /** The largest size of the same shape as the live picture that is not needlessly large. */
        fun photoSize(sizes: List<Pair<Int, Int>>): Pair<Int, Int> {
            val usable = sizes.filter { it.first * it.second <= MAX_PIXELS }.ifEmpty { sizes }
            val sameShape = usable.filter { it.first * HEIGHT == it.second * WIDTH }.ifEmpty { usable }
            return sameShape.maxBy { it.first * it.second }
        }

        suspend fun open(texture: SurfaceTexture): Lens {
            val thread = HandlerThread("echomuse-camera").apply { start() }
            var opened: android.hardware.Camera? = null
            try {
                val (camera, info) = withContext(Handler(thread.looper).asCoroutineDispatcher()) {
                    val infos = (0 until android.hardware.Camera.getNumberOfCameras()).map { id ->
                        android.hardware.Camera.CameraInfo().also { android.hardware.Camera.getCameraInfo(id, it) }
                    }
                    if (infos.isEmpty()) throw CommandFailure("no_camera", "Android finds no camera on this device")
                    val front = infos.indexOfFirst { it.facing == android.hardware.Camera.CameraInfo.CAMERA_FACING_FRONT }
                    val id = front.coerceAtLeast(0)
                    android.hardware.Camera.open(id).also { opened = it } to infos[id]
                }
                return Lens(camera, thread, mirrored = info.facing == android.hardware.Camera.CameraInfo.CAMERA_FACING_FRONT)
                    .also { it.start(texture, info) }
            } catch (e: Exception) {
                opened?.release()
                thread.quitSafely()
                if (e is CancellationException || e is CommandFailure) throw e
                Log.w("EchoMuse", "The camera did not open", e)
                throw CommandFailure("camera_failed", "The camera could not be opened")
            }
        }
    }
}
