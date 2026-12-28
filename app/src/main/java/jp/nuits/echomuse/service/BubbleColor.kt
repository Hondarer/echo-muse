package jp.nuits.echomuse.service

/** The color of the bubbles with what the user said. Dark text is easy to read on each of them. */
enum class BubbleColor(val argb: Int) {
    /** Like in the Muse app. */
    BROWN(0xFF8B8177.toInt()),
    BLUE(0xFF7BA7D6.toInt()),
    GREEN(0xFF7FB08A.toInt()),
    PURPLE(0xFFA796D3.toInt()),
    PINK(0xFFD698AC.toInt());

    /** How the setting is stored. */
    val key get() = name.lowercase()

    companion object {
        fun of(key: String?) = entries.find { it.key == key } ?: BROWN
    }
}
