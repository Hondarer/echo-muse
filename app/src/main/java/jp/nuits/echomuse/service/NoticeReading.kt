package jp.nuits.echomuse.service

/**
 * Finds out which notice Muse reads aloud in a call, so that its pictures appear at that moment.
 * Muse's words are the only sign of it: they repeat the text of the notice, perhaps not completely.
 */
internal class NoticeReading(
    private val told: () -> List<MuseNotice>,
    private val show: (List<ChatPicture>) -> Unit,
) {
    private val shown = mutableSetOf<String>()

    /** [text] is what Muse has said so far in a reply. */
    @Synchronized
    fun words(text: String) {
        val notices = told().filter { it.pictures.isNotEmpty() && it.id !in shown }
        if (notices.isEmpty()) return
        val said = letters(text)
        val texts = mutableSetOf<String>()
        for (notice in notices) {
            val wanted = letters(notice.text)
            // Notices with the same text are read one after the other.
            if (!repeats(said, wanted) || !texts.add(wanted)) continue
            shown.add(notice.id)
            show(notice.pictures)
        }
    }

    companion object {
        /** Japanese says more with fewer letters. */
        private const val WIDE_LETTERS = 7
        private const val LATIN_LETTERS = 14

        private fun letters(text: String) = text.filter(Char::isLetterOrDigit).lowercase()

        /** Whether [said] contains a characteristic part of [wanted]. Both consist of letters only. */
        private fun repeats(said: String, wanted: String): Boolean {
            if (wanted.isEmpty()) return false
            if (wanted.length <= WIDE_LETTERS) return wanted in said
            return (0..wanted.length - WIDE_LETTERS).any { start ->
                val wide = wanted.substring(start, start + WIDE_LETTERS)
                if (wide.any { it.code >= 0x3000 }) wide in said
                else wanted.substring(start, minOf(wanted.length, start + LATIN_LETTERS)).let { part ->
                    (part.length == LATIN_LETTERS || start == 0) && part in said
                }
            }
        }
    }
}
