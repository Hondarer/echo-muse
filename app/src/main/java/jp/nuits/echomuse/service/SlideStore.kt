package jp.nuits.echomuse.service

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.time.Duration
import java.time.Instant

/** A slide that Muse has made, without the slide and its picture, which are only read when needed. */
internal data class SlideEntry(
    val id: String, val title: String, val madeAt: Instant,
    /** It is pinned until then (ピン止め), or null if it is one of the earlier slides. */
    val until: Instant? = null,
    /** The pinned slides take their turns in this order. Of the earlier slides, the lowest is deleted first. */
    val position: Long = 0,
    /** How long it was pinned for, in milliseconds, or [SlideStore.FOREVER]. Null if it is not pinned, or for [SlideStore.KEPT] as usual. */
    val length: Long? = null,
) {
    val forever get() = length == SlideStore.FOREVER
}

/** What a slide shows, with its picture as a PNG file. */
internal class SlideContent(
    val slide: String, val usage: String?,
    /** As it was drawn at first. */
    val png: ByteArray,
    /** The time and zone for which it was drawn, such as for the usage until then. Null for a slide of an earlier version of the app. */
    val drawnAt: String? = null,
    /** The images in it by their paths, in the size in which they are drawn. */
    val images: Map<String, ByteArray> = emptyMap(),
)

/**
 * The last slides of Muse. Each one is either pinned or earlier (see docs/slides.md for all changes between the two):
 * - At most [PINS] are pinned, each for [KEPT]. Only the user can delete a pinned slide.
 * - With the earlier ones there are at most [MAX]. Only the user, or a new slide, can delete one. A new slide deletes the one that has been an earlier slide for longest, whenever it was made.
 *
 * Every access is one transaction that first makes earlier slides of the pinned ones that are over. So nothing depends on when that happens, also if the app did not run meanwhile.
 * The order is counted and not taken from the clock, which can be wrong for a while after a start.
 *
 * A slide is drawn again each time that it is shown, as of the time at which Muse made it. So its images are kept as well, because they may be gone from the VM.
 * The picture is for the list in the settings, and for a slide that a later version of the app cannot draw any more.
 * The photos of Muse are kept in the same way, but in another file, so neither takes the room of the other. Only they can be pinned for another time than [KEPT], or without an end.
 * The slides have a file of their own, because one that is damaged begins anew, see [KeptDatabase].
 */
internal class SlideStore(context: Context, file: String = FILE, private val clock: () -> Instant = Instant::now) {
    enum class Result {
        /** It is pinned for its time from now, whether it was pinned before or not. */
        PINNED,
        NOT_FOUND,
        /** There is no room for another pinned slide, or none that may make room. */
        LIMIT,
    }

    /** Counts on whenever a slide has come, gone or changed. */
    val changes = MutableStateFlow(0L)

    private val database = KeptDatabase(context, file, VERSION, OPERATION, create = { db ->
        db.execSQL(
            "CREATE TABLE slides (number INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL UNIQUE, owner TEXT NOT NULL, title TEXT NOT NULL, slide TEXT NOT NULL, usage TEXT, " +
                "picture BLOB NOT NULL, made_at INTEGER NOT NULL, until INTEGER, position INTEGER NOT NULL)",
        )
        addSources(db)
        addLength(db)
    }, upgrade = { db, from ->
        if (from < 2) addSources(db)
        if (from < 3) addLength(db)
    }, opened = {})

    /** Since version 3. */
    private fun addLength(db: SQLiteDatabase) = db.execSQL("ALTER TABLE slides ADD COLUMN length INTEGER")

    /** Since version 2. */
    private fun addSources(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE slides ADD COLUMN drawn_at TEXT")
        db.execSQL("CREATE TABLE images (slide TEXT NOT NULL, path TEXT NOT NULL, picture BLOB NOT NULL, PRIMARY KEY (slide, path))")
        db.execSQL("CREATE TRIGGER images_go AFTER DELETE ON slides BEGIN DELETE FROM images WHERE slide = OLD.id; END")
    }

    private fun <T> change(owner: String, action: Change.() -> T): T = database.use { db ->
        db.beginTransaction()
        try {
            val change = Change(db, owner, clock().toEpochMilli())
            change.settle()
            val result = change.action()
            db.setTransactionSuccessful()
            result to change.changed
        } finally {
            db.endTransaction()
        }
    }.let { (result, changed) ->
        if (changed) changes.update { it + 1 }
        result
    }

    private class Change(val db: SQLiteDatabase, val owner: String, val now: Long) {
        var changed = false

        /** The pinned slides that are over become earlier ones, in the order in which that happened. */
        fun settle() = entries("until <= $now", "until, position").forEach { leave(it.id) }

        fun entries(where: String, order: String, vararg values: String): List<SlideEntry> =
            db.rawQuery("SELECT id, title, made_at, until, position, length FROM slides WHERE owner = ? AND $where ORDER BY $order", arrayOf(owner, *values)).use { rows ->
                generateSequence {
                    if (rows.moveToNext()) SlideEntry(rows.getString(0), rows.getString(1), Instant.ofEpochMilli(rows.getLong(2)), if (rows.isNull(3)) null else Instant.ofEpochMilli(rows.getLong(3)), rows.getLong(4), if (rows.isNull(5)) null else rows.getLong(5)) else null
                }.toList()
            }

        fun pinned() = entries("until IS NOT NULL", "position")

        /** Without an [id], the last one that Muse has made. */
        fun find(id: String): SlideEntry? = (if (id.isEmpty()) entries("1", "number DESC LIMIT 1") else entries("id = ?", "number", id)).firstOrNull()

        fun next(): Long = DatabaseUtils.longForQuery(db, "SELECT COALESCE(MAX(position), 0) + 1 FROM slides", null)

        fun set(id: String, until: Long?, position: Long, length: Long? = null) {
            changed = true
            db.update("slides", ContentValues().apply { put("until", until); put("position", position); put("length", length) }, "owner = ? AND id = ?", arrayOf(owner, id))
        }

        /** It is an earlier slide from now on, and the last of them to be deleted. */
        fun leave(id: String) = set(id, null, next())

        /**
         * Without room, the pinned slide that ends first becomes an earlier one and goes to [makeRoom]. If that is null, or none has an end, the new one is refused.
         * Without a [length], one that is pinned already stays for the same time again.
         */
        fun pin(id: String, makeRoom: ((SlideEntry) -> Unit)? = null, length: Long? = null): Result {
            val entry = find(id) ?: return Result.NOT_FOUND
            if (entry.until == null && pinned().size >= PINS) {
                if (makeRoom == null) return Result.LIMIT
                val first = entries("until < $FOREVER", "until, position LIMIT 1").singleOrNull() ?: return Result.LIMIT
                leave(first.id)
                makeRoom(first)
            }
            val time = length ?: entry.length
            set(id, if (time == FOREVER) FOREVER else now + (time ?: KEPT.toMillis()), if (entry.until != null) entry.position else next(), time)
            return Result.PINNED
        }

        fun again(slide: String) = entries("until IS NOT NULL AND slide = ? AND made_at BETWEEN ${now - AGAIN_MS} AND $now", "number DESC", slide).firstOrNull()

        fun trim() = db.execSQL(
            "DELETE FROM slides WHERE owner = ?1 AND until IS NULL AND number NOT IN (SELECT number FROM slides WHERE owner = ?1 ORDER BY until IS NULL, position DESC LIMIT $MAX)", arrayOf(owner),
        )
    }

    /** The pinned slides of [owner] in the order of their turns. */
    fun pinned(owner: String): List<SlideEntry> = change(owner) { pinned() }

    /** The others. The last one is deleted first. */
    fun earlier(owner: String): List<SlideEntry> = change(owner) { entries("until IS NULL", "position DESC") }

    /** Without an [id], the last one that Muse has made. */
    fun find(owner: String, id: String): SlideEntry? = change(owner) { find(id) }

    /** The same with what it shows. Both are from the same moment, and the caller has them also if the slide is deleted after that. */
    fun read(owner: String, id: String): Pair<SlideEntry, SlideContent>? = change(owner) {
        find(id)?.let { entry ->
            val images = db.rawQuery("SELECT path, picture FROM images WHERE slide = ?", arrayOf(entry.id)).use { rows ->
                generateSequence { if (rows.moveToNext()) rows.getString(0) to rows.getBlob(1) else null }.toMap()
            }
            db.rawQuery("SELECT slide, usage, picture, drawn_at FROM slides WHERE id = ?", arrayOf(entry.id)).use {
                it.moveToFirst()
                entry to SlideContent(it.getString(0), it.getString(1), it.getBlob(2), it.getString(3), images)
            }
        }
    }

    private fun Change.insert(id: String, title: String, content: SlideContent) {
        changed = true
        db.insertOrThrow("slides", null, ContentValues().apply {
            put("id", id)
            put("owner", owner)
            put("position", next())
            putAll(values(title, content))
        })
        addImages(id, content)
    }

    private fun Change.values(title: String, content: SlideContent) = ContentValues().apply {
        put("title", title)
        put("slide", content.slide)
        put("usage", content.usage)
        put("picture", content.png)
        put("drawn_at", content.drawnAt)
        put("made_at", now)
    }

    private fun Change.addImages(id: String, content: SlideContent) {
        for ((path, png) in content.images) db.insertOrThrow("images", null, ContentValues().apply { put("slide", id); put("path", path); put("picture", png) })
    }

    /** Whether the same [slide] was pinned a moment ago. */
    fun isAgain(owner: String, slide: String): Boolean = change(owner) { again(slide) != null }

    /** Keeps a new slide as an earlier one. */
    fun add(owner: String, id: String, title: String, content: SlideContent) = change(owner) {
        insert(id, title, content)
        trim()
    }

    /**
     * Keeps a new slide and pins it. If Muse sends the same one again shortly after, as after an answer that got lost, there is no second one. Returns the id under which it is there.
     * Without room, it is still kept as an earlier one.
     */
    fun addPinned(owner: String, id: String, title: String, content: SlideContent, makeRoom: ((SlideEntry) -> Unit)? = null): Pair<String, Result> = change(owner) {
        val same = again(content.slide)
        if (same != null) return@change same.id to pin(same.id)
        insert(id, title, content)
        (id to pin(id, makeRoom)).also { trim() }
    }

    /**
     * Pins a slide for [length] from now, for [KEPT] if that is missing. One that is pinned already keeps its turn, and without a [length] also its time.
     * If there is no room and [makeRoom] is given, the one that ends first is taken off and given to it.
     */
    fun pin(owner: String, id: String, makeRoom: ((SlideEntry) -> Unit)? = null, length: Long? = null): Result = change(owner) { pin(id, makeRoom, length) }

    /** Keeps a photo, or takes note that it was shown again under the same [id], pinned or not. Returns whether it is new. */
    fun put(owner: String, id: String, title: String, content: SlideContent): Boolean = change(owner) {
        val entry = find(id)
        if (entry == null) {
            insert(id, title, content)
            trim()
            return@change true
        }
        changed = true
        db.execSQL("UPDATE slides SET number = (SELECT MAX(number) + 1 FROM slides), made_at = $now WHERE id = ?", arrayOf(id))
        if (title.isNotEmpty()) rename(id, title)
        if (entry.until == null) leave(id)
        false
    }

    private fun Change.rename(id: String, title: String) {
        changed = true
        db.update("slides", ContentValues().apply { put("title", title) }, "owner = ? AND id = ?", arrayOf(owner, id))
    }

    /** The words below a photo can come later than the photo. */
    fun rename(owner: String, id: String, title: String) = change(owner) { rename(id, title) }

    /**
     * Gives a slide a new content under the same id. A pinned one stays pinned for [KEPT] from now and keeps its turn. An earlier one becomes the last to be deleted.
     * Returns it as it is then, or null if it is not there.
     */
    fun update(owner: String, id: String, title: String, content: SlideContent): SlideEntry? = change(owner) {
        val entry = find(id)?.takeIf { id.isNotEmpty() } ?: return@change null
        db.update("slides", values(title, content), "owner = ? AND id = ?", arrayOf(owner, id))
        db.delete("images", "slide = ?", arrayOf(id))
        addImages(id, content)
        if (entry.until != null) pin(id) else leave(id)
        find(id)
    }

    /** Returns false if it is not pinned. */
    fun unpin(owner: String, id: String): Boolean = change(owner) { (find(id)?.takeIf { id.isNotEmpty() && it.until != null } != null).also { if (it) leave(id) } }

    /** Deletes a slide, pinned or not, as the user wants it. Returns false if it is not there. */
    fun delete(owner: String, id: String): Boolean = change(owner) { (db.delete("slides", "owner = ? AND id = ?", arrayOf(owner, id)) > 0).also { if (it) changed = true } }

    fun clear() {
        database.use { db -> db.delete("slides", null, null) }
        changes.update { it + 1 }
    }

    fun close() = database.close()

    companion object {
        const val OPERATION = "slide.store"
        const val FILE = "slides.db"
        const val PHOTOS = "photos.db"
        /** As the time of a pin, or its end: it stays until somebody takes it off. */
        const val FOREVER = Long.MAX_VALUE
        const val PINS = 20
        /** With the pinned ones, so there is always room for 30 others. */
        const val MAX = 50
        /** Longer than a day, so that a slide that is updated once a day stays. */
        val KEPT: Duration = Duration.ofHours(32)
        private const val AGAIN_MS = 5 * 60_000L
        private const val VERSION = 3
    }
}
