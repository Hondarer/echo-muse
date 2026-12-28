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
