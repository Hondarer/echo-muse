package jp.nuits.echomuse.service

import android.content.ContentValues
import android.content.Context
import android.database.DefaultDatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import org.json.JSONObject
import java.time.Duration
import java.time.Instant

/** The reports of the last year. A copy that can be lost: the sources give the recent part again. */
internal interface DisasterStore {
    /** Returns false if the report is known already. */
    fun save(event: DisasterEvent): Boolean
    fun latest(subject: String): DisasterEvent?
    /** The last report on each of the last [count] quakes, the latest quake first. */
    fun lastQuakes(count: Int): List<Quake>
    fun latestQuake(): Quake? = lastQuakes(1).firstOrNull()
    /** The last report on each quake since then, newest first. */
    fun quakes(since: Instant, atLeast: Shaking): List<Quake>
    /** The reports of warnings since then, newest first. */
    fun warnings(area: String, since: Instant): List<RegionWarnings>
    /** The last bulletin on each subject that is not over at that time. */
    fun bulletins(now: Instant): List<Bulletin>
    /** The news since then, newest first. */
    fun news(since: Instant): List<NewsFlash>
    /** The last report on each subject of this kind, newest first. Some of them can be over. */
    fun <T : DisasterEvent> each(type: Class<T>): List<T>
    fun clearSamples()
}

/**
 * The device can lose power at any time. The write-ahead log keeps the file whole in that case, and FULL makes
 * each report wait for the storage, so that it is not lost either. There are few reports, so the wait does not matter.
 * If the file is damaged all the same, it is deleted and begun anew.
 */
internal class SqliteDisasterStore(private val context: Context, private val clock: () -> Instant = Instant::now) : DisasterStore {
    private var helper: Helper? = null

    private class Helper(context: Context) : SQLiteOpenHelper(
        context, FILE, VERSION,
        SQLiteDatabase.OpenParams.Builder()
            .addOpenFlags(SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING)
            .setSynchronousMode("FULL")
            .setErrorHandler { db ->
                CallDiagnostics.record(OPERATION, "damaged")
                // Deletes the files.
                DefaultDatabaseErrorHandler().onCorruption(db)
            }
            .build(),
    ) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE reports (id INTEGER PRIMARY KEY, key TEXT NOT NULL UNIQUE, subject TEXT NOT NULL, kind TEXT NOT NULL, " +
                    "reported INTEGER NOT NULL, strength INTEGER NOT NULL, sample INTEGER NOT NULL, body TEXT NOT NULL)",
            )
            db.execSQL("CREATE INDEX reports_subject ON reports (subject, reported)")
            db.execSQL("CREATE INDEX reports_kind ON reports (kind, reported)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    private fun open(): SQLiteDatabase {
        helper?.let { return it.writableDatabase }
        var opened = Helper(context)
        if (!sound(opened)) {
            CallDiagnostics.record(OPERATION, "damaged")
            opened.close()
            context.deleteDatabase(FILE)
            opened = Helper(context)
        }
        helper = opened
        return opened.writableDatabase.also(::prune)
    }

    private fun sound(helper: Helper): Boolean = try {
        helper.writableDatabase.rawQuery("PRAGMA quick_check(1)", null).use { it.moveToFirst() && it.getString(0) == "ok" }
    } catch (e: SQLiteException) {
        Log.w(TAG, "Cannot open the disaster reports", e)
        false
    }

    /** Damage found later closes and deletes the file as well, so the second attempt starts with an empty one. */
    @Synchronized
    private fun <T> use(action: (SQLiteDatabase) -> T): T = try {
        action(open())
    } catch (e: SQLiteException) {
        Log.w(TAG, "Trying the disaster reports again", e)
        close()
        action(open())
    }

    @Synchronized
    fun close() {
        try {
            helper?.close()
        } catch (_: SQLiteException) {
        }
        helper = null
    }

    override fun save(event: DisasterEvent): Boolean = use { db ->
        db.beginTransaction()
        try {
            // Real reports must not stand beside samples.
            if (!event.sample) db.delete("reports", "sample = 1", null)
            val row = ContentValues().apply {
                put("key", event.key)
                put("subject", event.subject)
                put("kind", when (event) {
                    is Quake -> QUAKE
                    is RegionWarnings -> WARNINGS
                    is Tsunami -> TSUNAMI
                    is Outlook -> OUTLOOK
                    is WeekForecast -> FORECAST
                    is Volcanoes -> VOLCANOES
                    is Bulletin -> BULLETIN
                    is NewsFlash -> NEWS
                    is GreatQuake, is LongShaking, is Typhoon, is StormChance, is RiverFlood, is HeatAlert -> HAZARDS.getValue(event.javaClass).first
                })
                put("reported", event.reported.toEpochMilli())
                put("strength", when (event) {
                    is Quake -> event.strongest.code
                    is RegionWarnings -> event.level
                    is Tsunami -> event.coasts.maxOfOrNull { it.level.code } ?: 0
                    is Outlook, is WeekForecast, is Volcanoes, is Bulletin, is NewsFlash, is GreatQuake, is LongShaking, is Typhoon, is StormChance, is HeatAlert -> 0
                    is RiverFlood -> event.level
                })
                put("sample", if (event.sample) 1 else 0)
                put("body", event.toJson().toString())
            }
            val new = db.insertWithOnConflict("reports", null, row, SQLiteDatabase.CONFLICT_IGNORE) != -1L
            // Of these only the last one is of use, and there are many.
            when (event) {
                is Outlook, is WeekForecast, is Volcanoes, is Typhoon, is StormChance, is RiverFlood -> if (new) db.delete(
                    "reports", "subject = ? AND key != ? AND sample = ${if (event.sample) 1 else 0} AND reported <= ${event.reported.toEpochMilli()}", arrayOf(event.subject, event.key),
                )
                is NewsFlash -> db.delete("reports", "kind = '$NEWS' AND reported < ${clock().minus(NewsFlash.KEPT).toEpochMilli()}", null)
                else -> Unit
            }
            db.setTransactionSuccessful()
            new
        } finally {
            db.endTransaction()
        }
    }

    override fun latest(subject: String): DisasterEvent? =
        read("subject = ?", arrayOf(subject), limit = 1).firstOrNull()

    // An earlier quake can get another report after a later one, so a few more are read and sorted by when they happened.
    override fun lastQuakes(count: Int): List<Quake> = read("kind = '$QUAKE' AND $LAST", emptyArray(), limit = count + SPARE_QUAKES)
        .filterIsInstance<Quake>().filter { !it.withdrawn }.sortedByDescending { it.occurred }.take(count)

    // Uses only the last report on each quake, because an early one can give another intensity.
    override fun quakes(since: Instant, atLeast: Shaking): List<Quake> = read(
        "kind = '$QUAKE' AND reported >= CAST(? AS INTEGER) AND strength >= CAST(? AS INTEGER) AND $LAST",
        arrayOf(since.toEpochMilli().toString(), atLeast.code.toString()),
    ).filterIsInstance<Quake>().filter { !it.withdrawn }

    override fun warnings(area: String, since: Instant): List<RegionWarnings> =
        read("subject = ? AND reported >= CAST(? AS INTEGER)", arrayOf("warnings:$area", since.toEpochMilli().toString())).filterIsInstance<RegionWarnings>()

    override fun bulletins(now: Instant): List<Bulletin> =
        read("kind = '$BULLETIN' AND $LAST", emptyArray(), limit = 20).filterIsInstance<Bulletin>().filter { it.until > now }

    override fun news(since: Instant): List<NewsFlash> =
        read("kind = '$NEWS' AND reported >= CAST(? AS INTEGER)", arrayOf(since.toEpochMilli().toString()), limit = 50).filterIsInstance<NewsFlash>()

    override fun <T : DisasterEvent> each(type: Class<T>): List<T> =
        read("kind = ? AND $LAST", arrayOf(HAZARDS.getValue(type).first), limit = 50).filterIsInstance(type)

    override fun clearSamples() = use { db -> db.delete("reports", "sample = 1", null) }.let {}

    /** The arguments arrive as text, so [where] has to cast those that are numbers. */
    private fun read(where: String, args: Array<String>, limit: Int = MAX_ROWS): List<DisasterEvent> = use { db ->
        db.rawQuery("SELECT kind, body FROM reports WHERE $where ORDER BY reported DESC, id DESC LIMIT $limit", args).use { rows ->
            generateSequence { if (rows.moveToNext()) rows.getString(0) to JSONObject(rows.getString(1)) else null }
                .map { (kind, body) ->
                    when (kind) {
                        QUAKE -> Quake.fromJson(body)
                        TSUNAMI -> Tsunami.fromJson(body)
                        OUTLOOK -> Outlook.fromJson(body)
                        FORECAST -> WeekForecast.fromJson(body)
                        VOLCANOES -> Volcanoes.fromJson(body)
                        BULLETIN -> Bulletin.fromJson(body)
                        NEWS -> NewsFlash.fromJson(body)
                        WARNINGS -> RegionWarnings.fromJson(body)
                        else -> HAZARDS.values.first { it.first == kind }.second(body)
                    }
                }
                .toList()
        }
    }

    private fun prune(db: SQLiteDatabase) {
        db.delete("reports", "reported < ${clock().minus(KEPT).toEpochMilli()}", null)
    }

    companion object {
        const val OPERATION = "disaster.store"
        const val FILE = "disasters.db"
        private const val TAG = "EchoMuse"
        private const val VERSION = 1
        private const val QUAKE = "quake"
        private const val WARNINGS = "warnings"
        private const val TSUNAMI = "tsunami"
        private const val OUTLOOK = "outlook"
        private const val FORECAST = "forecast"
        private const val VOLCANOES = "volcanoes"
        private const val BULLETIN = "bulletin"
        private const val NEWS = "news"
        private val HAZARDS: Map<Class<out DisasterEvent>, Pair<String, (JSONObject) -> DisasterEvent>> = mapOf(
            GreatQuake::class.java to ("great_quake" to GreatQuake::fromJson),
            LongShaking::class.java to ("long_shaking" to LongShaking::fromJson),
            Typhoon::class.java to ("typhoon" to Typhoon::fromJson),
            StormChance::class.java to ("storm" to StormChance::fromJson),
            RiverFlood::class.java to ("river" to RiverFlood::fromJson),
            HeatAlert::class.java to ("heat" to HeatAlert::fromJson),
        )
        /** Leaves only the last report on each subject. */
        private const val LAST = "NOT EXISTS (SELECT 1 FROM reports later WHERE later.subject = reports.subject AND " +
            "(later.reported, later.id) > (reports.reported, reports.id))"
        /** Room for reports that were taken back or came out of order. */
        private const val SPARE_QUAKES = 10
        private const val MAX_ROWS = 2_000
        private val KEPT = Duration.ofDays(365)
    }
}
