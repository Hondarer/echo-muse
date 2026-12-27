package jp.nuits.echomuse.ui

/**
 * Removes the white background of the official avatar.
 *
 * Only white connected to the edge of the picture is treated as background, so white parts inside the
 * character stay opaque. The connection is searched on a coarse grid; pixels near it are then keyed at full size.
 */
internal object WhiteKey {
    const val GRID = 192

    /** Cells around the background that are keyed too. Two cells are about 5 pixels of the official video. */
    private const val REACH = 2

    /** Mask values: cells to key pixel by pixel, and cells so far inside the background that they are just removed. */
    const val EDGE: Byte = 127
    const val CLEAR: Byte = -1

    // Distance from white: 0 is white, 255 has at least one color channel at zero.
    // Compression moves the white background by up to about 3. The palest fur of the official avatar starts at 14.
    const val NOISE = 3
    const val CELL_LIMIT = 6
    const val PALE = 14
    const val DARK_FROM = 40
    const val DARK_TO = 80

    // Share of the character around a pixel at which the cut starts and ends.
    const val CUT_FROM = .5f
    const val CUT_TO = .95f

    /** 5x5 Gaussian weights with a radius of one pixel. */
    private val WEIGHTS = FloatArray(25).also { all ->
        for (n in all.indices) {
            val x = n % 5 - 2
            val y = n / 5 - 2
            all[n] = kotlin.math.exp(-(x * x + y * y) / 2f)
        }
        val sum = all.sum()
        for (n in all.indices) all[n] /= sum
    }

    fun distance(color: Int) = 255 - minOf(color shr 16 and 255, color shr 8 and 255, color and 255)

    /**
     * The opaque color of a white layer over [background], the same as Android draws a translucent view.
     * ArgbEvaluator mixes in linear light instead, which turns the dark blue background gray.
     */
    fun whiteOver(background: Int, transparency: Int): Int {
        fun channel(shift: Int) = 255 - ((255 - (background shr shift and 255)) * transparency + 50) / 100
        return (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    /** [cells] holds the largest distance in each cell. Returns [CLEAR], [EDGE] or 0 for each cell. */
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
        // Include the cells around it so that blended outline pixels are keyed too.
        val mask = ByteArray(cells.size)
        for (n in 0 until tail) {
            val x = queue[n] % GRID
            val y = queue[n] / GRID
            for (ny in maxOf(0, y - REACH)..minOf(GRID - 1, y + REACH)) {
                for (nx in maxOf(0, x - REACH)..minOf(GRID - 1, x + REACH)) mask[ny * GRID + nx] = EDGE
            }
        }
        for (n in 0 until tail) {
            val x = queue[n] % GRID
            val y = queue[n] / GRID
            val inside = (maxOf(0, y - 1)..minOf(GRID - 1, y + 1)).all { ny ->
                (maxOf(0, x - 1)..minOf(GRID - 1, x + 1)).all { nx -> found[ny * GRID + nx] }
            }
            if (inside) mask[queue[n]] = CLEAR
        }
        return mask
    }

    /**
     * Replaces the background of non-premultiplied ARGB [pixels] with transparency.
     *
     * Outlines of dark colors are separated from the white blended into them. Pale outlines differ too little from
     * the noise of compressed video for that, so they are cut along a smoothed line and take their color from inside.
     */
    fun apply(pixels: IntArray, width: Int, height: Int) {
        val source = pixels.copyOf()
        // Media that already has a transparent background needs no keying.
        if (source.any { it ushr 24 < 128 }) return
        val away = IntArray(source.size) { distance(source[it]) }
        val cells = IntArray(GRID * GRID)
        for (y in 0 until height) for (x in 0 until width) {
            val cell = y * GRID / height * GRID + x * GRID / width
            cells[cell] = maxOf(cells[cell], away[y * width + x])
        }
        // Pictures smaller than the grid leave gaps; fill every cell from its nearest pixel.
        if (width < GRID || height < GRID) {
            for (y in 0 until GRID) for (x in 0 until GRID) {
                cells[y * GRID + x] = away[y * height / GRID * width + x * width / GRID]
            }
        }
        val mask = background(cells)
        for (y in 0 until height) for (x in 0 until width) {
            val area = mask[y * GRID / height * GRID + x * GRID / width]
            if (area.toInt() == 0) continue
            if (area == CLEAR && width >= 2 * GRID && height >= 2 * GRID) {
                pixels[y * width + x] = 0
                continue
            }
            var near = 255
            var far = 0
            var solid = 0f
            for (n in WEIGHTS.indices) {
                val d = away[neighbor(x, y, n, width, height)]
                near = minOf(near, d)
                far = maxOf(far, d)
                solid += WEIGHTS[n] * ramp(d, NOISE, CELL_LIMIT + NOISE)
            }
            if (near > CELL_LIMIT) continue
            val at = y * width + x
            if (far <= NOISE) {
                pixels[at] = 0
                continue
            }
            val color = source[at]
            val dark = smooth(ramp(far, DARK_FROM, DARK_TO))
            val cut = smooth(((solid - CUT_FROM) / (CUT_TO - CUT_FROM)).coerceIn(0f, 1f))
            val blended = ramp(away[at], NOISE, maxOf(far, PALE))
            val alpha = cut + (blended - cut) * dark
            val inside = if (cut < 1f && dark < 1f) insideColor(source, away, x, y, width, height) else color
            fun channel(shift: Int): Int {
                if (alpha <= 0f) return 0
                val value = color shr shift and 255
                val fromCut = cut * (inside shr shift and 255)
                val fromBlend = (value - 255 * (1 - blended)).coerceAtLeast(0f)
                return ((fromCut + (fromBlend - fromCut) * dark) / alpha + .5f).toInt().coerceIn(0, 255)
            }
            pixels[at] = ((alpha * 255 + .5f).toInt() shl 24) or
                (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        }
    }

    /** The average color around a pixel, weighted toward pixels that clearly belong to the character. */
    private fun insideColor(source: IntArray, away: IntArray, x: Int, y: Int, width: Int, height: Int): Int {
        var total = 0f
        var r = 0f
        var g = 0f
        var b = 0f
        for (n in WEIGHTS.indices) {
            val i = neighbor(x, y, n, width, height)
            val body = ramp(away[i], CELL_LIMIT, PALE)
            val weight = WEIGHTS[n] * (body * body + .0001f)
            total += weight
            r += weight * (source[i] shr 16 and 255)
            g += weight * (source[i] shr 8 and 255)
            b += weight * (source[i] and 255)
        }
        return ((r / total + .5f).toInt() shl 16) or ((g / total + .5f).toInt() shl 8) or (b / total + .5f).toInt()
    }

    private fun neighbor(x: Int, y: Int, n: Int, width: Int, height: Int) =
        (y + n / 5 - 2).coerceIn(0, height - 1) * width + (x + n % 5 - 2).coerceIn(0, width - 1)

    private fun ramp(value: Int, from: Int, to: Int) = ((value - from) / (to - from).toFloat()).coerceIn(0f, 1f)

    private fun smooth(t: Float) = t * t * (3 - 2 * t)
}
