package jp.nuits.echomuse.phone

import android.graphics.Bitmap

/** What the card for calling somebody opens with. */
sealed interface Dial {
    /** The user enters a number or looks into the contacts. */
    data object Keypad : Dial

    /** The [number] is as the network gave it. [past] is the call in the history that it is from. [byMuse]: Muse opened the card in a call, and
     * [said] is whom it takes the number for, which nobody has checked. */
    data class To(val name: String, val number: String, val past: PastCall? = null, val byMuse: Boolean = false, val said: String = "") : Dial {
        /** Names and numbers must not end up in a log. */
        override fun toString() = "Dial.To"
    }
}

/** A number in the contacts of the iPhone, with [label] such as 携帯. The [reading] is empty where the iPhone did not send it. */
internal data class PhoneContact(val name: String, val number: String, val label: String, val reading: String) {
    override fun toString() = "PhoneContact"
}

/** What the card needs to call somebody. The answers come on the main thread. */
internal interface DialActions {
    /** An iPhone is connected for calls. */
    val ready: Boolean
    /** Returns false if it does not even try. */
    fun dial(number: String): Boolean
    fun name(number: String, then: (String) -> Unit)
    /** Null for somebody without a photo in the contacts. */
    fun photo(number: String, then: (Bitmap?) -> Unit)
    fun contacts(then: (List<PhoneContact>) -> Unit)
    /** What is known about a number that is not in the contacts. More can follow until the returned function is called. */
    fun check(number: String, then: (CallerCheck) -> Unit): () -> Unit
}

/** Which numbers this device calls. */
internal object DialNumber {
    /**
     * Only what is dialed, or empty if it is nothing to call. Without a number, the iPhone would call the last one again,
     * and a code that ends with # changes settings of the line, such as where calls go.
     */
    fun of(raw: String): String = PhoneBook.plain(raw).takeIf(NUMBER::matches).orEmpty()

    /** Such a call must not depend on a trial version, and the user should not try it. */
    fun emergency(raw: String) = PhoneBook.plain(raw).let { if (it.length > 3) it.removePrefix("184").removePrefix("186") else it } in EMERGENCY

    /** As it is dialed here, a number of Japan without +81. The card shows it in this way. With +81, 117 would show as 117 but be another number, and 110 would not count as an [emergency]. */
    fun home(raw: String): String {
        val plain = PhoneBook.plain(raw)
        val code = listOf("+81", "01081").firstOrNull(plain::startsWith) ?: return plain
        val rest = plain.removePrefix(code).removePrefix("0")
        return if (rest.length == 3 && rest.startsWith("1")) rest else "0$rest"
    }

    fun abroad(raw: String) = PhoneBook.plain(raw).let { it.startsWith("+") && !it.startsWith("+81") || it.startsWith("010") }

    private val NUMBER = Regex("""(\+[0-9]{5,20}|[0-9*#]{2,29}[0-9])""")
    /** Police, coast guard and fire in Japan, and those of other countries that phones also take for them. */
    private val EMERGENCY = setOf("110", "118", "119", "112", "911", "999")
}

/** In which of あ to わ a [PhoneContact] stands, from its reading, or null. */
internal object KanaIndex {
    val ROWS = "あかさたなはまやらわ".toList()
    private val STARTS = listOf('ぁ', 'か', 'さ', 'た', 'な', 'は', 'ま', 'ゃ', 'ら', 'ゎ')

    /** A reading in katakana as hiragana, so that both are sorted alike. */
    fun hiragana(text: String) = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC)
        .map { if (it in 'ァ'..'ヶ') it - 0x60 else it }.joinToString("")

    fun of(contact: PhoneContact): Int? {
        val first = hiragana(contact.reading.ifEmpty { contact.name }).firstOrNull() ?: return null
        return if (first == 'ゔ') 0 else if (first in 'ぁ'..'ん') STARTS.indexOfLast { it <= first } else null
    }

    /** The rows are of use unless nearly all contacts are in none of them. An iPhone only has the reading of some. */
    fun useful(contacts: List<PhoneContact>) = contacts.size >= 8 && contacts.count { of(it) != null } * 4 >= contacts.size

    /** By their reading, and those without one after them. */
    fun sorted(contacts: List<PhoneContact>): List<PhoneContact> {
        val order = java.text.Collator.getInstance(java.util.Locale.JAPANESE)
        return contacts.sortedWith(compareBy<PhoneContact> { of(it) ?: ROWS.size }.thenBy(order) { hiragana(it.reading.ifEmpty { it.name }) }.thenBy(order) { it.name })
    }
}
