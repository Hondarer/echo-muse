package jp.nuits.echomuse.service

import android.media.AudioAttributes
import android.media.MediaDataSource
import android.media.MediaPlayer
import jp.nuits.muse.protocol.LinkSession
import jp.nuits.muse.protocol.streamTts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Speaks a chat reply in Muse's voice. Muse provides the sound only for replies that it gave in voice mode. */
internal class MuseSpeech(private val record: (String) -> Unit) {
    /** The reply as MP3, or null if it is not available. */
    suspend fun load(link: LinkSession, messageId: String): ByteArray? {
        val bytes = ByteArrayOutputStream()
        val done = try {
            withTimeoutOrNull(LOAD_MS) {
                link.streamTts(messageId) {
                    if (bytes.size() + it.size > MAX_BYTES) throw IOException("The speech is too long")
                    bytes.write(it)
                }
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            record(e.message?.let(httpStatus::find)?.let { "http_${it.groupValues[1]}" } ?: "download_failed")
            return null
        }
        if (done == null) record("timeout")
        return if (done == null || bytes.size() == 0) null else bytes.toByteArray()
    }

    suspend fun play(mp3: ByteArray) {
        val ended = CompletableDeferred<Boolean>()
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder().setUsage(CallVolume.VOICE_USAGE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            player.setDataSource(Clip(mp3))
            player.setOnCompletionListener { ended.complete(true) }
            player.setOnErrorListener { _, _, _ -> ended.complete(false); true }
            player.prepare()
            player.setVolume(CallVolume.voiceGain, CallVolume.voiceGain)
            player.start()
            val ok = withTimeoutOrNull(MAX_SPEECH_MS) { ended.await() }
            record(if (ok == false) "failed" else "completed")
        } finally {
            player.release()
        }
    }

    private class Clip(private val bytes: ByteArray) : MediaDataSource() {
        override fun getSize() = bytes.size.toLong()
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position !in 0 until getSize()) return -1
            val length = minOf(size, bytes.size - position.toInt())
            bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + length)
            return length
        }
        override fun close() = Unit
    }

    private companion object {
        const val LOAD_MS = 15_000L
        const val MAX_SPEECH_MS = 60_000L
        const val MAX_BYTES = 4 * 1024 * 1024
        val httpStatus = Regex("""HTTP (\d{3})\b""")
    }
}
