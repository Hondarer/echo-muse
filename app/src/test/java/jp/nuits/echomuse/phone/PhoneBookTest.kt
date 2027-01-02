package jp.nuits.echomuse.phone

import android.Manifest
import android.content.pm.PackageInfo
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import org.junit.Assert.assertEquals
import jp.nuits.echomuse.ui.SamplePhoto
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.time.Duration

/** Answers each path with its rows, of the columns that are asked for. */
abstract class Rows : ContentProvider() {
    abstract fun rows(uri: Uri): List<Map<String, Any?>>
    override fun onCreate() = true
    override fun query(uri: Uri, columns: Array<String>?, where: String?, args: Array<String>?, order: String?) =
        MatrixCursor(columns!!).apply { for (row in rows(uri)) addRow(columns.map { row[it] }) }
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, where: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?) = 0
}

class Contacts : Rows() {
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(photo, ParcelFileDescriptor.MODE_READ_ONLY)

    override fun rows(uri: Uri): List<Map<String, Any?>> {
        asked++
        return people.map { (number, name) -> mapOf(Phone.NUMBER to number, Phone.DISPLAY_NAME to name, Phone.TYPE to Phone.TYPE_MOBILE, Phone.PHOTO_URI to photos[number]) }
    }

    companion object {
        var asked = 0
        var photos = emptyMap<String, String>()
        var photo: File? = null
        var people = emptyList<Pair<String, String>>()
    }
}

class Calls : Rows() {
    override fun rows(uri: Uri) = listOf("+819000000001", "09000000009", "").mapIndexed { i, number ->
        mapOf(CallLog.Calls.NUMBER to number, CallLog.Calls.TYPE to CallLog.Calls.MISSED_TYPE, CallLog.Calls.DATE to 9_000L - i)
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], application = Application::class)
class PhoneBookTest {
    private val app = RuntimeEnvironment.getApplication()

    @Before fun fill() {
        Contacts.asked = 0
        Contacts.photos = emptyMap()
        Contacts.people = listOf(
            "090-0000-0001" to "Aoi", "+81 90 0000 002" to "Ren", "0300000003" to "Aoi", "0300000003" to "Aoi", "+81300000003" to "Ren", "0300000003" to "Yui",
        )
        Robolectric.setupContentProvider(Contacts::class.java, ContactsContract.AUTHORITY)
        Robolectric.setupContentProvider(Calls::class.java, CallLog.AUTHORITY)
    }

    private fun allow() = shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALL_LOG)

    @Test fun findsBothWaysToWriteANumber() {
        allow()
        val book = PhoneBook(app)
        assertEquals("Aoi", book.name("09000000001"))
        assertEquals("Aoi", book.name("+819000000001"))
        assertEquals("Ren", book.name("0900000002"))
        assertEquals("", book.name("09000000009"))
        assertEquals("", book.name(""))
        assertEquals("110", PhoneBook.key("110"))
        assertEquals("+12125550100", PhoneBook.key("+1 212 555 0100"))
    }

    @Test fun namesBothPeopleWithTheSameNumber() {
        allow()
        assertEquals("Aoi / Ren", PhoneBook(app).name("0300000003"))
    }

    @Test fun findsThePhotoOfOnePerson() {
        allow()
        val uri = "content://${ContactsContract.AUTHORITY}/display_photo/1"
        Contacts.photo = File.createTempFile("photo", ".png").apply {
            outputStream().use { SamplePhoto.of(400, 600).compress(Bitmap.CompressFormat.PNG, 100, it) }
            deleteOnExit()
        }
        Contacts.photos = mapOf("090-0000-0001" to uri, "0300000003" to uri)
        val book = PhoneBook(app)
        assertEquals("smaller, but not too small", 200 to 300, book.photo("+819000000001")?.let { it.width to it.height })
        assertNull("no photo", book.photo("0900000002"))
        assertNull("two people", book.photo("0300000003"))
        assertNull("withheld", book.photo(""))
        assertTrue(book.report(), "1 with a photo" in book.report())
        Contacts.photo = File("/nowhere")
        assertNull("gone meanwhile", book.photo("09000000001"))
        assertEquals(listOf(1, 1, 2, 4), listOf(96, 319, 320, 720).map { PhoneBook.sample(it, 160) })
    }

    @Test fun needsThePermission() {
        assertEquals("", PhoneBook(app).name("09000000001"))
        assertEquals("not allowed", PhoneBook(app).report())
    }

    @Test fun readsTheContactsOnceUntilTheyChange() {
        allow()
        val book = PhoneBook(app)
        assertEquals("not read yet", book.report())
        assertEquals(0, Contacts.asked)
        repeat(40) { book.name("0900000%04d".format(it)) }
        assertEquals("the numbers and the count", 2, Contacts.asked)
        assertTrue(book.report().startsWith("${Contacts.people.size} (3 numbers"))
        var told = 0
        book.onChange = { told++ }
        Contacts.people += "09000000009" to "Yui"
        app.contentResolver.notifyChange(ContactsContract.AUTHORITY_URI, null)
        assertEquals(1, told)
        assertEquals("nobody waits for the new ones", "", book.name("09000000009"))
        assertEquals(2, Contacts.asked)
        book.refresh()
        book.refresh()
        assertEquals("Yui", book.name("+819000000009"))
        assertEquals(4, Contacts.asked)
    }

    @Test fun aCallThatEndedHereIsInTheHistoryAtOnce() {
        allow()
        val data = IphoneData(app, PhoneBook(app))
        val copied = data.calls()
        val number = copied.first { it.name == "Aoi" }.raw
        data.add(PastCall("", number, PastCall.Kind.INCOMING, java.time.Instant.ofEpochSecond(1_000), number))
        assertEquals(copied.size + 1, data.calls().size)
        assertEquals("Aoi" to PastCall.Kind.INCOMING, data.calls().first().let { it.name to it.kind })
    }

    @Test fun callsGetTheirNamesFromTheContacts() {
        allow()
        val data = IphoneData(app, PhoneBook(app))
        assertTrue("dumpsys runs on the main thread", "calls=not read yet" in data.report() && Contacts.asked == 0)
        val calls = data.calls()
        assertEquals(listOf("Aoi", "", ""), calls.map { it.name })
        assertEquals("09000000009", calls[1].number.filter(Char::isDigit))
        assertEquals("", calls[2].number)
        assertTrue("calls=3 (1 with a name)" in data.report())
        val asked = Contacts.asked
        assertSame("a card opens from memory", calls, data.calls())
        assertEquals(asked, Contacts.asked)
    }

    @Test fun withTheNewHelperItReadsByItselfAndKeepsWhatItHasUntilThen() {
        allow()
        val helper = PackageInfo().apply { packageName = IphoneData.HELPER.packageName; longVersionCode = 5 }
        shadowOf(app.packageManager).installPackage(helper)
        val book = PhoneBook(app)
        val data = IphoneData(app, book)
        val before = data.calls()
        val others = ShadowLooper.getAllLoopers().toSet()
        data.follow("00:00:00:00:00:01")
        val worker = shadowOf(ShadowLooper.getAllLoopers().single { it.thread.name == "iphone-data" && it !in others })
        worker.idle()
        worker.idleFor(Duration.ofSeconds(6))
        assertEquals("Android shall let go of the contacts", listOf(false), shadowOf(app).broadcastIntents.map { it.getBooleanExtra("book", true) })
        Contacts.people = emptyList()
        app.contentResolver.notifyChange(ContactsContract.AUTHORITY_URI, null)
        worker.idleFor(Duration.ofSeconds(6))
        assertEquals("the copy of Android has gone, but not this one", "Aoi", book.name("09000000001"))
        assertEquals(before, data.calls())
        book.take(ContactCards.read(CARDS), 1)
        assertEquals("", book.name("09000000001"))
        assertEquals("山田 花子", book.name("+819000000005"))
        data.follow(null)
        worker.idle()
        assertEquals("", book.name("+819000000005"))
    }

    @Test fun readsTheContactsOfTheIphone() {
        val book = PhoneBook(app).apply { own = true; take(ContactCards.read(CARDS), 1) }
        val (hanako, shop) = book.entries().sortedBy { it.number }
        assertEquals(PhoneContact("山田 花子", "+81 90-0000-0005", "Mobile", "やまだ はなこ"), hanako)
        assertEquals("Cafe, Bar", shop.name)
        assertEquals("no label without a type", "", shop.label)
        assertEquals("without the owner", "", book.name("09099999999"))
        assertEquals(listOf(2, 2), book.photo("09000000005")?.let { listOf(it.width, it.height) })
        assertNull(book.photo(shop.number))
    }

    @Test fun givesAndroidTimeToCopyBeforeItStartsOver() {
        allow()
        Contacts.people = emptyList()
        val data = IphoneData(app, PhoneBook(app))
        val others = ShadowLooper.getAllLoopers().toSet()
        data.follow("00:00:00:00:00:01")
        val worker = shadowOf(ShadowLooper.getAllLoopers().single { it.thread.name == "iphone-data" && it !in others })
        fun asked(ms: Long): List<Boolean> {
            // It runs on its own thread, so what was just posted has to begin before the clock moves on.
            worker.idle()
            worker.idleFor(Duration.ofMillis(ms))
            return shadowOf(app).broadcastIntents.map { it.getBooleanExtra("empty", false) }
        }
        assertEquals(listOf(false), asked(59_000))
        // The second one opens again what the first one closed.
        assertEquals(listOf(false, true, false), asked(10_000))
        Contacts.people = listOf("09000000009" to "Yui")
        app.contentResolver.notifyChange(ContactsContract.AUTHORITY_URI, null)
        assertEquals(listOf(false, true, false, false), asked(240_000))
        data.follow(null)
        assertEquals(4, asked(2_000_000).size)
    }

    private companion object {
        val CARDS: String by lazy {
            val photo = java.io.ByteArrayOutputStream().also { SamplePhoto.of(2, 2).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            val lines = java.util.Base64.getEncoder().encodeToString(photo).chunked(60).joinToString("\r\n ")
            listOf(
                "FN:Me\r\nTEL:09099999999",
                "N:山田;花子;;;\r\nFN:山田 花子\r\nX-PHONETIC-FIRST-NAME:はなこ\r\nX-PHONETIC-LAST-NAME:やまだ\r\nitem1.TEL;TYPE=CELL:+81 90-0000-0005\r\nPHOTO;ENCODING=b;TYPE=JPEG:$lines",
                "N:;;;;\r\nFN:\r\nORG:Cafe\\, Bar;Nagoya\r\nTEL:0300000006",
            ).joinToString("") { "BEGIN:VCARD\r\nVERSION:3.0\r\n$it\r\nEND:VCARD\r\n" }
        }
    }
}
