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

    @Test fun paleOutlineBecomesASmoothEdgeWithoutHolesOrWhiteFringe() {
        // The fur of the official avatar: a slightly darker rim of varying strength around almost white fur.
        val fur = 0xFFF6F7F0.toInt()
        val pixels = picture { x, y ->
            when {
                box(x, y, 60, 228) -> fur
                box(x, y, 59, 229) -> if ((x + y) % 2 == 0) 0xFFEAE6E0.toInt() else 0xFFFDF8F5.toInt()
                else -> white
            }
        }
        WhiteKey.apply(pixels, size, size)
        for (y in 80 until 208) {
            val row = List(8) { pixels[y * size + 56 + it] ushr 24 }
            assertEquals("Opacity only rises toward the inside", row.sorted(), row)
            assertEquals(0, row[0])
            assertEquals(255, row[7])
            assertEquals(fur, pixels[y * size + 63])
        }
    }

    @Test fun offWhiteBackgroundOfLiveVideoIsRemovedUpToThePaleFur() {
        // Measured on a call: the background is 3 to 5 away from white, up to 7 near the character; fur starts at 12.
        val fur = 0xFFF8F7F3.toInt()
        val pixels = picture { x, y ->
            when {
                box(x, y, 60, 228) -> fur
                box(x, y, 54, 234) -> if ((x + y) % 2 == 0) 0xFFFDFDF8.toInt() else 0xFFFDFDFB.toInt()
                else -> if (x % 3 == 0) 0xFFFDFDFA.toInt() else 0xFFFEFEFC.toInt()
            }
        }
        WhiteKey.apply(pixels, size, size, WhiteKey.LIVE)
        for (y in 80 until 208) {
            for (x in 0 until 57) assertEquals(0, pixels[y * size + x])
            for (x in 63 until 225) assertEquals(fur, pixels[y * size + x])
        }
    }

    @Test fun narrowGapsOpenToTheEdgeAreRemoved() {
        val pixels = picture { x, y -> if (box(x, y, 60, 228) && !(x in 140 until 148 && y < 160)) cream else white }
        WhiteKey.apply(pixels, size, size)
        assertEquals(0, pixels[150 * size + 144])
        assertEquals(cream, pixels[150 * size + 130])
    }

    @Test fun marksApartFromTheCharacterStay() {
        val mark = 0xFFE0508C.toInt()
        for (background in listOf(white, 0xFF000000.toInt())) {
            val pixels = picture { x, y -> if (box(x, y, 90, 228)) cream else if (box(x, y, 50, 62)) mark else background }
            WhiteKey.apply(pixels, size, size)
            assertEquals(mark, pixels[56 * size + 56])
            assertEquals("The space between them is removed", 0, pixels[76 * size + 76])
        }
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

    @Test fun removesOnlyBlackConnectedToTheEdge() {
        val black = 0xFF030201.toInt()
        val eye = 0xFF000000.toInt()
        val pixels = picture { x, y ->
            when {
                box(x, y, 130, 160) -> eye
                box(x, y, 60, 228) -> cream
                box(x, y, 59, 229) -> 0xFF766F6A.toInt()
                else -> black
            }
        }
        WhiteKey.apply(pixels, size, size)
        assertEquals(0, pixels[0])
        assertEquals(0, pixels[50 * size + 50])
        assertEquals(cream, pixels[100 * size + 100])
        assertEquals("Black inside the character stays", eye, pixels[145 * size + 145])
        val edge = pixels[140 * size + 59]
        assertEquals(127f, (edge ushr 24).toFloat(), 8f)
        assertTrue("No black fringe", edge shr 16 and 255 > 210)
    }

    @Test fun aDarkCharacterOnWhiteIsStillKeyedOnWhite() {
        val pixels = picture { x, y -> if (box(x, y, 40, 248)) 0xFF000000.toInt() else white }
        WhiteKey.apply(pixels, size, size)
        assertEquals(0, pixels[0])
        assertEquals(0xFF000000.toInt(), pixels[140 * size + 140])
    }
}
