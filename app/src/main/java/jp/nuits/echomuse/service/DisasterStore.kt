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
    fun latestQuake(): Quake?
    /** The last report on each quake since then, newest first. */
    fun quakes(since: Instant, atLeast: Shaking): List<Quake>
    /** The reports of warnings since then, newest first. */
    fun warnings(area: String, since: Instant): List<RegionWarnings>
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
                })
                put("reported", event.reported.toEpochMilli())
                put("strength", when (event) {
                    is Quake -> event.strongest.code
                    is RegionWarnings -> event.level
                    is Tsunami -> event.coasts.maxOfOrNull { it.level.code } ?: 0
                })
                put("sample", if (event.sample) 1 else 0)
                put("body", event.toJson().toString())
            }
            val new = db.insertWithOnConflict("reports", null, row, SQLiteDatabase.CONFLICT_IGNORE) != -1L
            db.setTransactionSuccessful()
            new
        } finally {
            db.endTransaction()
        }
    }

    override fun latest(subject: String): DisasterEvent? =
        read("subject = ?", arrayOf(subject), limit = 1).firstOrNull()

    override fun latestQuake(): Quake? = read("kind = '$QUAKE' AND $LAST", emptyArray(), limit = 9).filterIsInstance<Quake>().firstOrNull { !it.withdrawn }

    // Uses only the last report on each quake, because an early one can give another intensity.
    override fun quakes(since: Instant, atLeast: Shaking): List<Quake> = read(
        "kind = '$QUAKE' AND reported >= CAST(? AS INTEGER) AND strength >= CAST(? AS INTEGER) AND $LAST",
        arrayOf(since.toEpochMilli().toString(), atLeast.code.toString()),
    ).filterIsInstance<Quake>().filter { !it.withdrawn }

    override fun warnings(area: String, since: Instant): List<RegionWarnings> =
        read("subject = ? AND reported >= CAST(? AS INTEGER)", arrayOf("warnings:$area", since.toEpochMilli().toString())).filterIsInstance<RegionWarnings>()

    override fun clearSamples() = use { db -> db.delete("reports", "sample = 1", null) }.let {}

    /** The arguments arrive as text, so [where] has to cast those that are numbers. */
    private fun read(where: String, args: Array<String>, limit: Int = MAX_ROWS): List<DisasterEvent> = use { db ->
        db.rawQuery("SELECT kind, body FROM reports WHERE $where ORDER BY reported DESC, id DESC LIMIT $limit", args).use { rows ->
            generateSequence { if (rows.moveToNext()) rows.getString(0) to JSONObject(rows.getString(1)) else null }
                .map { (kind, body) -> 
                    when (kind) {
                        QUAKE -> Quake.fromJson(body)
                        TSUNAMI -> Tsunami.fromJson(body)
                        else -> RegionWarnings.fromJson(body)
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
        /** Leaves only the last report on each subject. */
        private const val LAST = "NOT EXISTS (SELECT 1 FROM reports later WHERE later.subject = reports.subject AND " +
            "(later.reported, later.id) > (reports.reported, reports.id))"
        private const val MAX_ROWS = 2_000
        private val KEPT = Duration.ofDays(365)
    }
}
