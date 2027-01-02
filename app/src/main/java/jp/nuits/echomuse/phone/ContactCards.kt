package jp.nuits.echomuse.phone

import java.util.Base64

/** Somebody in the contacts of the iPhone, with the JPEG of the [photo] if there is one. The [numbers] have their vCard types. */
internal class ContactCard(val name: String, val reading: String, val numbers: List<Pair<String, Set<String>>>, val photo: ByteArray?) {
    /** The log must not hold a name. */
    override fun toString() = "ContactCard"
}

/** The contacts in the vCards (3.0) of the iPhone. */
internal object ContactCards {
    /** Without the first card, which is the owner of the phone. */
    fun read(cards: String): List<ContactCard> {
        val people = mutableListOf<ContactCard>()
        var full = ""
        var parts = emptyList<String>()
        var company = ""
        var readings = arrayOf("", "")
        var numbers = mutableListOf<Pair<String, Set<String>>>()
        var photo: ByteArray? = null
        for (line in VCards.lines(cards)) when (line.name) {
            "BEGIN" -> { full = ""; parts = emptyList(); company = ""; readings = arrayOf("", ""); numbers = mutableListOf(); photo = null }
            "FN" -> full = VCards.plain(line.value)
            "N" -> parts = VCards.fields(line.value)
            "ORG" -> company = VCards.fields(line.value).firstOrNull().orEmpty()
            "X-PHONETIC-LAST-NAME" -> readings[0] = VCards.plain(line.value)
            "X-PHONETIC-FIRST-NAME" -> readings[1] = VCards.plain(line.value)
            "TEL" -> line.value.removePrefix("tel:").takeIf { it.isNotEmpty() }?.let { numbers += it to line.types }
            "PHOTO" -> photo = runCatching { Base64.getMimeDecoder().decode(line.value) }.getOrNull()?.takeIf { it.isNotEmpty() }
            "END" -> people += ContactCard(
                full.ifEmpty { parts.take(2).filter(String::isNotEmpty).joinToString(" ") }.ifEmpty { company },
                readings.filter(String::isNotEmpty).joinToString(" "), numbers, photo,
            )
        }
        return people.drop(1)
    }
}

/** What the lists of a phone have in common. */
internal object VCards {
    class Line(val name: String, val types: Set<String>, val value: String)

    fun lines(cards: String): Sequence<Line> = sequence {
        var open: StringBuilder? = null
        for (line in cards.lineSequence()) {
            // A long line goes on in the next one after a space.
            if (line.startsWith(' ') || line.startsWith('\t')) open?.append(line, 1, line.length)
            else {
                open?.let { yield(line(it.toString())) }
                open = StringBuilder(line)
            }
        }
        open?.let { yield(line(it.toString())) }
    }

    private fun line(text: String): Line {
        val head = text.substringBefore(':').split(';')
        return Line(
            head[0].substringAfter('.').uppercase(), head.drop(1).flatMap { it.uppercase().removePrefix("TYPE=").split(',') }.toSet(),
            text.substringAfter(':', "").trim(),
        )
    }

    fun plain(value: String) = value.replace(ESCAPED) { if (it.groupValues[1].equals("n", true)) " " else it.groupValues[1] }.trim()

    /** The parts between semicolons. */
    fun fields(value: String): List<String> = value.split(BETWEEN).map(::plain)

    private val ESCAPED = Regex("""\\(.)""")
    private val BETWEEN = Regex("""(?<!\\);""")
}
