package jp.nuits.echomuse.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract.PhoneLookup
import android.util.Log

/** Finds the names of numbers in the copied contacts of the iPhone. */
internal class PhoneBook(private val context: Context) {
    /** Empty without a contact. Takes a moment. Two people can share a number, such as that of their home, so both are named. */
    fun name(number: String): String {
        if (number.isEmpty() || context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return ""
        return forms(number).firstNotNullOfOrNull { form -> names(form).ifEmpty { null } }.orEmpty().take(2).joinToString(" / ")
    }

    private fun names(number: String): List<String> = runCatching {
        context.contentResolver.query(Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number)), arrayOf(PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
            buildList { while (it.moveToNext()) add(it.getString(0).orEmpty().trim()) }.filter { name -> name.isNotEmpty() }.distinct()
        }
    }.onFailure { Log.w("EchoMusePhone", "cannot look up a name: ${it.javaClass.simpleName}") }.getOrNull().orEmpty()

    companion object {
        /** Android compares +81 and 0 only if it knows the country, which a device without a SIM may not. So the other form is tried as well. */
        internal fun forms(number: String): List<String> {
            val plain = number.filter { it.isDigit() || it == '+' }
            return listOfNotNull(number, when {
                plain.startsWith("+81") -> "0" + plain.drop(3).removePrefix("0")
                plain.startsWith("0") && !plain.startsWith("00") && plain.length >= 10 -> "+81" + plain.drop(1)
                else -> null
            })
        }
    }
}
