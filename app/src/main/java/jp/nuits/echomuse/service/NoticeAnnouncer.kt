package jp.nuits.echomuse.service

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaDataSource
import android.media.MediaPlayer
import jp.nuits.echomuse.audio.EarconPlayer
import jp.nuits.muse.protocol.LinkSession
import jp.nuits.muse.protocol.streamTts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Plays a chime for each notice and lets Muse read it once. Silent in night mode, and waits for the end of a call. */
internal class NoticeAnnouncer(
    private val context: () -> Context?,
    private val state: StateFlow<EchoMuseUiState>,
    private val inCall: () -> Boolean,
    private val session: () -> LinkSession?,
    private val wakeScreen: () -> Unit,
) {
    private val waiting = Channel<MuseNotice>(MuseNotices.MAX_KEPT)

    fun announce(notice: MuseNotice) {
        waiting.trySend(notice)
    }

    /** Runs until cancelled. */
    suspend fun run() {
        for (notice in waiting) {
            while (!quiet()) {
                state.first { it.callPhase == CallPhase.IDLE }
                // Leaves room for the chime that ends the call.
                delay(AFTER_CALL_MS)
            }
            val st = state.value
            if (notice !in st.notices) continue
            if (st.nightDimEnabled) {
                CallDiagnostics.record(OPERATION, "silent")
                continue
            }
            wakeScreen()
            try {
                stopWhen({ notice !in it.notices || it.callPhase != CallPhase.IDLE }) { play(notice) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                CallDiagnostics.record(OPERATION, "failed")
            }
        }
    }

    private fun quiet() = !inCall() && state.value.callPhase == CallPhase.IDLE

    private suspend fun stopWhen(ended: (EchoMuseUiState) -> Boolean, action: suspend () -> Unit) = coroutineScope {
        val work = launch { action() }
        val guard = launch {
            state.first(ended)
            work.cancel()
        }
        work.join()
        guard.cancel()
    }

    private suspend fun play(notice: MuseNotice) = coroutineScope {
        val ctx = context() ?: return@coroutineScope
        val voice = async { load(notice.id) }
        // The music becomes quieter, as in a call.
        CallVolume.begin(ctx)
        try {
            EarconPlayer.playNoticeChime()
            delay(CHIME_MS)
            voice.await()?.let { speak(it) }
        } finally {
            // A call that has begun keeps the music low.
            if (!inCall()) CallVolume.end(ctx)
        }
    }

    /** The message as MP3 in Muse's voice, or null if Muse does not provide it. */
    private suspend fun load(id: String): ByteArray? {
        val link = session() ?: return null.also { CallDiagnostics.record(OPERATION, "disconnected") }
        val bytes = ByteArrayOutputStream()
        val done = try {
            withTimeoutOrNull(LOAD_MS) {
                link.streamTts(id) {
                    if (bytes.size() + it.size > MAX_BYTES) throw IOException("The speech is too long")
                    bytes.write(it)
                }
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CallDiagnostics.record(OPERATION, "download_failed")
            return null
        }
        if (done == null) CallDiagnostics.record(OPERATION, "timeout")
        return if (done == null || bytes.size() == 0) null else bytes.toByteArray()
    }

    private suspend fun speak(mp3: ByteArray) {
        val ended = CompletableDeferred<Boolean>()
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder().setUsage(CallVolume.VOICE_USAGE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            player.setDataSource(Clip(mp3))
            player.setOnCompletionListener { ended.complete(true) }
            player.setOnErrorListener { _, _, _ -> ended.complete(false) }
            player.prepare()
            player.setVolume(CallVolume.voiceGain, CallVolume.voiceGain)
            player.start()
            CallDiagnostics.record(OPERATION, "started")
            val ok = withTimeoutOrNull(MAX_SPEECH_MS) { ended.await() }
            CallDiagnostics.record(OPERATION, if (ok == false) "failed" else "completed")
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

    companion object {
        const val OPERATION = "chat.notice"
        private const val AFTER_CALL_MS = 1_500L
        private const val CHIME_MS = 1_000L
        private const val LOAD_MS = 20_000L
        private const val MAX_SPEECH_MS = 120_000L
        private const val MAX_BYTES = 4 * 1024 * 1024
    }
}
