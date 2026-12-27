package jp.nuits.echomuse.service

import java.time.LocalTime
import java.time.temporal.ChronoUnit

/** Times of voice call notices and screen changes, shown by dumpsys. Never record what was said. */
internal object CallTimeline {
    private const val MAX_LINES = 240
    private val lines = ArrayDeque<String>()

    @Synchronized
    fun record(event: String) {
        if (lines.size == MAX_LINES) lines.removeFirst()
        lines.addLast("${LocalTime.now().truncatedTo(ChronoUnit.MILLIS)} voice $event")
    }

    @Synchronized
    fun snapshot(): List<String> = lines.toList()
}
