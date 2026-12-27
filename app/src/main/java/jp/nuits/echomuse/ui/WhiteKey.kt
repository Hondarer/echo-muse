package jp.nuits.echomuse.ui

/**
 * Removes the white background of the official avatar.
 *
 * Only white connected to the edge of the picture is treated as background, so white parts inside the
 * character stay opaque. The connection is searched on a coarse grid; pixels near it are then keyed at full size.
 */
internal object WhiteKey {
    const val GRID = 96

    // Distance from white: 0 is white, 255 has at least one color channel at zero.
    const val CELL_LIMIT = 13
    const val NOISE = 8
    const val MIN_RANGE = 24

    fun distance(color: Int) = 255 - minOf(color shr 16 and 255, color shr 8 and 255, color and 255)

    /**
     * The opaque color of a white layer over [background], the same as Android draws a translucent view.
     * ArgbEvaluator mixes in linear light instead, which turns the dark blue background gray.
     */
    fun whiteOver(background: Int, transparency: Int): Int {
        fun channel(shift: Int) = 255 - ((255 - (background shr shift and 255)) * transparency + 50) / 100
        return (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    /** [cells] holds the largest distance in each cell. Returns 255 for background and its neighbors, otherwise 0. */
    fun background(cells: IntArray): ByteArray {
        require(cells.size == GRID * GRID)
        val found = BooleanArray(cells.size)
        val queue = IntArray(cells.size)
        var tail = 0
        fun visit(x: Int, y: Int) {
            if (x !in 0 until GRID || y !in 0 until GRID) return
            val i = y * GRID + x
            if (found[i] || cells[i] > CELL_LIMIT) return
            found[i] = true
            queue[tail++] = i
        }
        for (i in 0 until GRID) {
            visit(i, 0)
            visit(i, GRID - 1)
            visit(0, i)
            visit(GRID - 1, i)
        }
        var head = 0
        while (head < tail) {
            val i = queue[head++]
            val x = i % GRID
            val y = i / GRID
            visit(x - 1, y)
            visit(x + 1, y)
            visit(x, y - 1)
            visit(x, y + 1)
        }
        // Include one more cell so that blended outline pixels are keyed too.
        val mask = ByteArray(cells.size)
        for (n in 0 until tail) {
            val x = queue[n] % GRID
            val y = queue[n] / GRID
            for (ny in maxOf(0, y - 1)..minOf(GRID - 1, y + 1)) {
                for (nx in maxOf(0, x - 1)..minOf(GRID - 1, x + 1)) mask[ny * GRID + nx] = -1
            }
        }
        return mask
    }

    /** Replaces the background of non-premultiplied ARGB [pixels] with transparency. */
    fun apply(pixels: IntArray, width: Int, height: Int) {
        val source = pixels.copyOf()
        // Media that already has a transparent background needs no keying.
        if (source.any { it ushr 24 < 128 }) return
        val cells = IntArray(GRID * GRID)
        for (y in 0 until height) for (x in 0 until width) {
            val cell = y * GRID / height * GRID + x * GRID / width
            cells[cell] = maxOf(cells[cell], distance(source[y * width + x]))
        }
        // Pictures smaller than the grid leave gaps; fill every cell from its nearest pixel.
        if (width < GRID || height < GRID) {
            for (y in 0 until GRID) for (x in 0 until GRID) {
                cells[y * GRID + x] = distance(source[y * height / GRID * width + x * width / GRID])
            }
        }
        val mask = background(cells)
        for (y in 0 until height) for (x in 0 until width) {
            if (mask[y * GRID / height * GRID + x * GRID / width].toInt() == 0) continue
            val color = source[y * width + x]
            val own = distance(color)
            var far = own
            var near = own
            for (dy in -2..2 step 2) for (dx in -2..2 step 2) {
                val d = distance(source[(y + dy).coerceIn(0, height - 1) * width + (x + dx).coerceIn(0, width - 1)])
                far = maxOf(far, d)
                near = minOf(near, d)
            }
            if (near > CELL_LIMIT) continue
            val alpha = ((own - NOISE) / (maxOf(far, MIN_RANGE) - NOISE).toFloat()).coerceIn(0f, 1f)
            fun channel(shift: Int): Int {
                if (alpha == 0f) return 0
                val value = color shr shift and 255
                return ((value - 255 * (1 - alpha)) / alpha).toInt().coerceIn(0, 255)
            }
            pixels[y * width + x] = ((alpha * 255 + .5f).toInt() shl 24) or
                (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        }
    }
}
