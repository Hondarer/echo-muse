package jp.nuits.echomuse.ui

/**
 * What the call screen shows while Muse works, or null if the chat has no words for it.
 * The chat sends English. Most of it seems to be worded freely, so only "Responding" is replaced, with [responding].
 */
internal fun workLine(text: String, responding: String): String? = when {
    text.isBlank() -> null
    text.equals("Responding", ignoreCase = true) -> responding
    else -> text
}

/**
 * Breaks the lines of [text] at its spaces, as far as its words fit into [width]. Android would also break Japanese between any two characters,
 * even if there is a space shortly before. It still does so with a word that is wider than a line.
 */
internal fun wrapWords(text: String, width: Float, measure: (String) -> Float): String {
    val lines = mutableListOf<String>()
    for (word in text.split(' ')) {
        val longer = lines.lastOrNull()?.let { "$it $word" }
        if (longer != null && (measure(longer) <= width || measure(word) > width)) lines[lines.lastIndex] = longer else lines += word
    }
    return lines.joinToString("\n")
}
