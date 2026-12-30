package jp.nuits.echomuse.service

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.LinkSession
import jp.nuits.muse.protocol.Parameter
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/**
 * How bright and how loud it was around the device, one record for every [STEP_SECONDS], kept for [KEEP_HOURS] hours.
 * It has levels only, never sound, and stays on the device until Muse asks for it.
 */
internal class RoomHistory(private val file: () -> File?, private val zone: () -> ZoneId = ZoneId::systemDefault) {
    /** The raw values of the light sensor and the levels of [RoomNoise]. Null where nothing could be measured. [at] is the start in epoch seconds. */
    data class Record(
        val at: Long, val lux: Double?, val luxMin: Double?, val luxMax: Double?,
        val median: Int?, val max: Int?, val loudMs: Long, val heardMs: Long,
    ) {
        /** Share of the time with noise such as speech, from 0 to 100. */
        val noisePercent get() = if (heardMs > 0) (loudMs * 100.0 / heardMs).coerceAtMost(100.0) else null
    }

    /** [points] are [stepSeconds] apart, without those for which there is no record. */
    class Trend(val from: Long, val until: Long, val stepSeconds: Long, val points: List<Record>)

    private val records = ArrayDeque<Record>()
    private var loaded = false
    private var appended = 0
    private var bucket = 0L
    private val lux = mutableListOf<Float>()
    private val heard = mutableListOf<RoomNoise.Reading>()

    /** Call every [SAMPLE_MS]. */
    @Synchronized
    fun sample(now: Instant, light: Float?, sound: RoomNoise.Reading?) {
        val start = Math.floorDiv(now.epochSecond, STEP_SECONDS) * STEP_SECONDS
        if (start != bucket) {
            current()?.let(::add)
            bucket = start
            lux.clear()
            heard.clear()
        }
        light?.let(lux::add)
        sound?.let(heard::add)
    }

    private fun current(): Record? {
        if (lux.isEmpty() && heard.isEmpty()) return null
        return Record(
            bucket, lux.takeIf { it.isNotEmpty() }?.average(), lux.minOrNull()?.toDouble(), lux.maxOrNull()?.toDouble(),
            middle(heard.map { it.median }), heard.maxOfOrNull { it.max },
            heard.sumOf { it.loudMs.toLong() }, heard.sumOf { it.seconds * 1_000L },
        )
    }

    private fun add(record: Record) {
        load()
        records.addLast(record)
        val oldest = record.at - KEEP_HOURS * 3_600L
        records.removeAll { it.at < oldest }
        val target = file() ?: return
        try {
            // Mostly one line is added. Once a day the file is written anew without what is too old.
            if (appended++ < DAY_RECORDS) target.appendText(line(record) + "\n") else rewrite(target)
        } catch (e: IOException) {
            Log.w("EchoMuse", "The room history was not saved: ${e.message}")
        }
    }

    private fun rewrite(target: File) {
        val fresh = File(target.path + ".new")
        fresh.writeText(records.joinToString("") { line(it) + "\n" })
        // File.renameTo does not replace a file on Windows, where the tests run too.
        Files.move(fresh.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        appended = 0
    }

    private fun load() {
        if (loaded) return
        val saved = file() ?: return
        loaded = true
        try {
            // A power cut can leave half a line at the end.
            if (saved.isFile) {
                val text = saved.readText()
                text.lineSequence().mapNotNull(::parse).forEach(records::addLast)
                if (text.isNotEmpty() && !text.endsWith("\n")) rewrite(saved)
            }
        } catch (e: IOException) {
            Log.w("EchoMuse", "The room history was not read: ${e.message}")
        }
    }

    /** When the oldest record began, in epoch seconds. */
    @Synchronized
    fun since(): Long? {
        load()
        return (records.asSequence() + listOfNotNull(current())).minOfOrNull { it.at }
    }

    /** The time before [until] in steps that are long enough for at most [MAX_POINTS] points. */
    @Synchronized
    fun trend(until: Instant, hours: Int): Trend {
        load()
        val length = hours * 3_600L
        val step = STEPS.first { length / it <= MAX_POINTS }
        // Steps begin at round local times.
        val offset = zone().rules.getOffset(until).totalSeconds
        fun round(at: Long) = Math.floorDiv(at + offset, step) * step - offset
        val from = round(until.epochSecond - length + step - 1)
        val points = (records + listOfNotNull(current())).filter { it.at >= from && it.at <= until.epochSecond }
            .groupBy { round(it.at) }.toSortedMap().map { (at, all) -> merge(at, all) }
        return Trend(from, until.epochSecond, step, points)
    }

    private fun merge(at: Long, all: List<Record>) = Record(
        at, all.mapNotNull { it.lux }.takeIf { it.isNotEmpty() }?.average(), all.mapNotNull { it.luxMin }.minOrNull(), all.mapNotNull { it.luxMax }.maxOrNull(),
        middle(all.mapNotNull { it.median }), all.mapNotNull { it.max }.maxOrNull(), all.sumOf { it.loudMs }, all.sumOf { it.heardMs },
    )

    companion object {
        const val COMMAND = "echo_muse.sensors.history"
        const val FILE = "room-history.csv"
        const val SAMPLE_MS = RoomNoise.WINDOW_MS
        const val STEP_SECONDS = 300L
        const val KEEP_HOURS = 48
        const val MAX_POINTS = 96
        private const val DAY_RECORDS = 288
        private const val DIR = "workspace/devices/sensors/echo-show-"
        /** 5, 10, 15 and 30 minutes. */
        private val STEPS = listOf(300L, 600L, 900L, 1_800L)
        private val FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

        private fun middle(values: List<Int>) = values.sorted().let { it.getOrNull(it.size / 2) }

        private fun short(value: Double?) = value?.let { (it * 10).roundToInt() / 10.0 }

        private fun level(value: Double?) = value?.let { RoomSensors.level(it).roundToInt() }

        fun line(r: Record) = listOf(r.at, short(r.lux), short(r.luxMin), short(r.luxMax), r.median, r.max, r.loudMs, r.heardMs)
            .joinToString(",") { it?.toString().orEmpty() }

        fun parse(line: String): Record? {
            val f = line.split(',')
            if (f.size != 8) return null
            return Record(
                f[0].toLongOrNull() ?: return null, f[1].toDoubleOrNull(), f[2].toDoubleOrNull(), f[3].toDoubleOrNull(),
                f[4].toIntOrNull(), f[5].toIntOrNull(), f[6].toLongOrNull() ?: return null, f[7].toLongOrNull() ?: return null,
            )
        }

        fun describe(trend: Trend, since: Long?, zone: ZoneId): JSONObject {
            fun local(at: Long) = LocalDateTime.ofInstant(Instant.ofEpochSecond(at), zone).truncatedTo(ChronoUnit.MINUTES).toString()
            val result = JSONObject().put("from", local(trend.from)).put("until", local(trend.until)).put("step_minutes", trend.stepSeconds / 60)
                .put("recorded_since", since?.let(::local) ?: JSONObject.NULL)
                .put("columns", JSONArray(listOf("start", "light_level", "light_level_min", "light_level_max", "sound_median", "sound_max", "noise_percent")))
                .put("light_unit", RoomSensors.LIGHT_UNIT)
                .put("points", JSONArray(trend.points.map { p ->
                    JSONArray(listOf(local(p.at), level(p.lux), level(p.luxMin), level(p.luxMax), p.median, p.max, short(p.noisePercent)).map { it ?: JSONObject.NULL })
                }))
            if (trend.points.isEmpty()) result.put("note", "Nothing is recorded for this time. The device has records from recorded_since on.")
            return result
        }

        fun command(
            session: LinkSession,
            allowed: () -> Unit,
            history: () -> RoomHistory,
            /** The second value is true for a picture of the chat. */
            draw: (Trend, Boolean) -> Drawable?,
            /** Shows the graph in a call. Returns false without one. */
            show: (Drawable) -> Boolean,
            clock: () -> Instant = Instant::now,
            zone: () -> ZoneId = ZoneId::systemDefault,
        ) = Command(
            name = COMMAND,
            description = "Read how the brightness (明るさ) and the sound level (周囲の音量) around this Echo Show changed over time (推移, 変化, グラフ), up to $KEEP_HOURS hours back. " +
                "Use it when the user asks for example \"今日の部屋の明るさの変化は?\", \"昨日の夜はうるさかった?\" or \"when did the light go off?\". For the present values, use ${RoomSensors.COMMAND}. " +
                "points has one row for each step, named by columns. start is local time and null means not measured. light_level is the mean brightness as a level (レベル) from 0 (dark) to 100 (bright daylight), NOT lux or percent. " +
                "sound_median and sound_max are microphone levels, NOT decibels, and noise_percent is the share of the time with noise such as speech. " +
                "A step without a row has no record: the device was off. The sound is not measured during calls and while the microphone is off. " +
                "Tell the user the main changes with their times in one to three plain sentences, not the list. Mark conclusions, such as whether someone was at home, as guesses. " +
                "The device also draws a graph: in a call it is on the screen (`graph_shown`), so do not post it. From the chat, follow `do`.",
            optional = mapOf(
                "hours" to Parameter(JsonType.INTEGER, "How many hours back from until, from 1 to $KEEP_HOURS. 24 if left out."),
                "until" to Parameter(JsonType.STRING, "End of the time to read, in the local time of the device, such as \"2026-01-31T21:30\". Now if left out."),
                "graph" to Parameter(JsonType.BOOLEAN, "false to leave out the graph. true if left out."),
            ),
            timeoutMs = 60_000L,
        ) { args ->
            allowed()
            val now = clock()
            val until = try {
                args.optString("until").trim().ifEmpty { null }?.let { LocalDateTime.parse(it).atZone(zone()).toInstant() }?.coerceAtMost(now) ?: now
            } catch (_: DateTimeException) {
                return@Command JSONObject().put("read", false).put("message", "until must be a local time such as \"2026-01-31T21:30\"")
            }
            val trend = history().trend(until, args.optInt("hours", 24).coerceIn(1, KEEP_HOURS))
            val result = describe(trend, history().since(), zone())
            if (trend.points.isEmpty() || !args.optBoolean("graph", true)) return@Command result
            val shown = show(draw(trend, false) ?: return@Command result)
            result.put("graph_shown", shown)
            if (!shown) try {
                val graph = draw(trend, true)
                val name = DIR + FILE_TIME.format(LocalDateTime.ofInstant(now, zone())) + ".png"
                result.put("graph_path", MuseFiles.upload(session, name, "image/png", png((graph as BitmapDrawable).bitmap)))
                    .put("do", "Post the picture at `graph_path` in this chat, together with your answer.")
            } catch (e: CommandFailure) {
                // The numbers are enough to answer.
                CallDiagnostics.record(COMMAND, e.code)
            }
            result
        }

        private fun png(picture: Bitmap): ByteArray =
            ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }
}
