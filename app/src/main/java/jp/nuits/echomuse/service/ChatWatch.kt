package jp.nuits.echomuse.service

import android.os.SystemClock
import jp.nuits.muse.protocol.LinkSession
import jp.nuits.muse.protocol.subscribeChat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Listens to the chats all the time, so that messages that Muse starts arrive without a call.
 * It uses a connection of its own, so the one for commands and calls stays as it is.
 */
internal class ChatWatch(
    private val log: ChatWatchLog,
    /** The pairing, or an empty text without one. */
    private val owner: Flow<String>,
    /** The side chat selected for calls, or null for the main chat. */
    private val selectedThread: Flow<String?>,
    /** Returns null while Muse cannot be reached. */
    private val newSession: suspend (String) -> LinkSession?,
    private val onNotice: (MuseNotice) -> Unit,
    /** Called with the chat, or null for the main chat. */
    private val onEvent: (String?, JSONObject) -> Unit,
    private val onOwner: () -> Unit,
) {
    private val notices = MuseNotices()

    /** Runs until cancelled. */
    suspend fun run() = owner.distinctUntilChanged().collectLatest { key ->
        onOwner()
        if (key.isEmpty()) return@collectLatest
        log.add("watching")
        var waitMs = MIN_WAIT_MS
        while (true) {
            val startedAt = SystemClock.elapsedRealtime()
            try {
                newSession(key)?.let { listen(it) }
            } catch (e: TimeoutCancellationException) {
                log.add("connection timeout")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.add("connection failed ${e.javaClass.simpleName}")
            }
            waitMs = if (SystemClock.elapsedRealtime() - startedAt >= STABLE_MS) MIN_WAIT_MS
                else (waitMs * 2).coerceAtMost(MAX_WAIT_MS)
            delay(waitMs)
        }
    }

    /** Returns when the connection has ended. */
    private suspend fun listen(session: LinkSession) = coroutineScope {
        val stop = CompletableDeferred<Unit>()
        val startedAt = SystemClock.elapsedRealtime()
        val chats = launch {
            session.waitTransportReady()
            log.add("connection open")
            launch { subscribe(session, "main", null) }
            selectedThread.distinctUntilChanged().collectLatest { if (it != null) subscribe(session, "selected", it) }
        }
        try {
            val outcome = session.run(stop)
            log.add("connection ended $outcome after=${(SystemClock.elapsedRealtime() - startedAt) / 1_000}s")
        } finally {
            stop.complete(Unit)
            chats.cancel()
        }
    }

    private suspend fun subscribe(session: LinkSession, name: String, threadId: String?) {
        while (session.isReadyAndOpen) {
            try {
                val chat = log.Subscription(name, threadId)
                val found = notices.Subscription(threadId)
                session.subscribeChat(threadId, onOpen = { log.add("subscribed $name") }) {
                    chat.feed(it)
                    onEvent(threadId, it)
                    found.feed(it)?.let { notice ->
                        log.add("notice $name pictures=${notice.pictures.size}")
                        onNotice(notice)
                    }
                }
                log.add("subscription ended $name")
            } catch (_: TimeoutCancellationException) {
                log.add("subscription timeout $name")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.add("subscription failed $name ${e.javaClass.simpleName}")
            }
            delay(RETRY_MS)
        }
    }

    private companion object {
        const val MIN_WAIT_MS = 3_000L
        const val MAX_WAIT_MS = 120_000L
        const val STABLE_MS = 60_000L
        const val RETRY_MS = 15_000L
    }
}
