package jp.nuits.echomuse.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.util.Log

/**
 * Finds the names of numbers in the copied contacts of the iPhone. One question to Android can take a second, so all numbers
 * are read at once and kept in memory. After a change the old ones do until [refresh], so nobody waits for them.
 */
internal class PhoneBook(private val context: Context) {
    /** [change] counts those before it was read. */
    private class Kept(val change: Int, val names: Map<String, List<String>>, val entries: List<PhoneContact>, val photos: Map<String, String>, val contacts: Int, val tookMs: Long)

    @Volatile private var kept: Kept? = null
    @Volatile private var changes = 0
    private var watching = false

    /** After each change of the contacts, on any thread. Copying them makes many. */
    @Volatile var onChange: () -> Unit = {}

    private val watcher = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) {
            changes++
            this@PhoneBook.onChange()
        }
    }

    /** Empty without a contact. Not on the main thread. Two people can share a number, such as that of their home, so both are named. */
    fun name(number: String): String {
        val key = key(number)
        return if (key.isEmpty()) "" else read()?.names?.get(key).orEmpty().take(2).joinToString(" / ")
    }

    /** The photo of the only person with this number, at least [side] pixels wide and high if the iPhone sent it so large. Null without one. Not on the main thread. */
    fun photo(number: String, side: Int = PHOTO_SIDE): Bitmap? {
        val uri = read()?.photos?.get(key(number))?.let(Uri::parse) ?: return null
        return runCatching {
            val resolver = context.contentResolver
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, size) }
            val options = BitmapFactory.Options().apply { inSampleSize = sample(minOf(size.outWidth, size.outHeight), side) }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        }.onFailure { Log.w("EchoMusePhone", "cannot read a photo: ${it.javaClass.simpleName}") }.getOrNull()
    }

    /** All numbers with their names, sorted for reading. Not on the main thread. */
    fun entries(): List<PhoneContact> = read()?.entries.orEmpty()

    /** How many contacts have been copied, or null if they cannot be read. Not on the main thread. */
    fun contacts(): Int? {
        refresh()
        return read()?.contacts
    }

    /** Reads the contacts again if they have changed. Not on the main thread. */
    fun refresh() {
        if (allowed() && kept?.change != changes) synchronized(this) { load() }
    }

    /** For dumpsys, from what was read before, as that runs on the main thread. It holds no names or numbers. */
    fun report(): String = if (!allowed()) "not allowed" else kept?.let { "${it.contacts} (${it.names.size} numbers, ${it.entries.count { entry -> entry.reading.isNotEmpty() }} with a reading, ${it.photos.size} with a photo, read in ${it.tookMs}[ms])" } ?: "not read yet"

    private fun allowed() = context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    private fun read(): Kept? {
        if (!allowed()) return null
        return kept ?: synchronized(this) { kept ?: load() }
    }

    private fun load(): Kept? = runCatching {
        if (!watching) {
            context.contentResolver.registerContentObserver(ContactsContract.AUTHORITY_URI, true, watcher)
            watching = true
        }
        val before = changes
        val start = SystemClock.elapsedRealtime()
        val names = LinkedHashMap<String, MutableList<String>>()
        val resolver = context.contentResolver
        val entries = LinkedHashMap<Pair<String, String>, PhoneContact>()
        val columns = arrayOf(Phone.NUMBER, Phone.DISPLAY_NAME, Phone.TYPE, Phone.LABEL, ContactsContract.Contacts.PHONETIC_NAME, Phone.PHOTO_URI)
        val photos = HashMap<String, String>()
        checkNotNull(resolver.query(Phone.CONTENT_URI, columns, null, null, Phone.CONTACT_ID)).use {
            while (it.moveToNext()) {
                val key = key(it.getString(0).orEmpty())
                val name = it.getString(1).orEmpty().trim()
                if (key.isEmpty() || name.isEmpty()) continue
                val all = names.getOrPut(key) { mutableListOf() }
                if (name !in all) all += name
                it.getString(5)?.let { photo -> photos.putIfAbsent(key, photo) }
                entries.getOrPut(name to key) {
                    PhoneContact(name, it.getString(0).orEmpty(), Phone.getTypeLabel(context.resources, it.getInt(2), it.getString(3)).toString(), it.getString(4).orEmpty().trim())
                }
            }
        }
        val contacts = checkNotNull(resolver.query(ContactsContract.Contacts.CONTENT_URI, arrayOf(ContactsContract.Contacts._ID), null, null, null)).use { it.count }
        // Of two people, the photo would show only one.
        photos.keys.retainAll { names[it]?.size == 1 }
        // A change while reading may be missing, so it counts as a later one.
        Kept(before, names, KanaIndex.sorted(entries.values.toList()), photos, contacts, SystemClock.elapsedRealtime() - start).also { kept = it }
    }.onFailure { Log.w("EchoMusePhone", "cannot read the contacts: ${it.javaClass.simpleName}") }.getOrNull()

    companion object {
        /** The largest photo on a card. */
        private const val PHOTO_SIDE = 160

        /** By how much a photo whose shorter side is [size] can shrink, as a power of 2, and still have [side]. */
        internal fun sample(size: Int, side: Int): Int = generateSequence(1) { it * 2 }.first { size / (it * 2) < side }

        /** Without spaces, hyphens and the like, and with full-width characters as plain ones. */
        internal fun plain(number: String) = number.mapNotNull { if (it.isDigit()) it.digitToInt().digitToChar() else SIGNS[it] }.joinToString("")

        private val SIGNS = mapOf('+' to '+', '*' to '*', '#' to '#', '＋' to '+', '＊' to '*', '＃' to '#')

        /** The same for both ways to write a number of Japan, +81 and 0. The contacts have both. */
        internal fun key(number: String): String {
            val plain = plain(number)
            return if (plain.startsWith("+81")) "0" + plain.drop(3).removePrefix("0") else plain
        }
    }
}
