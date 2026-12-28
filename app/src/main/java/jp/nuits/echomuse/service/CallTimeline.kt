package jp.nuits.echomuse.service

import java.time.LocalTime
import java.time.temporal.ChronoUnit

/** Times of voice call notices and screen changes, shown by dumpsys. Never record what was said. */
internal object CallTimeline {
    private const val MAX_LINES = 240
    private const val MAX_AUDIO_LINES = 120
    private val lines = ArrayDeque<String>()
    private val audio = ArrayDeque<String>()

    @Synchronized
    fun record(event: String) {
        if (lines.size == MAX_LINES) lines.removeFirst()
        lines.addLast("${LocalTime.now().truncatedTo(ChronoUnit.MILLIS)} voice $event")
    }

    /** Kept apart, so that a long voice call cannot push out the rare lines about missing audio. */
    @Synchronized
    fun audio(event: String) {
        if (audio.size == MAX_AUDIO_LINES) audio.removeFirst()
        audio.addLast("${LocalTime.now().truncatedTo(ChronoUnit.MILLIS)} audio $event")
    }

    @Synchronized
    fun audioSnapshot(): List<String> = audio.toList()

    @Synchronized
    fun snapshot(): List<String> = lines.toList()
}
