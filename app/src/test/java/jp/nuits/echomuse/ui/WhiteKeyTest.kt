package jp.nuits.echomuse.ui

import org.junit.Assert.*
import org.junit.Test

class WhiteKeyTest {
    private val size = 288
    private val white = 0xFFFFFFFF.toInt()
    private val cream = 0xFFEBDED4.toInt()

    private fun picture(paint: (Int, Int) -> Int) = IntArray(size * size) { paint(it % size, it / size) }
    private fun box(x: Int, y: Int, from: Int, to: Int) = x in from until to && y in from until to

    @Test fun removesOnlyWhiteConnectedToTheEdge() {
        val pixels = picture { x, y -> if (box(x, y, 60, 228) && !box(x, y, 130, 160)) cream else white }
        WhiteKey.apply(pixels, size, size)
        assertEquals(0, pixels[0])
        assertEquals(0, pixels[50 * size + 50])
        assertEquals(cream, pixels[100 * size + 100])
        assertEquals("White inside the character stays", white, pixels[145 * size + 145])
    }

    @Test fun outlineBlendedWithWhiteKeepsItsColorAndBecomesTranslucent() {
        val pixels = picture { x, y ->
            when {
                box(x, y, 60, 228) -> 0xFF000000.toInt()
                box(x, y, 59, 229) -> 0xFF808080.toInt()
                else -> white
            }
        }
        WhiteKey.apply(pixels, size, size)
        val edge = pixels[140 * size + 59]
        assertEquals(127f, (edge ushr 24).toFloat(), 6f)
        assertTrue("No white fringe", edge and 255 < 16)
        assertEquals(0xFF000000.toInt(), pixels[140 * size + 60])
    }

    @Test fun backgroundNoiseIsRemovedAndColoredScenesAreUntouched() {
        val noisy = picture { x, y -> if ((x + y) % 3 == 0) 0xFFF9FAFB.toInt() else white }
        WhiteKey.apply(noisy, size, size)
        assertTrue(noisy.all { it ushr 24 == 0 })

        val scene = picture { x, y -> 0xFF204060.toInt() + x / 4 + y / 4 }
        val before = scene.copyOf()
        WhiteKey.apply(scene, size, size)
        assertArrayEquals(before, scene)
    }

    @Test fun picturesWithTheirOwnTransparencyAreUntouched() {
        val pixels = picture { x, y -> if (box(x, y, 60, 228)) white else 0 }
        val before = pixels.copyOf()
        WhiteKey.apply(pixels, size, size)
        assertArrayEquals(before, pixels)
    }

    @Test fun picturesSmallerThanTheGridAreKeyed() {
        val pixels = IntArray(64 * 64) { if (it % 64 in 20..43 && it / 64 in 20..43) cream else white }
        WhiteKey.apply(pixels, 64, 64)
        assertEquals(0, pixels[0])
        assertEquals(cream, pixels[32 * 64 + 32])
    }

    @Test fun whiteLayerMixesWithTheBackgroundLikeATranslucentView() {
        val navy = 0xFF11172E.toInt()
        assertEquals(white, WhiteKey.whiteOver(navy, 0))
        assertEquals(0xFF888B96.toInt(), WhiteKey.whiteOver(navy, 50))
        assertEquals(navy, WhiteKey.whiteOver(navy, 100))
    }
}
