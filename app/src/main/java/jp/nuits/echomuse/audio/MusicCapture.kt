package jp.nuits.echomuse.audio

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.util.Log
import jp.nuits.echomuse.service.CallVolume
import java.io.IOException
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Receives OS media playback (such as Bluetooth A2DP music from an iPhone) captured by the privileged helper
 * EchoMusePhonebook via an abstract LocalSocket, and mixes it into [ScreenSound]'s right channel strictly while
 * a screen recording is in progress. Consumes zero resources when not recording.
 */
internal object MusicCapture {
    private const val TAG = "EchoMuse"
    private const val HELPER_PKG = "jp.nuits.echomuse.phonebook"
    private const val HELPER_SERVICE = "jp.nuits.echomuse.phonebook.MediaCaptureService"
    private const val SOCKET_NAME = "echomuse_music_capture"

    /** Android 11 caps allowPrivilegedPlaybackCapture at 16 kHz; StereoSound resamples to 24 kHz. */
    private const val CAPTURE_RATE = 16_000
    /** 100 ms at 16 kHz = 1600 samples = 3200 bytes. */
    private const val BLOCK_SAMPLES = CAPTURE_RATE / 10
    private const val BLOCK_BYTES = BLOCK_SAMPLES * 2
    private const val GAIN_REFRESH_MS = 200L
    private const val CONTINUITY_TOLERANCE_MS = 250L

    /**
     * Whether AudioPolicy loopback delivers PCM before Android's STREAM_MUSIC volume is applied.
     */
    @Volatile var preVolume = true

    @Volatile private var active = false
    @Volatile private var appContext: Context? = null
    @Volatile private var currentSocketName: String? = null
    @Volatile private var serviceConnection: ServiceConnection? = null
    @Volatile private var serverSocket: LocalServerSocket? = null
    @Volatile private var clientSocket: LocalSocket? = null
    @Volatile private var captureThread: Thread? = null
    private var session = 0

    fun start(context: Context) {
        if (active) return
        active = true
        val ctx = context.applicationContext
        appContext = ctx
        val name = "${SOCKET_NAME}_${++session}_${SystemClock.elapsedRealtime()}"
        currentSocketName = name
        captureThread = thread(name = "echomuse-music-capture", isDaemon = true) {
            runCapture(ctx, name)
        }
    }

    fun stop() {
        active = false
        val name = currentSocketName
        currentSocketName = null
        val client = clientSocket
        clientSocket = null
        runCatching { client?.close() }
        // Unblock server.accept() if the helper has not connected yet.
        if (name != null && serverSocket != null) {
            runCatching {
                LocalSocket().use { wake ->
                    wake.connect(android.net.LocalSocketAddress(name, android.net.LocalSocketAddress.Namespace.ABSTRACT))
                }
            }
        }
        val server = serverSocket
        serverSocket = null
        runCatching { server?.close() }
        val conn = serviceConnection
        serviceConnection = null
        if (conn != null) {
            appContext?.let { runCatching { it.unbindService(conn) } }
        }
        val t = captureThread
        captureThread = null
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(500) }
        }
    }

    private fun bindHelper(context: Context, socketName: String): Boolean {
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit
            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        val intent = Intent().apply {
            component = ComponentName(HELPER_PKG, HELPER_SERVICE)
            putExtra("socket", socketName)
        }
        val bound = runCatching {
            context.bindService(intent, conn, Context.BIND_AUTO_CREATE or Context.BIND_INCLUDE_CAPABILITIES)
        }.onFailure {
            Log.w(TAG, "MusicCapture: failed to bind helper: ${it.message}")
        }.getOrDefault(false)
        if (bound) serviceConnection = conn
        return bound
    }

    private fun runCapture(context: Context, socketName: String) {
        var server: LocalServerSocket? = null
        var client: LocalSocket? = null
        var nonZeroBlocks = 0
        try {
            server = LocalServerSocket(socketName)
            serverSocket = server
            if (!bindHelper(context, socketName)) return

            client = server.accept()
            if (!active) return
            clientSocket = client
            val input = client.inputStream

            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            Log.i(TAG, "MusicCapture: receiving USAGE_MEDIA from helper at $CAPTURE_RATE Hz (preVolume=$preVolume)")

            val buf = ByteArray(BLOCK_BYTES)
            var cachedGain = CallVolume.musicGainForRecording(context, preVolume = preVolume)
            var lastGainAt = SystemClock.elapsedRealtime()
            var nextStartMs = -1L
            while (active && ScreenSound.recording) {
                var filled = 0
                while (filled < buf.size && active && ScreenSound.recording) {
                    val n = input.read(buf, filled, buf.size - filled)
                    if (n < 0) break
                    filled += n
                }
                if (filled <= 0) break
                val endMs = SystemClock.elapsedRealtime()
                val readMs = (filled / 2) * 1_000L / CAPTURE_RATE
                val startMs = if (nextStartMs >= 0L && abs(endMs - (nextStartMs + readMs)) <= CONTINUITY_TOLERANCE_MS) {
                    nextStartMs
                } else {
                    endMs - readMs
                }
                nextStartMs = startMs + readMs
                if (endMs - lastGainAt >= GAIN_REFRESH_MS) {
                    cachedGain = CallVolume.musicGainForRecording(context, preVolume = preVolume)
                    lastGainAt = endMs
                }
                if (cachedGain <= 0f) continue
                val scaled = scalePcm16(buf, filled, cachedGain) ?: continue
                nonZeroBlocks++
                ScreenSound.play(this, StereoSound.convert(scaled, CAPTURE_RATE, 1), startMs)
            }
        } catch (e: IOException) {
            if (active) Log.w(TAG, "MusicCapture: socket closed (${e.message})")
        } catch (e: Exception) {
            Log.w(TAG, "MusicCapture failed: ${e.message}")
        } finally {
            Log.i(TAG, "MusicCapture: finished (nonZeroBlocks=$nonZeroBlocks)")
            clientSocket = null
            serverSocket = null
            runCatching { client?.close() }
            runCatching { server?.close() }
        }
    }

    /** Scales 16-bit little-endian PCM by [gain]; returns null if the block is silent. */
    private fun scalePcm16(src: ByteArray, length: Int, gain: Float): ByteArray? {
        val count = length and 1.inv()
        if (count <= 0) return null
        var nonZero = false
        for (i in 0 until count step 2) {
            if (src[i].toInt() != 0 || src[i + 1].toInt() != 0) {
                nonZero = true
                break
            }
        }
        if (!nonZero) return null
        if (gain == 1f) return src.copyOf(count)
        val out = ByteArray(count)
        for (i in 0 until count step 2) {
            val s = (src[i].toInt() and 0xff) or (src[i + 1].toInt() shl 8)
            val v = (s * gain).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i] = v.toByte()
            out[i + 1] = (v shr 8).toByte()
        }
        return out
    }
}
