package jp.nuits.echomuse.service

import android.content.Context
import android.database.DefaultDatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log

/**
 * The device can lose power at any time. The write-ahead log keeps the file whole in that case, and FULL makes
 * each change wait for the storage, so that it is not lost either. There are few changes, so the wait does not matter.
 * If the file is damaged all the same, it is deleted and begun anew. So things that should not be lost together have files of their own.
 */
internal class KeptDatabase(
    private val context: Context, private val file: String, private val version: Int,
    /** For the log. */
    private val operation: String,
    private val create: (SQLiteDatabase) -> Unit,
    /** Brings a file of an earlier version up to date, in one transaction. */
    private val upgrade: (SQLiteDatabase, from: Int) -> Unit = { _, _ -> },
    /** Runs each time that the file is opened. */
    private val opened: (SQLiteDatabase) -> Unit,
) {
    private var helper: Helper? = null

    private inner class Helper : SQLiteOpenHelper(
        context, file, version,
        SQLiteDatabase.OpenParams.Builder()
            .addOpenFlags(SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING)
            .setSynchronousMode("FULL")
            .setErrorHandler { db ->
                CallDiagnostics.record(operation, "damaged")
                // Deletes the files.
                DefaultDatabaseErrorHandler().onCorruption(db)
            }
            .build(),
    ) {
        override fun onCreate(db: SQLiteDatabase) = create(db)
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = upgrade(db, oldVersion)
    }

    private fun open(): SQLiteDatabase {
        helper?.let { return it.writableDatabase }
        var new = Helper()
        if (!sound(new)) {
            CallDiagnostics.record(operation, "damaged")
            new.close()
            context.deleteDatabase(file)
            new = Helper()
        }
        helper = new
        return new.writableDatabase.also(opened)
    }

    private fun sound(helper: Helper): Boolean = try {
        helper.writableDatabase.rawQuery("PRAGMA quick_check(1)", null).use { it.moveToFirst() && it.getString(0) == "ok" }
    } catch (e: SQLiteException) {
        Log.w(TAG, "Cannot open $file", e)
        false
    }

    /** Damage found later closes and deletes the file as well, so the second attempt starts with an empty one. */
    @Synchronized
    fun <T> use(action: (SQLiteDatabase) -> T): T = try {
        action(open())
    } catch (e: SQLiteException) {
        Log.w(TAG, "Trying $file again", e)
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

    private companion object {
        const val TAG = "EchoMuse"
    }
}
