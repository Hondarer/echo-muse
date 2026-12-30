package jp.nuits.echomuse.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

class AxisLinkTest {
    private val now = Instant.parse("2026-12-28T12:00:00Z")
    private val server = MockWebServer()
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    private var greeting = "hello"
    private var socketStatus = 101
    private var renewed = ""

    @After
    fun stop() = server.shutdown()

    private fun token(expires: Instant, mark: String = "x"): String {
        fun part(text: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())
        return part("""{"alg":"HS256"}""") + "." + part("""{"exp":${expires.epochSecond}}""") + "." + mark
    }

    private open class Memory(override var token: String? = null, override var renewAfter: Instant = Instant.EPOCH, override var failures: Int = 0, override var connectAfter: Instant = Instant.EPOCH) : AxisLink.Storage

    private fun feed() = DisasterFeed(
        { MapAreas(File("src/main/assets/${MapAreas.ASSET}").readLines().asSequence()) }, { emptySequence() }, { emptySequence() }, { error("not needed") }, { error("not needed") }, { emptySequence() }, { emptySequence() }, { null }, {}, {}, {},
        object : DisasterFeed.Mark { override var value = "" },
    )

    /** Returns the address of the server. */
    private fun serve(): String {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                return when (request.path) {
                    "/api/server/list/" -> MockResponse().setBody("""{"status": "return available servers list", "servers": ["ws://${server.hostName}:${server.port}"]}""")
                    "/api/token/refresh/" -> MockResponse().setBody("""{"status": "generate a new token", "token": "$renewed"}""")
                    "/socket" -> if (socketStatus != 101) MockResponse().setResponseCode(socketStatus) else MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            webSocket.send(greeting)
                            webSocket.send("""{"channel": "eew", "message": {}}""")
                        }
                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            webSocket.close(code, null)
                        }
                    })
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        return server.url("/").toString().trimEnd('/')
    }

    private fun start(storage: Memory, test: suspend (AxisLink) -> Unit) = runBlocking {
        val link = AxisLink(storage, feed(), MutableStateFlow(null), { true }, { now }, serve())
        val job: Job = CoroutineScope(Dispatchers.IO).launch { link.run() }
        try {
            withTimeout(20_000) { test(link) }
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun connectsAndCounts() = start(Memory()) { link ->
        val secret = token(now.plus(Duration.ofDays(30)))
        assertEquals(now.plus(Duration.ofDays(30)), link.setToken(" $secret\r\n"))
        val status = link.status.first { it.counts.isNotEmpty() && it.phase == AxisStatus.Phase.CONNECTED }
        assertEquals(AxisStatus.Phase.CONNECTED, status.phase)
        assertEquals(mapOf("eew (unused)" to 1), status.counts)
        assertEquals(listOf("/api/server/list/", "/socket"), asked.map { it.path })
        assertTrue(asked.all { it.getHeader("Authorization") == "Bearer $secret" })
    }

    /** The user sets the token while the link starts. */
    @Test
    fun connectsOnceWhenTheTokenComesAtTheStart() {
        val saving = CountDownLatch(1)
        val storage = object : Memory() {
            override var failures: Int
                get() = super.failures
                set(value) {
                    super.failures = value
                    // The link starts just now, in the middle of the call that sets the token.
                    if (value == 0) {
                        saving.countDown()
                        Thread.sleep(300)
                    }
                }
        }
        val link = AxisLink(storage, feed(), MutableStateFlow(null), { true }, { now }, serve())
        runBlocking {
            val setting = launch(Dispatchers.IO) { link.setToken(token(now.plus(Duration.ofDays(30)))) }
            val job = launch(Dispatchers.IO) {
                saving.await()
                link.run()
            }
            setting.join()
            withTimeout(20_000) { link.status.first { it.counts.isNotEmpty() && it.phase == AxisStatus.Phase.CONNECTED } }
            // Time for a second connection, which must not come.
            delay(300)
            job.cancelAndJoin()
        }
        assertEquals(listOf("/api/server/list/", "/socket"), asked.map { it.path })
    }

    @Test
    fun renewsOnceWithoutReconnecting() {
        val storage = Memory(token(now.plus(Duration.ofDays(3))))
        renewed = token(now.plus(Duration.ofDays(34)), "new")
        start(storage) { link ->
            link.status.first { it.expires == now.plus(Duration.ofDays(34)) && it.phase == AxisStatus.Phase.CONNECTED }
            assertEquals(renewed, storage.token)
            assertEquals(now.plus(Duration.ofDays(1)), storage.renewAfter)
            assertEquals(1, asked.count { it.path == "/socket" })
        }
    }

    @Test
    fun stopsWhenRefusedOrExpired() {
        socketStatus = 401
        start(Memory(token(now.plus(Duration.ofDays(30))))) { link -> link.status.first { it.phase == AxisStatus.Phase.REJECTED } }
        assertEquals(2, asked.size)
    }

    @Test
    fun expiredTokenIsNotSent() = start(Memory(token(now.minusSeconds(1)))) { link ->
        link.status.first { it.phase == AxisStatus.Phase.EXPIRED }
        assertNull(link.setToken(token(now.minusSeconds(1))))
        assertTrue(asked.isEmpty())
    }

    @Test
    fun waitsWhenThereAreTooManyConnections() {
        greeting = "error: Connection limit exceeded. max=2"
        start(Memory(token(now.plus(Duration.ofDays(30))))) { link -> link.status.first { it.phase == AxisStatus.Phase.WAITING } }
        assertEquals(1, asked.count { it.path == "/socket" })
    }

    @Test
    fun keepsWaitingAfterARestart() {
        val storage = Memory(token(now.plus(Duration.ofDays(30))))
        start(storage) { link -> link.status.first { it.phase == AxisStatus.Phase.CONNECTED } }
        // The app ended before the connection counted as good.
        assertEquals(1, storage.failures)
        assertTrue(storage.connectAfter > now)
        storage.connectAfter = now.plusSeconds(3600)
        val link = AxisLink(storage, feed(), MutableStateFlow(null), { true }, { now }, "https://localhost")
        runBlocking {
            val job = launch(Dispatchers.IO) { link.run() }
            link.status.first { it.phase == AxisStatus.Phase.WAITING }
            job.cancelAndJoin()
        }
        assertEquals(1, storage.failures)
    }

    @Test
    fun timing() {
        assertEquals(listOf(5_000L, 10_000L, 20_000L), (0..2).map { AxisTiming.wait(it, 0.0) })
        assertEquals(30 * 60_000L, AxisTiming.wait(500, 0.0))
        assertFalse(AxisTiming.renew(now.plus(Duration.ofDays(7)), now, Instant.EPOCH))
        assertTrue(AxisTiming.renew(now.plus(Duration.ofDays(6)), now, Instant.EPOCH))
        assertFalse(AxisTiming.renew(now.plus(Duration.ofDays(6)), now, now.plusSeconds(1)))
        assertFalse(AxisTiming.renew(now, now, Instant.EPOCH))
    }

    @Test
    fun hidesToken() {
        assertNull(AxisToken.of("not a token"))
        assertFalse("secret" in AxisToken.of(token(now, "secret")).toString())
    }
}
