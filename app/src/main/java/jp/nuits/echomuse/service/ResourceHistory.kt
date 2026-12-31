package jp.nuits.echomuse.service

import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId

/**
 * What the app and the device use, one record for every [STEP_SECONDS], kept for [KEEP_DAYS] days, to find what grows without end.
 * It has numbers and times only, and stays on the device until Muse asks for it.
 */
internal class ResourceHistory(private val file: () -> File?, private val zone: () -> ZoneId = ZoneId::systemDefault) {
    /**
     * Null where nothing could be measured. [at] and [started], the start of the app, are in epoch seconds. Memory is in KB.
     * [own] is the memory that only the app uses, also what is compressed. [java], [native] and [graphics] are not measured in calls.
     */
    data class Record(
        val at: Long, val started: Long, val own: Long? = null, val java: Long? = null, val native: Long? = null, val graphics: Long? = null,
        val threads: Int? = null, val files: Int? = null,
        /** Percent of all cores. */
        val cpu: Double? = null,
        val free: Long? = null, val storage: Long? = null, val celsius: Double? = null,
        /** There was a call or music since the last record. */
        val busy: Boolean = false,
    )

    /** Something that happened, such as a start of the app, in words of [DeviceLog]. */
    data class Event(val at: Long, val text: String)

    /** [points] are [stepSeconds] apart, without those for which there is no record. [starts] are the starts of the app in between. */
    class Trend(val from: Long, val until: Long, val stepSeconds: Long, val points: List<Record>, val starts: List<Long>)

    /** What is watched for growth, and by how much it may grow in a day. */
    enum class Measure(val limit: Double, val of: (Record) -> Double?) {
        MEMORY(20.0 * 1024, { it.own?.toDouble() }),
        GRAPHICS(20.0 * 1024, { it.graphics?.toDouble() }),
        THREADS(20.0, { it.threads?.toDouble() }),
        FILES(50.0, { it.files?.toDouble() }),
        ;

        /** In KB. */
        val memory get() = this == MEMORY || this == GRAPHICS
    }

    /**
     * [lows] has the lowest values of each [PART_SECONDS] of the last day while the device was idle, and is empty if that is not known yet.
     * Then [wait] tells for how many seconds the app has to go on, or 0 if it only was not idle for long enough.
     */
    class Verdict(val lows: Map<Measure, List<Double>>, val wait: Long, val from: Long) {
        val known get() = lows.isNotEmpty()
        val growth = lows.mapValues { (_, all) -> all.last() - all.first() }
        val rising = lows.filter { (measure, all) -> all.zipWithNext().all { (a, b) -> b > a } && growth.getValue(measure) > measure.limit }.keys
    }

    /** Those of the running app, for the last day. */
    private val recent = ArrayDeque<Record>()
    private var appended = DAY_RECORDS
    private var rising = emptySet<Measure>()
    private var low = false

    @Synchronized
    fun add(record: Record, lowMemory: Boolean = false) {
        recent.addLast(record)
        while (recent.first().at < record.at - DAY_SECONDS) recent.removeFirst()
        append(line(record), record.at)
        if (lowMemory != low) note(record.at, if (lowMemory) "low_memory free=${mb(record.free)}" else "low_memory over")
        low = lowMemory
        val verdict = judge(recent, record.started, record.at)
        if (verdict.known && verdict.rising != rising) {
            note(record.at, if (verdict.rising.isEmpty()) "rising over" else "rising" + verdict.rising.joinToString("") { " ${it.name.lowercase()}=+${amount(it, verdict.growth.getValue(it))}" })
            rising = verdict.rising
        }
    }

    @Synchronized
    fun note(at: Long, text: String) = append("$EVENT,$at,$text", at)

    private fun append(line: String, now: Long) {
        val target = file() ?: return
        try {
            // Mostly one line is added. Once a day, and when the app has started, the file is written anew without what is too old.
            if (appended >= DAY_RECORDS) {
                val oldest = now - KEEP_DAYS * DAY_SECONDS
                val kept = lines().filter { text -> (parse(text)?.at ?: event(text)?.at)?.let { it >= oldest } == true }
                val fresh = File(target.path + ".new")
                fresh.writeText((kept + line).joinToString("") { it + "\n" })
                // File.renameTo does not replace a file on Windows, where the tests run too.
                Files.move(fresh.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                appended = 0
            } else target.appendText(line + "\n")
            appended++
        } catch (e: IOException) {
            Log.w("EchoMuse", "The resource history was not saved: ${e.message}")
        }
    }

    /** The file is read only when someone asks, so that it takes no memory. */
    private fun lines(): List<String> = try {
        file()?.takeIf { it.isFile }?.readLines().orEmpty()
    } catch (e: IOException) {
        Log.w("EchoMuse", "The resource history was not read: ${e.message}")
        emptyList()
    }

    @Synchronized
    fun latest(): Record? = recent.lastOrNull()

    @Synchronized
    fun verdict(): Verdict? = recent.lastOrNull()?.let { judge(recent, it.started, it.at) }

    @Synchronized
    fun events(): List<Event> = lines().mapNotNull(::event)

    /** The time before [until] in steps that are long enough for at most [MAX_POINTS] points. */
    @Synchronized
    fun trend(until: Instant, hours: Int): Trend {
        val length = hours * 3_600L
        val step = STEPS.first { length / it <= MAX_POINTS }
        // Steps begin at round local times.
        val offset = zone().rules.getOffset(until).totalSeconds
        fun round(at: Long) = Math.floorDiv(at + offset, step) * step - offset
        val from = round(until.epochSecond - length + step - 1)
        val all = lines()
        val points = all.mapNotNull(::parse).filter { it.at >= from && it.at <= until.epochSecond }
            .groupBy { round(it.at) }.toSortedMap().map { (at, some) -> merge(at, some) }
        val starts = all.mapNotNull(::event).filter { it.text.startsWith(START) && it.at in from..until.epochSecond }.map { it.at }
        return Trend(from, until.epochSecond, step, points, starts)
    }

    companion object {
        const val FILE = "resource-history.csv"
        const val STEP_SECONDS = 300L
        const val KEEP_DAYS = 14
        const val MAX_HOURS = KEEP_DAYS * 24
        const val MAX_POINTS = 96
        const val DAY_SECONDS = 86_400L
        /** The app grows while it loads what it needs. */
        const val WARM_SECONDS = 3_600L
        const val PART_SECONDS = 21_600L
        const val START = "start"
        /** A quarter of an hour, so that one odd value does not decide. */
        private const val PART_RECORDS = 3
        private const val DAY_RECORDS = 288
        private const val EVENT = "event"
        /** From 5 minutes to 4 hours. */
        private val STEPS = listOf(300L, 600L, 900L, 1_800L, 3_600L, 7_200L, 14_400L)

        /** Whether something has grown for a day, given the [records] of the app that has [started] then. Calls and music come and go, so only the idle time counts. */
        fun judge(records: Collection<Record>, started: Long, now: Long): Verdict {
            val from = now - DAY_SECONDS
            val wait = started + WARM_SECONDS - from
            if (wait > 0) return Verdict(emptyMap(), wait, from)
            val parts = records.filter { it.started == started && it.at >= from && it.at <= now && !it.busy }
                .groupBy { ((it.at - from) / PART_SECONDS).coerceAtMost(3) }
            if ((0L..3L).any { (parts[it]?.size ?: 0) < PART_RECORDS }) return Verdict(emptyMap(), 0, from)
            return Verdict(Measure.entries.mapNotNull { measure ->
                val lows = (0L..3L).mapNotNull { part -> parts.getValue(part).mapNotNull(measure.of).minOrNull() }
                if (lows.size == 4) measure to lows else null
            }.toMap(), 0, from)
        }

        private fun merge(at: Long, all: List<Record>): Record {
            fun mean(of: (Record) -> Number?) = all.mapNotNull { of(it)?.toDouble() }.takeIf { it.isNotEmpty() }?.average()
            return Record(
                at, all.last().started, mean { it.own }?.toLong(), mean { it.java }?.toLong(), mean { it.native }?.toLong(), mean { it.graphics }?.toLong(),
                mean { it.threads }?.let(Math::round)?.toInt(), mean { it.files }?.let(Math::round)?.toInt(), mean { it.cpu },
                mean { it.free }?.toLong(), mean { it.storage }?.toLong(), mean { it.celsius }, all.any { it.busy },
            )
        }

        private fun mb(kb: Long?) = if (kb == null) "unknown" else "${kb / 1024}MB"

        private fun amount(measure: Measure, value: Double) = if (measure.memory) "${(value / 1024).toInt()}MB" else "${value.toInt()}"

        private fun short(value: Double?) = value?.let { Math.round(it * 10) / 10.0 }

        fun line(r: Record) = listOf(
            r.at, r.started, r.own, r.java, r.native, r.graphics, r.threads, r.files, short(r.cpu), r.free, r.storage, short(r.celsius), if (r.busy) 1 else 0,
        ).joinToString(",") { it?.toString().orEmpty() }

        /** Null for an event, and for the half line that a power cut can leave. */
        fun parse(line: String): Record? {
            val f = line.split(',')
            if (f.size != 13 || f[12] != "0" && f[12] != "1") return null
            return Record(
                f[0].toLongOrNull() ?: return null, f[1].toLongOrNull() ?: return null, f[2].toLongOrNull(), f[3].toLongOrNull(), f[4].toLongOrNull(), f[5].toLongOrNull(),
                f[6].toIntOrNull(), f[7].toIntOrNull(), f[8].toDoubleOrNull(), f[9].toLongOrNull(), f[10].toLongOrNull(), f[11].toDoubleOrNull(), f[12] == "1",
            )
        }

        private fun event(line: String): Event? {
            val f = line.split(',', limit = 3)
            if (f.size != 3 || f[0] != EVENT) return null
            return Event(f[1].toLongOrNull() ?: return null, f[2])
        }
    }
}
