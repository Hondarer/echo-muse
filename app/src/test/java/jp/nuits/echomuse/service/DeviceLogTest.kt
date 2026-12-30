package jp.nuits.echomuse.service

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class DeviceLogTest {
    private val now = LocalDateTime.of(2026, 12, 29, 12, 0)
    private var results = listOf<String>()
    private var watch = listOf<String>()
    private var timeline = listOf<String>()
    private var audio = listOf<String>()
    private val log = DeviceLog({ results }, { watch }, { timeline }, { audio }, { emptyList() }, { now.minusHours(5) }, { ZoneId.of("Asia/Tokyo") }, { now })

    private fun read(vararg args: Pair<String, Any>) = log.read(JSONObject(mapOf(*args)))
    private fun JSONObject.entries() = getJSONArray("entries").let { all -> List(all.length(), all::getString) }

    @Test fun tellsHowTheAppStartedAndWhatGrew() {
        val lines = listOf(
            "2026-12-29T02:00:00Z resources start installed=2026-12-29T10:58 after=native_crash memory=160MB",
            "2026-12-29T02:10:00Z resources rising memory=+31MB threads=+25",
            "2026-12-29T02:20:00Z resources something new",
        )
        val answer = DeviceLog({ results }, { watch }, { timeline }, { audio }, { lines }, { now }, { ZoneId.of("Asia/Tokyo") }, { now }).read(JSONObject(mapOf("kind" to "resources")))
        assertEquals(
            listOf("2026-12-29T11:00 resources: start installed=2026-12-29T10:58 after=native_crash memory=160MB", "2026-12-29T11:10 resources: rising memory=+31MB threads=+25"),
            answer.entries(),
        )
    }

    @Test fun tellsWhyANoticeStartedNoCall() {
        val room = "room quiet=false seconds=30 median=30 max=3000 loud_ms=1920 noises_ms=480,1440 limit=120"
        results = listOf("2026-12-29T02:50:00.123456Z chat.notice received")
        watch = listOf(
            "2026-12-29T11:50 chat.watch notice main pictures=0",
            "2026-12-29T11:50:01 chat.watch auto_call no room_not_quiet_for_30_seconds,music_playing; $room",
            "2026-12-29T11:55:01 chat.watch auto_call yes; room not_heard",
        )
        val answer = read("kind" to "notices")
        assertEquals(
            listOf(
                "2026-12-29T11:50 notices: notice main pictures=0",
                "2026-12-29T11:50 notices: chat.notice received",
                "2026-12-29T11:50:01 notices: auto_call no room_not_quiet_for_30_seconds,music_playing; $room",
                "2026-12-29T11:55:01 notices: auto_call yes; room not_heard",
            ),
            answer.entries(),
        )
        assertEquals(setOf("notices"), answer.getJSONObject("help").keys().asSequence().toSet())
    }

    @Test fun tellsWhatAnArrivalDid() {
        watch = listOf("2026-12-29T11:50:01 chat.watch news_call no turned_off; room not_heard", "2026-12-29T11:51:01 chat.watch quake_call yes; room not_heard")
        assertEquals(
            listOf("2026-12-29T11:50:01 disasters: news_call no turned_off; room not_heard", "2026-12-29T11:51:01 disasters: quake_call yes; room not_heard"),
            read("kind" to "disasters").entries(),
        )
    }

    @Test fun whatIsNotKnownStaysOnTheDevice() {
        results = listOf(
            "2026-12-29T02:50:00Z chat.shape delta.presentation {secret:string}",
            "2026-12-29T02:50:00Z secret.thing ok",
            "2026-12-29T02:50:00Z call the secret words",
        )
        watch = listOf(
            "chat.watch user main chat=c1 call=no open=0s",
            "chat.watch reply done main chat=c1 call=no open=4s user=4s parent=user text=yes source=secret",
            "chat.watch shape message.user {secret:string}",
            "chat.watch identity {secret:string} secret=#ffffff",
            "chat.watch notice main pictures=1 secret",
            "chat.watch auto_call no night_mode; secret words",
            "chat.watch connection failed https://secret",
        ).map { "2026-12-29T11:50:00 $it" } + listOf("secret", "2026-12-29T99:50:00 chat.watch watching", "")
        timeline = listOf("agent secret text=ja length=8 emoji=no", "something secret").map { "2026-12-29T11:50:00.500 timeline $it" }
        audio = listOf("gap=80ms wifi=-50dBm/5180MHz ssid=secret", "gap=80ms wifi=my secret").map { "2026-12-29T11:50:00.500 audio $it" }
        for (kind in DeviceLog.Kind.entries.map { it.id } + "all") {
            val answer = read("kind" to kind)
            assertEquals(kind, emptyList<String>(), answer.entries())
            assertTrue(answer.getString("note").startsWith("Nothing is recorded"))
        }
    }

    @Test fun eachKindGivesItsOwnLines() {
        results = listOf("control registered", "call wake", "call idle_timeout", "echo_muse.media.play ok", "axis http_401").map { "2026-12-29T02:50:00Z $it" }
        watch = listOf(
            "watching", "connection open", "connection failed IOException", "connection ended AUTH_REJECTED after=75s",
            "subscribed main", "subscription failed selected IOException",
        ).map { "2026-12-29T11:50:01 chat.watch $it" }
        timeline = listOf(
            "screen LISTENING", "ready sound played after 812ms dialing=640ms unsent=0ms", "notice question end, tail=true mic=42",
            "notice answer after 900ms rms=300", "response start",
        ).map { "2026-12-29T11:50:02.500 timeline $it" }
        audio = listOf(
            "gap=180ms queued=0ms noAudio=200ms noVideo=190ms decode=12ms timer=3ms wifi=-50dBm/5180MHz bluetoothMusic=false transparency=0",
            "end gaps=1 longest=180ms transport=udp audio=900 reordered=0 undecodable=0",
        ).map { "2026-12-29T11:50:03.500 audio $it" }
        val sizes = mapOf("notices" to 0, "calls" to 2, "audio" to 2, "connection" to 7, "commands" to 1, "disasters" to 1, "timeline" to 5, "all" to 13, "" to 13)
        for ((kind, size) in sizes) assertEquals(kind, size, read("kind" to kind).entries().size)
    }

    @Test fun timeAndNumberCanBeLimited() {
        watch = (0..59).map { "2026-12-29T11:%02d:30 chat.watch connection open".format(it) }
        val newest = read("limit" to 2)
        assertEquals(listOf("2026-12-29T11:58:30 connection: connection open", "2026-12-29T11:59:30 connection: connection open"), newest.entries())
        assertEquals(58, newest.getInt("older_left_out"))
        val earlier = read("until" to "2026-12-29T11:10", "minutes" to 2)
        assertEquals(listOf("2026-12-29T11:09:30", "2026-12-29T11:10:30"), earlier.entries().map { it.substringBefore(' ') })
        assertEquals("Out of range", 1, read("limit" to -5).entries().size)
        assertEquals("2026-12-29T07:00", newest.getString("app_started"))
    }

    @Test fun aWrongRequestGetsAnExplanation() {
        for (answer in listOf(read("kind" to "secrets"), read("until" to "yesterday"))) {
            assertFalse(answer.getBoolean("read"))
            assertTrue(answer.getString("message").contains("must be"))
        }
    }

    /** The lines of the parts that write them, so that a change of their form is noticed. */
    @Test fun readsWhatTheAppWrites() {
        CallTimeline.record("screen IDLE")
        CallTimeline.audio("end gaps=0 longest=0ms")
        CallDiagnostics.record("call", "manual")
        val real = LocalDateTime.now()
        val room = RoomNoise().apply { for (ms in 80L..3_200L step 80) hear(if (ms in 800..960 || ms in 2_400..2_480) 300 else 30, 80, ms) }
        val noise = "auto_call no night_mode; ${room.describe(3_200)}"
        assertTrue(noise, "loud_ms=" in noise)
        val file = ChatWatchLog({ null }).apply { add(noise) }
        val log = DeviceLog(watch = file::snapshot, appStarted = { real })
        for ((kind, line) in listOf("timeline" to "screen IDLE", "audio" to "end gaps=0 longest=0ms", "calls" to "call manual", "notices" to noise)) {
            val lines = log.read(JSONObject().put("kind", kind).put("minutes", 5)).entries()
            assertTrue("$kind $lines", lines.any { it.endsWith("$kind: $line") })
        }
    }
}
