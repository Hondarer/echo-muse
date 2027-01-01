package jp.nuits.echomuse.service

import java.nio.charset.Charset
import java.text.Normalizer

/** Looks for a phone number and a name in the source of a web page. */
internal class PageText(html: String) {
    private val source = plain(html)
    /** A number can be divided by tags, and a name too. */
    private val text = plain(html.replace(HIDDEN, " ").replace(TAG, ""))
    private val dense = text.dense()

    /** [key] is as PhoneBook.key makes it. It may be written with or without hyphens and the code of Japan. */
    fun hasNumber(key: String): Boolean {
        val digits = key.filter { it in '0'..'9' }
        if (digits.length < MIN_DIGITS) return false
        val japan = key.startsWith("0")
        val pattern = digits.drop(if (japan) 1 else 0).toList().joinToString(BETWEEN)
        val start = if (japan) "(?:0|\\+?81$BETWEEN(?:\\(?0\\)?)?)$BETWEEN" else ""
        val number = Regex("(?<![0-9])$start$pattern(?![0-9])")
        return number.containsMatchIn(text) || number.containsMatchIn(source)
    }

    /** As much of [name] as the page has, or empty: all of it, or its first word. */
    fun known(name: String): String {
        if (has(name)) return name
        val first = name.trim().split(' ', '　', '(', '（', '/', '・', '、', ',').first()
        return if (first.length < name.trim().length && has(first)) first else ""
    }

    private fun has(name: String) = plain(name).dense().let { it.length >= MIN_NAME && it in dense }

    companion object {
        private const val MIN_DIGITS = 7
        private const val MIN_NAME = 3
        private const val BETWEEN = "[\\s()./\\-‐-―−ー]{0,3}"
        private val HIDDEN = Regex("<!--.*?-->|<(script|style)\\b.*?</\\1\\s*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val TAG = Regex("<[^<>]*>")
        private val SPACE = Regex("&(?:nbsp|ensp|emsp|thinsp|#160|#x0*a0);", RegexOption.IGNORE_CASE)
        private val DASH = Regex("&(?:ndash|mdash|minus|hyphen|#0*45|#x0*2d|#82(?:08|09|11|12|22));", RegexOption.IGNORE_CASE)
        private val NAMED = Regex("""charset\s*=\s*["']?([\w-]{2,20})""", RegexOption.IGNORE_CASE)

        private fun plain(text: String) = Normalizer.normalize(text.replace(SPACE, " ").replace(DASH, "-").replace("&amp;", "&"), Normalizer.Form.NFKC)
        private fun String.dense() = filterNot { it.isWhitespace() }.lowercase()

        /** As the page says itself. Older pages in Japan are not in UTF-8. */
        fun charset(body: ByteArray): Charset {
            val name = NAMED.find(String(body, 0, minOf(body.size, 4096), Charsets.ISO_8859_1))?.groupValues?.get(1) ?: return Charsets.UTF_8
            return runCatching { Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
        }
    }
}
