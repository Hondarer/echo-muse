package jp.nuits.echomuse.phonebook

import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Binder
import android.os.IBinder
import android.os.Process
import android.util.Log
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Bound helper service that captures OS media playback (including Bluetooth A2DP with
 * AUDIO_FLAG_NO_MEDIA_PROJECTION) via a privileged AudioPolicy (ROUTE_FLAG_LOOP_BACK_RENDER +
 * allowPrivilegedPlaybackCapture) strictly while Echo Muse is bound during a recording.
 */
class MediaCaptureService : Service() {
    override fun onBind(intent: Intent?): IBinder {
        val socketName = intent?.getStringExtra(EXTRA_SOCKET) ?: DEFAULT_SOCKET
        startCapture(applicationContext, socketName)
        return Binder()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        stopCapture()
        return false
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "EchoMusePhonebook"
        const val EXTRA_SOCKET = "socket"
        const val DEFAULT_SOCKET = "echomuse_music_capture"

        /** Android 11 AudioMix.Builder caps allowPrivilegedPlaybackCapture at 16 kHz. */
        private const val RATE = 16_000
        /** 100 ms at 16 kHz = 1600 samples = 3200 bytes. */
        private const val BLOCK_BYTES = (RATE / 10) * 2
        private const val RULE_MATCH_ATTRIBUTE_USAGE = 1
        private const val ROUTE_FLAG_LOOP_BACK_RENDER = 3

        @Volatile private var active = false
        @Volatile private var currentSocket: LocalSocket? = null
        @Volatile private var currentRecord: AudioRecord? = null
        @Volatile private var currentThread: Thread? = null

        private fun startCapture(context: Context, socketName: String) {
            stopCapture()
            active = true
            currentThread = thread(name = "phonebook-media-capture", isDaemon = true) {
                runCapture(context, socketName)
            }
        }

        private fun stopCapture() {
            active = false
            val rec = currentRecord
            currentRecord = null
            runCatching { rec?.stop() }
            val sock = currentSocket
            currentSocket = null
            runCatching { sock?.close() }
            val t = currentThread
            currentThread = null
            if (t != null && t !== Thread.currentThread()) {
                runCatching { t.join(500) }
            }
        }

        private fun runCapture(context: Context, socketName: String) {
            val audioManager = context.getSystemService(AudioManager::class.java) ?: return
            var policy: Any? = null
            var record: AudioRecord? = null
            var socket: LocalSocket? = null
            try {
                // 1. Build AudioMixingRule for USAGE_MEDIA with privileged playback capture enabled.
                val ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
                val ruleBuilder = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
                    .getConstructor().newInstance()
                val usageAttr = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
                ruleBuilder.javaClass.getMethod("addRule", AudioAttributes::class.java, Int::class.javaPrimitiveType)
                    .invoke(ruleBuilder, usageAttr, RULE_MATCH_ATTRIBUTE_USAGE)
                ruleBuilder.javaClass.getMethod("allowPrivilegedPlaybackCapture", Boolean::class.javaPrimitiveType)
                    .invoke(ruleBuilder, true)
                val rule = ruleBuilder.javaClass.getMethod("build").invoke(ruleBuilder)

                // 2. Build AudioMix: 16 kHz mono PCM16, LOOP_BACK | RENDER (speaker keeps playing).
                val format = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
                val mixClass = Class.forName("android.media.audiopolicy.AudioMix")
                val mixBuilder = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
                    .getConstructor(ruleClass).newInstance(rule)
                mixBuilder.javaClass.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, format)
                mixBuilder.javaClass.getMethod("setRouteFlags", Int::class.javaPrimitiveType)
                    .invoke(mixBuilder, ROUTE_FLAG_LOOP_BACK_RENDER)
                val mix = mixBuilder.javaClass.getMethod("build").invoke(mixBuilder)

                // 3. Register AudioPolicy.
                val policyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
                val policyBuilder = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
                    .getConstructor(Context::class.java).newInstance(context)
                policyBuilder.javaClass.getMethod("addMix", mixClass).invoke(policyBuilder, mix)
                val builtPolicy = policyBuilder.javaClass.getMethod("build").invoke(policyBuilder)
                val status = AudioManager::class.java.getMethod("registerAudioPolicy", policyClass)
                    .invoke(audioManager, builtPolicy) as Int
                if (status != 0) {
                    Log.w(TAG, "registerAudioPolicy failed: $status")
                    return
                }
                policy = builtPolicy

                // 4. Create AudioRecord sink from the registered AudioPolicy.
                val rec = policyClass.getMethod("createAudioRecordSink", mixClass)
                    .invoke(builtPolicy, mix) as AudioRecord
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    rec.release()
                    Log.w(TAG, "createAudioRecordSink failed to initialize")
                    return
                }
                record = rec
                currentRecord = rec

                // 5. Connect to Echo Muse's LocalServerSocket.
                val sock = LocalSocket()
                sock.connect(LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT))
                socket = sock
                currentSocket = sock
                val out = sock.outputStream

                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                rec.startRecording()
                Log.i(TAG, "MediaCapture: streaming USAGE_MEDIA at $RATE Hz to $socketName")

                val buf = ByteArray(BLOCK_BYTES)
                while (active) {
                    val read = rec.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
                    if (read <= 0) {
                        if (read < 0) break
                        continue
                    }
                    out.write(buf, 0, read)
                }
            } catch (e: IOException) {
                Log.i(TAG, "MediaCapture: stopped (${e.message})")
            } catch (e: Exception) {
                Log.w(TAG, "MediaCapture failed: ${e.message}", e)
            } finally {
                active = false
                currentRecord = null
                currentSocket = null
                runCatching { record?.stop() }
                runCatching { record?.release() }
                runCatching { socket?.close() }
                if (policy != null) {
                    runCatching {
                        AudioManager::class.java.getMethod("unregisterAudioPolicyAsync", policy.javaClass)
                            .invoke(audioManager, policy)
                    }
                }
                Log.i(TAG, "MediaCapture: released AudioPolicy")
            }
        }
    }
}
