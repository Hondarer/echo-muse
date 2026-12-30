package jp.nuits.echomuse.phone

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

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
    override fun rows(uri: Uri) = mapOf(
        "09000000001" to listOf("Aoi"), "+81900000002" to listOf("Ren"), "0300000003" to listOf("Aoi", "Aoi", "Ren", "Yui"),
    )[uri.lastPathSegment].orEmpty().map { mapOf(ContactsContract.PhoneLookup.DISPLAY_NAME to it) }
}

class Calls : Rows() {
    override fun rows(uri: Uri) = listOf("+819000000001", "09000000009", "").mapIndexed { i, number ->
        mapOf(CallLog.Calls.NUMBER to number, CallLog.Calls.TYPE to CallLog.Calls.MISSED_TYPE, CallLog.Calls.DATE to 9_000L - i)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
class PhoneBookTest {
    private val app = RuntimeEnvironment.getApplication()

    @Before fun fill() {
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
        assertEquals(listOf("110"), PhoneBook.forms("110"))
        assertEquals(listOf("+1 212 555 0100"), PhoneBook.forms("+1 212 555 0100"))
    }

    @Test fun namesBothPeopleWithTheSameNumber() {
        allow()
        assertEquals("Aoi / Ren", PhoneBook(app).name("0300000003"))
    }

    @Test fun needsThePermission() = assertEquals("", PhoneBook(app).name("09000000001"))

    @Test fun callsGetTheirNamesFromTheContacts() {
        allow()
        val calls = IphoneData(app).calls()
        assertEquals(listOf("Aoi", "", ""), calls.map { it.name })
        assertEquals("09000000009", calls[1].number.filter(Char::isDigit))
        assertEquals("", calls[2].number)
    }
}
