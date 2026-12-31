package jp.nuits.echomuse.ui

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/** The search written for speed must find the same background as the plain one it replaced. */
class WhiteKeySearchTest {
    private val grid = WhiteKey.GRID

    /** Shapes, holes and noise, with values on both sides of the limit. */
    private fun cells(random: Random): IntArray {
        val cells = IntArray(grid * grid) { random.nextInt(0, LIMIT + 1) }
        repeat(random.nextInt(0, 30)) {
            val x = random.nextInt(-20, grid)
            val y = random.nextInt(-20, grid)
            val w = random.nextInt(1, 90)
            val h = random.nextInt(1, 90)
            val open = random.nextInt(3) == 0
            for (ny in maxOf(0, y) until minOf(grid, y + h)) for (nx in maxOf(0, x) until minOf(grid, x + w)) {
                cells[ny * grid + nx] = if (open) LIMIT else LIMIT + 1
            }
        }
        val noise = listOf(0, 0, 50, 5, 2).random(random)
        if (noise > 0) for (i in cells.indices) if (random.nextInt(noise) == 0) cells[i] = random.nextInt(0, 256)
        return cells
    }

    @Test fun theMaskIsTheSameAsThatOfThePlainSearch() {
        val random = Random(1)
        // Both keep their memory, as they do from one frame to the next.
        val fast = WhiteKey.Search()
        val plain = PlainSearch()
        val pictures = List(150) { cells(random) } + listOf(IntArray(grid * grid), IntArray(grid * grid) { 255 })
        for ((n, cells) in pictures.withIndex()) {
            fast.run(cells, LIMIT)
            plain.run(cells, LIMIT)
            assertArrayEquals("picture $n", plain.mask, fast.mask)
        }
    }

    @Test fun theOutermostCellsTellWhetherTheBackgroundIsBlack() {
        val random = Random(2)
        val seen = mutableSetOf<Boolean?>()
        repeat(400) {
            fun side() = random.nextInt(2)
            val sides = List(4) { side() }
            val white = IntArray(grid * grid) { 255 }
            val black = IntArray(grid * grid) { 255 }
            var whites = 0
            var blacks = 0
            for (i in 0 until grid) {
                val edge = intArrayOf(i, (grid - 1) * grid + i, i * grid, i * grid + grid - 1)
                for ((s, cell) in edge.withIndex()) if (random.nextInt(20) != 0) (if (sides[s] == 0) white else black)[cell] = 0
            }
            for (i in 0 until grid) for (cell in intArrayOf(i, (grid - 1) * grid + i, i * grid, i * grid + grid - 1)) {
                if (white[cell] <= LIMIT) whites++
                if (black[cell] <= WhiteKey.BLACK.limit) blacks++
            }
            val expected = if (blacks > 2 * grid) true else if (whites > 2 * grid) false else null
            assertEquals(expected, WhiteKey.isBlack(white, black, LIMIT))
            seen += expected
        }
        assertEquals(setOf(true, false, null), seen)
    }

    private companion object {
        const val LIMIT = 6
    }
}

private class PlainSearch {
    private val GRID = WhiteKey.GRID
    private val CLEAR = WhiteKey.CLEAR
    private val EDGE = WhiteKey.EDGE
    private val REACH = 2

    val mask = ByteArray(GRID * GRID)
    private val found = BooleanArray(GRID * GRID)
    private val queue = IntArray(GRID * GRID)
    private var tail = 0

    private fun visit(cells: IntArray, limit: Int, i: Int) {
        if (found[i] || cells[i] > limit) return
        found[i] = true
        queue[tail++] = i
    }

    /** [cells] holds the largest distance in each cell. The result is in [mask]. */
    fun run(cells: IntArray, limit: Int) {
        require(cells.size == GRID * GRID)
        found.fill(false)
        mask.fill(0)
        tail = 0
        for (i in 0 until GRID) {
            visit(cells, limit, i)
            visit(cells, limit, (GRID - 1) * GRID + i)
            visit(cells, limit, i * GRID)
            visit(cells, limit, i * GRID + GRID - 1)
        }
        var head = 0
        while (head < tail) {
            val i = queue[head++]
            val x = i % GRID
            if (x > 0) visit(cells, limit, i - 1)
            if (x < GRID - 1) visit(cells, limit, i + 1)
            if (i >= GRID) visit(cells, limit, i - GRID)
            if (i < (GRID - 1) * GRID) visit(cells, limit, i + GRID)
        }
        for (n in 0 until tail) {
            val i = queue[n]
            if (isInside(i)) mask[i] = CLEAR else markEdge(i)
        }
    }

    private fun isInside(i: Int): Boolean {
        val x = i % GRID
        val y = i / GRID
        for (ny in maxOf(0, y - 1)..minOf(GRID - 1, y + 1)) {
            for (nx in maxOf(0, x - 1)..minOf(GRID - 1, x + 1)) if (!found[ny * GRID + nx]) return false
        }
        return true
    }

    /** Include the cells around it so that blended outline pixels are keyed too. */
    private fun markEdge(i: Int) {
        val x = i % GRID
        val y = i / GRID
        for (ny in maxOf(0, y - REACH)..minOf(GRID - 1, y + REACH)) {
            for (nx in maxOf(0, x - REACH)..minOf(GRID - 1, x + REACH)) {
                val cell = ny * GRID + nx
                if (mask[cell] != CLEAR) mask[cell] = EDGE
            }
        }
    }
}
