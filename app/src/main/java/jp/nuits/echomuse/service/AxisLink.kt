package jp.nuits.echomuse.service

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** The key to AXIS. It is as secret as a password, so nothing may show or log [value]. */
internal class AxisToken private constructor(val value: String, val expires: Instant) {
    override fun toString() = "AxisToken(expires=$expires)"

    companion object {
        private val FORM = Regex("""[\w-]+\.([\w-]+)\.[\w-]+""")

        /** Null if [text] is not a token with a time of expiry. */
        fun of(text: String): AxisToken? = runCatching {
            val token = text.trim()
            val payload = FORM.matchEntire(token)!!.groupValues[1]
            AxisToken(token, Instant.ofEpochSecond(JSONObject(String(Base64.getUrlDecoder().decode(payload))).getLong("exp")))
        }.getOrNull()
    }
}

/** What the settings show about the connection. */
data class AxisStatus(
    val phase: Phase = Phase.OFF,
    val expires: Instant? = null,
    /** When the last message of any channel arrived. */
    val lastMessage: Instant? = null,
    /** The messages of each kind that the device used, and of the channels it ignored. */
    val counts: Map<String, Int> = emptyMap(),
    /** When the public feeds were last read. */
    val refilled: Instant? = null,
) {
    enum class Phase { OFF, CONNECTING, CONNECTED, WAITING, REJECTED, EXPIRED }
}

/** When to call AXIS. Its terms forbid endless retries and frequent renewals, and both can block the account. */
internal object AxisTiming {
    /** The server renews a token only in the last 7 days. Calls before that are forbidden, so this leaves a margin. */
    val RENEW_BEFORE: Duration = Duration.ofDays(7).minusHours(1)
    val RENEW_GAP: Duration = Duration.ofDays(1)
    /** A connection that lasted this long counts as good, and the waits begin anew after it. */
    val STABLE: Duration = Duration.ofMinutes(10)
    private const val FIRST_MS = 5_000L
    private const val LONGEST_MS = 30 * 60_000L
    const val LIMIT_MS = 10 * 60_000L
    const val REJECTED_MS = 6 * 60 * 60_000L

    /** Doubles with each failure in a row. [spread] from 0 to 1 keeps devices apart after an outage. */
    fun wait(failures: Int, spread: Double): Long =
        (minOf(LONGEST_MS, FIRST_MS shl minOf(failures, 20)) * (1 + spread / 2)).toLong()

    fun renew(expires: Instant, now: Instant, notBefore: Instant): Boolean =
        now < expires && now >= notBefore && Duration.between(now, expires) < RENEW_BEFORE
}

/** Keeps the connection to AXIS (https://axis.prioris.jp/) and its token, and hands the messages to [feed]. */
internal class AxisLink(
    private val storage: Storage,
    private val feed: DisasterFeed,
    private val region: StateFlow<Region?>,
    private val online: () -> Boolean,
    private val clock: () -> Instant = Instant::now,
    private val site: String = "https://axis.prioris.jp",
) {
    interface Storage {
        var token: String?
        /** No renewal before this time, also after a restart. */
        var renewAfter: Instant
        /** The attempts since the last good connection, and no new one before [connectAfter]. A crash must not make the app reconnect again and again. */
        var failures: Int
        var connectAfter: Instant
    }

    private enum class End { LOST, REJECTED, LIMIT }

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            // Keeps the connection open and notices when it is dead.
            .pingInterval(60, TimeUnit.SECONDS)
            // The token must not go anywhere else.
            .followRedirects(false)
            .build()
    }

    private val _status = MutableStateFlow(AxisStatus())
    val status: StateFlow<AxisStatus> = _status
    @Volatile private var token: AxisToken? = storage.token?.let(AxisToken::of)
    /** [count] is that of the changes by the user, and [there] tells whether a token was there after the last one. */
    private data class Chosen(val count: Int, val there: Boolean)

    /**
     * A renewed token leaves the connection alone. [run] has to go by this and not by [token], which changes a moment earlier:
     * if it starts in between, it would connect twice.
     */
    private val chosen = MutableStateFlow(Chosen(0, token != null))
    private val refills = Channel<Unit>(Channel.CONFLATED)
    private val messages = Channel<String>(Channel.UNLIMITED)

    /** Returns the time of expiry, or null if [text] is not a token that can be used. */
    @Synchronized
    fun setToken(text: String): Instant? {
        val new = AxisToken.of(text)?.takeIf { it.expires > clock() } ?: return null
        if (new.value != token?.value) storage.renewAfter = Instant.EPOCH
        save(new)
        storage.failures = 0
        storage.connectAfter = Instant.EPOCH
        chosen.update { Chosen(it.count + 1, true) }
        return new.expires
    }

    @Synchronized
    fun clearToken() {
        storage.token = null
        token = null
        chosen.update { Chosen(it.count + 1, false) }
    }

    private fun save(new: AxisToken) {
        storage.token = new.value
        token = new
        _status.update { it.copy(expires = new.expires) }
    }

    /** Runs until cancelled. */
    suspend fun run(): Unit = coroutineScope {
        launch { for (text in messages) if (handle(text)) launch { delay(FEED_DELAY_MS); refills.trySend(Unit) } }
        launch { refill() }
        chosen.collectLatest { (_, there) ->
            _status.value = AxisStatus(expires = token?.expires)
            if (!there) return@collectLatest
            coroutineScope {
                launch { renew() }
                launch { region.drop(1).collect { refills.trySend(Unit) } }
                connect()
            }
        }
    }

    /** Returns true if the feeds have to be read. They have a report about a minute later. */
    private suspend fun handle(text: String): Boolean {
        val used = try {
            feed.message(text)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CallDiagnostics.record(OPERATION, "failed")
            count("unreadable")
            return false
        }
        count(if (used.used) used.kind else used.kind + " (unused)")
        return used.refill
    }

    private fun count(kind: String) = _status.update {
        it.copy(lastMessage = clock(), counts = it.counts + (kind to (it.counts[kind] ?: 0) + 1))
    }

    private suspend fun refill() {
        for (request in refills) {
            if (region.value == null || token == null) continue
            val place = region.value
            try {
                feed.refill()
                _status.update { it.copy(refilled = clock()) }
                CallDiagnostics.record(OPERATION, "updated")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                CallDiagnostics.record(OPERATION, "download_failed")
                refills.trySend(Unit)
            }
            // A new region does not have to wait.
            withTimeoutOrNull(DisasterFeed.REFILL_GAP.toMillis()) { region.first { it != place } }
        }
    }

    private suspend fun renew() {
        while (true) {
            val current = token ?: return
            if (online() && AxisTiming.renew(current.expires, clock(), storage.renewAfter)) {
                storage.renewAfter = clock().plus(AxisTiming.RENEW_GAP)
                try {
                    val new = AxisToken.of(ask("$site/api/token/refresh/", current).optString("token"))
                    // The server can also return the present token.
                    synchronized(this) {
                        if (new != null && new.expires > current.expires && token === current) {
                            save(new)
                            CallDiagnostics.record(OPERATION, "ok")
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    CallDiagnostics.record(OPERATION, "not_delivered")
                }
            }
            delay(CHECK_MS)
        }
    }

    private suspend fun connect() {
        while (true) {
            val current = token ?: return
            // The clock can have been wrong when the time was saved.
            val early = Duration.between(clock(), storage.connectAfter).toMillis()
            if (early in 1..AxisTiming.REJECTED_MS) {
                if (_status.value.phase != AxisStatus.Phase.REJECTED) phase(AxisStatus.Phase.WAITING)
                delay(early)
            }
            if (current.expires <= clock()) {
                // Only the user can get a new one now.
                phase(AxisStatus.Phase.EXPIRED)
                delay(CHECK_MS)
                continue
            }
            if (!online()) {
                phase(AxisStatus.Phase.WAITING)
                delay(ONLINE_MS)
                continue
            }
            phase(AxisStatus.Phase.CONNECTING)
            val failures = storage.failures
            val wait = AxisTiming.wait(failures, Random.nextDouble())
            storage.failures = failures + 1
            storage.connectAfter = clock().plusMillis(wait)
            val end = try {
                coroutineScope {
                    val good = launch {
                        delay(AxisTiming.STABLE.toMillis())
                        storage.failures = 0
                    }
                    session(current).also { good.cancel() }
                }
            } catch (e: Denied) {
                End.REJECTED
            } catch (_: IOException) {
                End.LOST
            } catch (_: org.json.JSONException) {
                End.LOST
            }
            CallDiagnostics.record(OPERATION, if (end == End.REJECTED) "rejected" else "disconnected")
            phase(if (end == End.REJECTED) AxisStatus.Phase.REJECTED else AxisStatus.Phase.WAITING)
            val again = if (storage.failures == 0) AxisTiming.wait(0, Random.nextDouble()) else wait
            storage.connectAfter = clock().plusMillis(when (end) {
                End.REJECTED -> AxisTiming.REJECTED_MS
                End.LIMIT -> maxOf(again, AxisTiming.LIMIT_MS)
                End.LOST -> again
            })
        }
    }

    private fun phase(phase: AxisStatus.Phase) = _status.update { it.copy(phase = phase) }

    /** Returns when the connection has ended. */
    private suspend fun session(token: AxisToken): End {
        val servers = ask("$site/api/server/list/", token).getJSONArray("servers")
        val address = (0 until servers.length()).map(servers::getString).map { it.replaceFirst("ws", "http") }
            // The token must not travel in the clear.
            .filter { it.substringBefore(':') == site.substringBefore(':') }.randomOrNull()?.toHttpUrlOrNull() ?: throw IOException("No server")
        val url = if (address.encodedPath == "/") address.newBuilder().encodedPath("/socket").build() else address
        val hello = CompletableDeferred<Unit>()
        val end = CompletableDeferred<End>()
        val socket = client.newWebSocket(request(url.toString(), token), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                when {
                    text == "hello" -> hello.complete(Unit)
                    text.startsWith("{") -> messages.trySend(text)
                    text.startsWith("error", ignoreCase = true) -> end.complete(if ("limit" in text) End.LIMIT else End.LOST)
                }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                end.complete(End.LOST)
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                end.complete(if (response?.code in DENIED) End.REJECTED else End.LOST)
            }
        })
        try {
            withTimeoutOrNull(HELLO_MS) {
                select { hello.onAwait {}; end.onAwait {} }
            }
            if (!hello.isCompleted) return if (end.isCompleted) end.await() else End.LOST
            phase(AxisStatus.Phase.CONNECTED)
            CallDiagnostics.record(OPERATION, "registered")
            // Something may have been missed while there was no connection.
            refills.trySend(Unit)
            return end.await()
        } finally {
            if (!socket.close(1000, null)) socket.cancel()
        }
    }

    private class Denied : IOException()

    private fun request(url: String, token: AxisToken) =
        Request.Builder().url(url).header("Authorization", "Bearer ${token.value}").header("User-Agent", "EchoMuse").build()

    private suspend fun ask(url: String, token: AxisToken): JSONObject = runInterruptible(Dispatchers.IO) {
        client.newCall(request(url, token)).execute().use { reply ->
            if (reply.code in DENIED) throw Denied()
            if (reply.code != 200) throw IOException("HTTP ${reply.code}")
            JSONObject(WebPictures.readUpTo(reply.body!!.byteStream(), 64 * 1024).first.decodeToString())
        }
    }

    internal class Preferences(context: Context) : Storage, DisasterFeed.Mark {
        private val saved = context.getSharedPreferences("axis", Context.MODE_PRIVATE)

        override var token: String?
            get() = saved.getString("token", null)
            set(value) = saved.edit().putString("token", value).apply()
        override var renewAfter: Instant
            get() = Instant.ofEpochMilli(saved.getLong("renew_after", 0))
            set(value) = saved.edit().putLong("renew_after", value.toEpochMilli()).apply()
        override var failures: Int
            get() = saved.getInt("failures", 0)
            set(value) = saved.edit().putInt("failures", value).commit().let {}
        override var connectAfter: Instant
            get() = Instant.ofEpochMilli(saved.getLong("connect_after", 0))
            set(value) = saved.edit().putLong("connect_after", value.toEpochMilli()).commit().let {}
        /** The time of the last earthquake report that was read from the feed. */
        override var value: String
            get() = saved.getString("quakes_read", null).orEmpty()
            set(value) = saved.edit().putString("quakes_read", value).apply()
    }

    companion object {
        const val OPERATION = "axis"
        private val DENIED = setOf(401, 402, 403)
        private const val HELLO_MS = 30_000L
        private const val ONLINE_MS = 10_000L
        private const val CHECK_MS = 60_000L
        private const val FEED_DELAY_MS = 90_000L
    }
}
