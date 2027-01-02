package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import org.json.JSONArray
import org.json.JSONObject
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Lets Muse read what the device did, to answer questions such as why a notice started no call.
 * The answer leaves the device, so only lines of a known form pass, and everything else stays out.
 */
internal class DeviceLog(
    private val results: () -> List<String> = CallDiagnostics::snapshot,
    private val watch: () -> List<String>,
    private val timeline: () -> List<String> = CallTimeline::snapshot,
    private val audio: () -> List<String> = CallTimeline::audioSnapshot,
    /** The lines of [ResourceHistory]. */
    private val resources: () -> List<String> = { emptyList() },
    /** When the app started. Most records are kept in memory only. */
    private val appStarted: () -> LocalDateTime,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> LocalDateTime = LocalDateTime::now,
) {
    enum class Kind(val help: String) {
        NOTICES(
            "chat.notice and notice.offer tell what happened to messages you sent on your own. auto_call tells whether such a message started a call. " +
                "After no comes the reason. room is the sound before it. The user sets for how many seconds it has to be quiet (quiet_for, 30 if missing): noises_ms is the length of each noise, loud_ms their total, " +
                "and median and max are levels, where limit and above counts as noise. ongoing=true means a lower sound that went on, such as a television, with a median from ongoing_from on (a setting of the user), and ongoing_ago how many seconds ago it was last there. seconds under quiet_for means that the device had not listened long enough.",
        ),
        CALLS(
            "The first word after call tells how it started: wake (wake word), manual (tap), notice or briefing (by the device), muse (by you). The later ones tell how it went on and ended: " +
                "idle_timeout (nobody spoke), no_speech, farewell or completed (goodbye), muse_end (you used echo_muse.call.end), user_hangup or back_button (by hand), remote_stop or remote_end (by Muse), overall_timeout (15 minutes), failed.",
        ),
        AUDIO(
            "gap: your voice ran out for that long. noAudio and noVideo: how long the network brought nothing. decode and timer: how long the device was busy. " +
                "end closes a call with the number of gaps. A bad sound without gaps leaves no record.",
        ),
        CONNECTION("The connections of the device to Muse. Short interruptions are normal."),
        COMMANDS("Commands you called and their results."),
        DISASTERS("Reports on disasters, among them the cards of news flashes and earthquakes (card.arrival), and the connection to their source (axis). news_call and quake_call tell whether a news flash or an earthquake started a call, and after no comes the reason, as for auto_call. Neither the place nor the content is recorded."),
        RESOURCES("start: the app started, and when it was installed. after tells how it ended before: app_update, device_restart, stopped_by_hand, crash, native_crash, not_responding (it hung), low_memory or killed, and memory what it used then. " +
            "rising: something grew all the time for a day, by how much, so something may not be released (memory leak). low_memory: the device ran short of memory. over ends either."),
        TIMELINE("Each step within calls."),
        ;

        val id = name.lowercase()
    }

    private class Entry(val at: LocalDateTime, val kind: Kind, val text: String)

    fun command(allowed: () -> Unit) = Command(
        name = COMMAND,
        description = "Read the operation log (動作の記録, ログ) of this Echo Show: what it did and when. " +
            "Use it when the user asks why this device did or did not do something, for example \"why did that message not start a call?\", " +
            "\"さっきのお知らせで会話が始まらなかったのはなぜ\", \"通話が切れたのはなぜ\" or \"音が途切れた\". Do not call it otherwise. " +
            "Pick the kind that fits, and give minutes and until if the user names a time. For how things are now, use ${AutoCalls.STATUS} or echo_muse.health. " +
            "Then tell the user the reason in one or two plain sentences, without the names used in the log. " +
            "Say only what the entries show. If they do not show the reason, say that you do not know, and mark a guess as a guess. " +
            "The log only has times, results and measurements: no words of messages or talks, no sound, names, places or addresses. It cannot be changed.",
        optional = mapOf(
            "kind" to Parameter(
                JsonType.STRING,
                "\"notices\" for messages you sent on your own and whether they started a call (自動会話), \"calls\" for how calls started and ended, " +
                    "\"audio\" for breaks in the sound of calls, \"connection\", \"commands\", \"disasters\", \"resources\" for starts and crashes of the app and for growing memory, \"timeline\" for each step within calls, " +
                    "or \"all\" for everything but timeline. \"all\" if left out.",
            ),
            "minutes" to Parameter(JsonType.INTEGER, "How many minutes back from until, from 1 to $MAX_MINUTES. $DEFAULT_MINUTES if left out."),
            "until" to Parameter(JsonType.STRING, "End of the time to read, in the local time of the device, such as \"2026-01-31T21:30\". Now if left out."),
            "limit" to Parameter(JsonType.INTEGER, "Most entries to return, from 1 to $MAX_ENTRIES. The newest are kept. $DEFAULT_ENTRIES if left out."),
        ),
    ) { args ->
        try {
            allowed()
        } catch (e: CommandFailure) {
            CallDiagnostics.record(COMMAND, e.code)
            throw e
        }
        // Read first, so that this request is not part of its own answer.
        read(args).also { CallDiagnostics.record(COMMAND, if (it.has("entries")) "ok" else "bad_params") }
    }

    fun read(args: JSONObject): JSONObject {
        val now = clock().truncatedTo(ChronoUnit.SECONDS)
        val name = args.optString("kind").trim().lowercase().ifEmpty { ALL }
        val kinds = if (name == ALL) Kind.entries - Kind.TIMELINE else Kind.entries.filter { it.id == name }
        // Muse gets no reason with a failure, and it can do better with one.
        if (kinds.isEmpty()) return problem("kind must be one of " + (Kind.entries.map { it.id } + ALL).joinToString(), now)
        val end = args.optString("until").trim().let { text ->
            if (text.isEmpty()) now
            else try {
                // A time without seconds covers its whole minute.
                LocalDateTime.parse(text).let { if (text.length <= MINUTE_LENGTH) it.plusSeconds(59) else it }
            } catch (_: DateTimeException) {
                return problem("until must be a local time such as \"${now.truncatedTo(ChronoUnit.MINUTES)}\"", now)
            }
        }
        val start = end.minusMinutes(args.optInt("minutes", DEFAULT_MINUTES).coerceIn(1, MAX_MINUTES).toLong())
        val limit = args.optInt("limit", DEFAULT_ENTRIES).coerceIn(1, MAX_ENTRIES)

        val found = entries().filter { it.kind in kinds && it.at >= start && it.at.truncatedTo(ChronoUnit.SECONDS) <= end }.sortedBy { it.at }
        val shown = found.takeLast(limit)
        val result = JSONObject().put("now", "$now").put("from", "$start").put("until", "$end")
            .put("app_started", "${appStarted().truncatedTo(ChronoUnit.SECONDS)}")
            .put("entries", JSONArray(shown.map { "${it.at.truncatedTo(ChronoUnit.SECONDS)} ${it.kind.id}: ${it.text}" }))
            .put("older_left_out", found.size - shown.size)
        if (shown.isEmpty()) result.put("note", EMPTY)
        else result.put("help", JSONObject().apply { shown.map { it.kind }.distinct().forEach { put(it.id, it.help) } })
        return result
    }

    private fun problem(message: String, now: LocalDateTime) = JSONObject().put("read", false).put("message", message).put("now", "$now")

    private fun entries(): List<Entry> =
        results().mapNotNull { line ->
            entry(line) { text -> kindOfResult(text) }
        } + watch().mapNotNull { line ->
            entry(line, ChatWatchLog.TAG) { text -> watchForms.firstOrNull { it.first.matches(text) }?.second }
        } + timeline().mapNotNull { line ->
            entry(line, CallTimeline.TAG) { text -> Kind.TIMELINE.takeIf { timelineForm.matches(text) } }
        } + audio().mapNotNull { line ->
            entry(line, CallTimeline.AUDIO_TAG) { text -> Kind.AUDIO.takeIf { audioForm.matches(text) } }
        } + resources().mapNotNull { line ->
            entry(line, RESOURCES_TAG) { text -> Kind.RESOURCES.takeIf { resourceForm.matches(text) } }
        }

    /** Null for a line that must stay on the device, or that is not understood. */
    private fun entry(line: String, tag: String? = null, kindOf: (String) -> Kind?): Entry? {
        val at = time(line.substringBefore(' ')) ?: return null
        var text = line.substringAfter(' ', "")
        if (tag != null) {
            if (!text.startsWith("$tag ")) return null
            text = text.removePrefix("$tag ")
        }
        return kindOf(text)?.let { Entry(at, it, text) }
    }

    private fun time(text: String): LocalDateTime? = try {
        if (text.endsWith("Z")) LocalDateTime.ofInstant(Instant.parse(text), zone()) else LocalDateTime.parse(text)
    } catch (_: DateTimeException) {
        null
    }

    companion object {
        const val COMMAND = "echo_muse.log.read"
        const val RESOURCES_TAG = "resources"
        private const val ALL = "all"
        private const val DEFAULT_MINUTES = 60
        private const val MAX_MINUTES = 7 * 24 * 60
        private const val DEFAULT_ENTRIES = 40
        private const val MAX_ENTRIES = 100
        private const val MINUTE_LENGTH = "2026-01-31T21:30".length
        private const val EMPTY = "Nothing is recorded for this. That does not prove that nothing happened: only the newest entries are kept, " +
            "and most are lost when the app starts again (app_started). Try more minutes or another kind once, and otherwise say that there is no record."

        private val resultForm = Regex("([a-z_]+(?:\\.[a-z_]+)*) [a-z0-9_]{1,40}")

        /** Known names only, so that a new kind of line stays on the device until someone has decided about it. */
        private fun kindOfResult(text: String): Kind? {
            val operation = resultForm.matchEntire(text)?.groupValues?.get(1) ?: return null
            return when (operation) {
                NoticeAnnouncer.OPERATION, NoticeOffer.OPERATION, "notice.picture" -> Kind.NOTICES
                "call", "chat.events", "chat.work", CallCoordinator.PICTURE, ChatPictures.OPERATION, ChatUserLines.OPERATION, ChatReplyLines.OPERATION, ContinuedTalks.OPERATION -> Kind.CALLS
                "control", ToolNews.OPERATION -> Kind.CONNECTION
                Disasters.OPERATION, EarlyWarnings.OPERATION, SqliteDisasterStore.OPERATION, BriefingOpening.OPERATION, CardArrival.OPERATION, AxisLink.OPERATION -> Kind.DISASTERS
                "sound.play", "device.guide" -> Kind.COMMANDS
                else -> Kind.COMMANDS.takeIf { operation.startsWith("echo_muse.") }
            }
        }

        /** Leaves out the messages in the chats, the field names of events and the identity of Muse. */
        private val watchForms = listOf(
            Regex("auto_call (yes|no [a-z0-9_,]+)(; room( not_heard|( [a-z_]+=[a-z0-9,]+)+))?") to Kind.NOTICES,
            Regex("(news|quake)_call (yes|no [a-z0-9_,]+)(; room( not_heard|( [a-z_]+=[a-z0-9,]+)+))?") to Kind.DISASTERS,
            Regex("notice (main|selected) pictures=\\d+") to Kind.NOTICES,
            Regex("watching|connection (open|timeout|failed [A-Za-z]+|ended [A-Za-z_]+ after=\\d+s)") to Kind.CONNECTION,
            Regex("subscribed (main|selected)|subscription (ended|timeout) (main|selected)|subscription failed (main|selected) [A-Za-z]+") to Kind.CONNECTION,
        )

        /** Leaves out what Muse says it is working on, of which the device records the length and language. */
        private val timelineForm = Regex(
            "screen [A-Z_]+|sound (start|end)|working (on|off)|working clip drawn|reply stopped|response (start|done)|picture|next picture|" +
                "ready sound (played|skipped) after -?\\d+ms dialing=\\d+ms unsent=\\d+ms|" +
                "notice question end, tail=(true|false) mic=-?\\d+|notice answer after -?\\d+ms rms=-?\\d+",
        )
        private val resourceForm = Regex("start installed=[0-9T:-]{16} after=[a-z0-9_]+( memory=\\d+MB)?|rising( [a-z]+=\\+\\d+(MB)?)+|low_memory free=(\\d+MB|unknown)|(rising|low_memory) over")
        private val audioForm = Regex(
            "(gap=\\d+ms|end)( (gaps|longest|transport|audio|reordered|undecodable|queued|noAudio|noVideo|decode|timer|wifi|bluetoothMusic|transparency)=[A-Za-z0-9/-]{0,24})+",
        )
    }
}
