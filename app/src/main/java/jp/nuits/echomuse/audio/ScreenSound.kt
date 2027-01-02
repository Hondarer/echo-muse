package jp.nuits.echomuse.audio

import android.content.Context
import android.os.SystemClock
import android.util.Log
import jp.nuits.muse.protocol.RealtimeVoiceCall
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Records what the app hears and plays, for a video of the screen that adb records without sound. Only
 * AdminCommandReceiver starts it, see scripts/record-screen.ps1. The microphone is on the left, and Muse's voice and
 * the sounds of the app are on the right. All times are those of SystemClock.elapsedRealtime, like in the video.
 */
internal object ScreenSound {
    private const val TAG = "EchoMuse"
    private const val FILE = "screen-sound.wav"
    /** adb records at most 3 minutes, and the sound begins before that. */
    private const val MAX_MS = 200_000L
    /** Nobody has fetched the file by then. */
    private const val KEEP_MS = 600_000L

    private val worker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "echomuse-screen-sound").apply { isDaemon = true } }
    @Volatile private var current: StereoSound? = null
    private var file: File? = null
    private var result: String? = null
    private var turn = 0

    val recording get() = current != null

    /** How long the device takes to play what it was given, as last measured by [VoiceTrack]. */
    @Volatile var latencyMs = 0L

    /** A recording cannot go on after the app has stopped. */
    fun clean(context: Context) = worker.execute {
        if (current == null) fileOf(context)?.delete()
    }

    fun start(context: Context, reply: (String) -> Unit) = answer(reply) {
        if (current != null) return@answer "ERROR: already recording"
        val target = fileOf(context) ?: return@answer "ERROR: no storage"
        target.delete()
        result = null
        file = target
        current = StereoSound(target, SystemClock.elapsedRealtime(), MAX_MS)
        val mine = ++turn
        worker.schedule({ if (turn == mine) runCatching { finish() } }, MAX_MS, TimeUnit.MILLISECONDS)
        worker.schedule({ if (turn == mine) delete() }, MAX_MS + KEEP_MS, TimeUnit.MILLISECONDS)
        MusicCapture.start(context)
        "OK: recording"
    }

    /** Answers with the time of the first sample. */
    fun stop(reply: (String) -> Unit) = answer(reply) {
        finish()
        result ?: "ERROR: not recording"
    }

    fun discard(reply: (String) -> Unit) = answer(reply) {
        delete()
        "OK: deleted"
    }

    /** What the microphone heard until [endMs], as 16-bit mono samples at [rate]. */
    fun micShorts(samples: ShortArray, rate: Int, endMs: Long) {
        if (current == null) return
        write {
            val pcm = StereoSound.convert(samples, rate, 1)
            it.hear(pcm, endMs - pcm.size / 2 * 1_000L / RealtimeVoiceCall.SAMPLE_RATE)
        }
    }

    /** Sound that will be heard from [startMs] on, as 16-bit mono samples at [rate]. */
    fun playShorts(source: Any, samples: ShortArray, rate: Int, startMs: Long) {
        if (current == null) return
        write {
            val pcm = StereoSound.convert(samples, rate, 1)
            it.play(source, pcm, startMs)
        }
    }

    /** What the microphone heard until [endMs]. The array must not be changed. */
    fun mic(pcm: ByteArray, endMs: Long) {
        if (current == null) return
        write { it.hear(pcm, endMs - pcm.size / 2 * 1_000L / RealtimeVoiceCall.SAMPLE_RATE) }
    }

    /** Sound that will be heard from [startMs] on. Sounds with different [source]s are mixed. */
    fun play(source: Any, pcm: ByteArray, startMs: Long) {
        if (current == null) return
        write { it.play(source, pcm, startMs) }
    }

    /** What [source] would play after [atMs] is not going to be heard. */
    fun cut(source: Any, atMs: Long = SystemClock.elapsedRealtime() + latencyMs) {
        if (current == null) return
        write { it.cut(source, atMs) }
    }

    /** Runs [task] with the thread that writes, but only during a recording. */
    fun prepare(task: () -> Unit) {
        if (current == null) return
        worker.execute { if (current != null) runCatching(task).onFailure { Log.w(TAG, "A sound is missing in the recording", it) } }
    }

    private fun write(task: (StereoSound) -> Unit) = worker.execute {
        val sound = current ?: return@execute
        try {
            task(sound)
            sound.settle(SystemClock.elapsedRealtime())
        } catch (e: Exception) {
            Log.w(TAG, "The recording of the sound failed", e)
            current = null
            runCatching { sound.close() }
            delete()
        }
    }

    private fun finish() {
        val sound = current ?: return
        current = null
        MusicCapture.stop()
        val lengthMs = sound.use { it.finish(SystemClock.elapsedRealtime()) }
        result = "OK: start_ms=${sound.startMs} length_ms=$lengthMs"
    }

    private fun delete() {
        current?.let { sound -> runCatching { sound.close() } }
        current = null
        MusicCapture.stop()
        result = null
        file?.delete()
    }

    private fun answer(reply: (String) -> Unit, task: () -> String) = worker.execute {
        reply(try { task() } catch (e: Exception) { "ERROR: ${e.javaClass.simpleName}" })
    }

    private fun fileOf(context: Context) = context.getExternalFilesDir(null)?.let { File(it, FILE) }
}

/** A WAV file with two channels, in which each sound is put where its time says. */
internal class StereoSound(file: File, val startMs: Long, private val maxMs: Long) : Closeable {
    private class Piece(val source: Any, val at: Long, val pcm: ByteArray) {
        val end get() = at + pcm.size / 2
    }

    private val out = RandomAccessFile(file, "rw").apply { setLength(HEADER.toLong()) }
    /** Not written yet, because it can still be cut. */
    private val coming = mutableListOf<Piece>()
    /** Where the last sound of each source ended. */
    private val ends = HashMap<Any, Long>()

    fun hear(pcm: ByteArray, atMs: Long) {
        place(this, pcm, atMs)?.let { mix(it, LEFT) }
    }

    fun play(source: Any, pcm: ByteArray, atMs: Long) {
        place(source, pcm, atMs)?.let(coming::add)
    }

    fun cut(source: Any, atMs: Long) {
        val at = frame(atMs)
        ends.remove(source)
        for (i in coming.indices.reversed()) {
            val piece = coming[i]
            if (piece.source != source || piece.end <= at) continue
            if (piece.at >= at) coming.removeAt(i)
            else coming[i] = Piece(source, piece.at, piece.pcm.copyOf((at - piece.at).toInt() * 2))
        }
    }

    /** Writes what has been heard by [nowMs]. */
    fun settle(nowMs: Long) {
        val now = frame(nowMs)
        coming.removeAll { piece -> (piece.end <= now).also { if (it) mix(piece, RIGHT) } }
    }

    /** Returns the length in ms. */
    fun finish(nowMs: Long): Long {
        val length = frame(nowMs).coerceIn(0, frame(startMs + maxMs))
        coming.forEach { mix(it, RIGHT) }
        coming.clear()
        // The rest of a shorter file is silent.
        out.setLength(HEADER + length * FRAME)
        val data = (length * FRAME).toInt()
        out.seek(0)
        out.write(java.nio.ByteBuffer.allocate(HEADER).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(HEADER - 8 + data).put("WAVEfmt ".toByteArray()).putInt(16)
            putShort(1).putShort(2).putInt(RATE).putInt(RATE * FRAME).putShort(FRAME.toShort()).putShort(16)
            put("data".toByteArray()).putInt(data)
        }.array())
        return length * 1_000 / RATE
    }

    override fun close() = out.close()

    private fun frame(ms: Long) = (ms - startMs) * RATE / 1_000

    /** The times are not exact, so sound that goes on is joined to the last one without a gap. Null for silence. */
    private fun place(source: Any, pcm: ByteArray, atMs: Long): Piece? {
        val last = ends.remove(source)
        if (pcm.all { it == 0.toByte() }) return null
        val at = frame(atMs).let { if (last != null && it - last in -SLACK..SLACK) last else it }
        return Piece(source, at, pcm).also { ends[source] = it.end }
    }

    private fun mix(piece: Piece, channel: Int) {
        val from = piece.at.coerceAtLeast(0)
        val to = minOf(piece.end, frame(startMs + maxMs))
        if (from >= to) return
        val block = ByteArray((to - from).toInt() * FRAME)
        val position = HEADER + from * FRAME
        val there = minOf(out.length() - position, block.size.toLong()).toInt()
        out.seek(position)
        if (there > 0) out.readFully(block, 0, there)
        for (i in 0 until (to - from).toInt()) {
            val target = i * FRAME + channel
            val sum = sample(block, target) + sample(piece.pcm, (from - piece.at).toInt() * 2 + i * 2)
            val value = sum.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            block[target] = value.toByte()
            block[target + 1] = (value shr 8).toByte()
        }
        out.seek(position)
        out.write(block)
    }

    private fun sample(bytes: ByteArray, at: Int) = (bytes[at].toInt() and 0xff) or (bytes[at + 1].toInt() shl 8)

    companion object {
        private const val RATE = RealtimeVoiceCall.SAMPLE_RATE
        private const val HEADER = 44
        private const val FRAME = 4
        private const val LEFT = 0
        private const val RIGHT = 2
        /** 60 ms */
        private const val SLACK = RATE * 60L / 1_000

        /** To one channel at [RATE]. */
        fun convert(pcm: ByteArray, rate: Int, channels: Int): ByteArray {
            val input = ShortArray(pcm.size / 2).also {
                java.nio.ByteBuffer.wrap(pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it)
            }
            return convert(input, rate, channels)
        }

        /** To one channel at [RATE], from interleaved 16-bit samples. */
        fun convert(input: ShortArray, rate: Int, channels: Int): ByteArray {
            val frames = input.size / channels
            if (frames <= 0) return ByteArray(0)
            val out = java.nio.ByteBuffer.allocate((frames.toLong() * RATE / rate).toInt() * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until out.capacity() / 2) {
                val at = i.toDouble() * rate / RATE
                val low = at.toInt()
                fun mono(frame: Int) = (0 until channels).sumOf { input[minOf(frame, frames - 1) * channels + it].toInt() } / channels.toDouble()
                out.putShort((mono(low) + (mono(low + 1) - mono(low)) * (at - low)).toInt().toShort())
            }
            return out.array()
        }
    }
}
