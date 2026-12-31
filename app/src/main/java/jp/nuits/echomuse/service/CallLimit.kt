package jp.nuits.echomuse.service

/** After how many minutes a call ends even while someone talks. Silence ends it much earlier. */
object CallLimit {
    val CHOICES = listOf(5, 10, 15, 30, 60)
    const val DEFAULT = 15

    fun of(minutes: Int) = if (minutes in CHOICES) minutes else DEFAULT
}
