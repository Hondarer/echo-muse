package jp.nuits.echomuse.ui

/**
 * What the call screen shows while Muse works, or null if the chat has no words for it.
 * The web client shows the text below the name, so it can lack its subject, like "は応答中です".
 */
internal fun workLine(text: String, museName: String): String? = when {
    text.isBlank() -> null
    text.startsWith("は") -> museName + text
    text.startsWith("is ") -> "$museName $text"
    else -> text
}
