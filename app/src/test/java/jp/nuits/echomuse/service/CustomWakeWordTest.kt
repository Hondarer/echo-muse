package jp.nuits.echomuse.service

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class CustomWakeWordTest {
    private fun tone(hz: Int) = ShortArray(24_000) { (16_384 * sin(2 * PI * hz * it / 24_000)).toInt().toShort() }

    private fun resample(pcm: ShortArray, step: Int): List<Float> {
        val resampler = Resampler24kTo16k()
        val out = mutableListOf<Float>()
        for (start in pcm.indices step step) {
            val part = pcm.copyOfRange(start, minOf(start + step, pcm.size))
            resampler.feed(part, part.size) { out.add(it) }
        }
        return out
    }

    @Test fun speechBandIsKeptAndChunkSizeDoesNotMatter() {
        val out = resample(tone(1_000), 960)
        assertEquals(16_000, out.size)
        assertEquals(0.5f, out.drop(1_000).maxOf { abs(it) }, 0.01f)
        assertEquals(out, resample(tone(1_000), 7))
    }

    @Test fun soundAboveTheModelBandIsRemoved() {
        assertTrue(resample(tone(10_000), 960).drop(1_000).all { abs(it) < 0.001f })
    }
}
