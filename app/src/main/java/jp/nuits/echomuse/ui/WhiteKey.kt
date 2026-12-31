package jp.nuits.echomuse.ui

import jp.nuits.echomuse.service.CallDiagnostics

/**
 * Removes the white or black background of the avatar. The picture itself tells which of the two it has,
 * because an avatar may lack one of the variants. On black, everything is calculated with the negative.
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

    /**
     * How far the background is from white: 0 is white, 255 has at least one color channel at zero.
     * Up to [noise] is always background. A picture area is searched as background up to [limit].
     */
    class Range(val noise: Int, val limit: Int) {
        /** From here on a pixel counts fully as character. */
        val solid = 2 * limit - noise
    }

    /** The official still picture and clips. Compression moves their white by up to about 3. */
    val MEDIA = Range(noise = 3, limit = 6)

    /** Live call video. Its background is 3 to 5 away from white, and up to about 7 near the character. */
    val LIVE = Range(noise = 6, limit = 9)

    /**
     * Media on black, as negatives. Dark areas of a video are noisier, and the outline of
     * a pale character is far from black. Must stay below [PALE].
     */
    val BLACK = Range(noise = 6, limit = 12)

    /** The palest fur of the official avatar starts at about 12 to 14. */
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
     * Whether the outermost cells are black. Null if neither white nor black takes up more than half of them.
     * [white] and [black] hold the largest distance from each color in each cell.
     */
    fun isBlack(white: IntArray, black: IntArray, limit: Int): Boolean? {
        var whites = 0
        var blacks = 0
        val blackLimit = BLACK.limit
        // The top, bottom, left and right edge.
        for (side in 0 until 4) {
            val first = if (side == 1) (GRID - 1) * GRID else if (side == 3) GRID - 1 else 0
            val step = if (side < 2) 1 else GRID
            for (i in 0 until GRID) {
                if (white[first + i * step] <= limit) whites++
                if (black[first + i * step] <= blackLimit) blacks++
            }
        }
        return if (blacks > 2 * GRID) true else if (whites > 2 * GRID) false else null
    }

    private var reported = ""

    /** Lists the background of the avatar media in the diagnostics when it changes. */
    @Synchronized
    fun report(black: Boolean?) {
        val name = if (black == null) "neither" else if (black) "black" else "white"
        if (name != reported) CallDiagnostics.record(CallDiagnostics.BACKGROUND, name)
        reported = name
    }

    /**
     * Finds the background. Keeps its memory between calls because this runs for every video frame.
     * The loops call no functions for each cell: in a debuggable app, Android does not inline them.
     */
    class Search {
        /** [CLEAR], [EDGE] or 0 for each cell. */
        val mask = ByteArray(GRID * GRID)
        /** The grid with a margin of one cell, so that the search needs no checks for the ends of a row. */
        private val marks = ByteArray(WIDE * WIDE)
        private val queue = IntArray(GRID * GRID)

        /** [cells] holds the largest distance in each cell. The result is in [mask]. */
        fun run(cells: IntArray, limit: Int) {
            require(cells.size == GRID * GRID)
            val marks = marks
            marks.fill(FOUND)
            for (y in 0 until GRID) {
                val from = y * GRID
                val to = (y + 1) * WIDE + 1
                for (x in 0 until GRID) marks[to + x] = if (cells[from + x] <= limit) OPEN else CLOSED
            }
            spread(marks)
            fillMask(marks)
        }

        /** Marks what is connected to the edge of the picture. */
        private fun spread(marks: ByteArray) {
            val queue = queue
            var tail = 0
            for (i in 1..GRID) {
                val top = WIDE + i
                val bottom = GRID * WIDE + i
                val left = i * WIDE + 1
                val right = i * WIDE + GRID
                if (marks[top] == OPEN) { marks[top] = FOUND; queue[tail++] = top }
                if (marks[bottom] == OPEN) { marks[bottom] = FOUND; queue[tail++] = bottom }
                if (marks[left] == OPEN) { marks[left] = FOUND; queue[tail++] = left }
                if (marks[right] == OPEN) { marks[right] = FOUND; queue[tail++] = right }
            }
            var head = 0
            while (head < tail) {
                val i = queue[head++]
                if (marks[i - 1] == OPEN) { marks[i - 1] = FOUND; queue[tail++] = i - 1 }
                if (marks[i + 1] == OPEN) { marks[i + 1] = FOUND; queue[tail++] = i + 1 }
                if (marks[i - WIDE] == OPEN) { marks[i - WIDE] = FOUND; queue[tail++] = i - WIDE }
                if (marks[i + WIDE] == OPEN) { marks[i + WIDE] = FOUND; queue[tail++] = i + WIDE }
            }
        }

        /** Background with nothing else around it is [CLEAR]. The margin counts as background here. */
        private fun fillMask(marks: ByteArray) {
            val mask = mask
            mask.fill(0)
            for (y in 0 until GRID) {
                val row = (y + 1) * WIDE + 1
                // Whether the three cells above each other are all background, for the columns before, at and after x.
                var before = true
                var here = marks[row - WIDE] == FOUND && marks[row] == FOUND && marks[row + WIDE] == FOUND
                for (x in 0 until GRID) {
                    val i = row + x
                    val after = marks[i + 1 - WIDE] == FOUND && marks[i + 1] == FOUND && marks[i + 1 + WIDE] == FOUND
                    if (before && here && after) mask[y * GRID + x] = CLEAR
                    else if (marks[i] == FOUND) markEdge(mask, x, y)
                    before = here
                    here = after
                }
            }
        }

        /** Include the cells around it so that blended outline pixels are keyed too. */
        private fun markEdge(mask: ByteArray, x: Int, y: Int) {
            val left = if (x > REACH) x - REACH else 0
            val right = if (x + REACH < GRID) x + REACH else GRID - 1
            val top = if (y > REACH) y - REACH else 0
            val bottom = if (y + REACH < GRID) y + REACH else GRID - 1
            for (ny in top..bottom) {
                for (cell in ny * GRID + left..ny * GRID + right) if (mask[cell] != CLEAR) mask[cell] = EDGE
            }
        }

        private companion object {
            const val WIDE = GRID + 2
            const val CLOSED: Byte = 0
            const val OPEN: Byte = 1
            const val FOUND: Byte = 2
        }
    }

    /**
     * Replaces the background of non-premultiplied ARGB [pixels] with transparency.
     *
     * Outlines of dark colors are separated from the white blended into them. Pale outlines differ too little from
     * the noise of compressed video for that, so they are cut along a smoothed line and take their color from inside.
     */
    fun apply(pixels: IntArray, width: Int, height: Int, range: Range = MEDIA) {
        // Media that already has a transparent background needs no keying.
        if (pixels.any { it ushr 24 < 128 }) return
        val negative = IntArray(pixels.size) { pixels[it] xor 0xFFFFFF }
        val black = isBlack(cells(pixels, width, height), cells(negative, width, height), range.limit)
        report(black)
        if (black != true) return key(pixels, width, height, range)
        key(negative, width, height, BLACK)
        for (i in pixels.indices) pixels[i] = if (negative[i] ushr 24 == 0) 0 else negative[i] xor 0xFFFFFF
    }

    /** The largest distance from white in each cell. */
    private fun cells(source: IntArray, width: Int, height: Int): IntArray {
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
        return cells
    }

    private fun key(pixels: IntArray, width: Int, height: Int, range: Range) {
        val source = pixels.copyOf()
        val away = IntArray(source.size) { distance(source[it]) }
        val cells = cells(source, width, height)
        val mask = Search().apply { run(cells, range.limit) }.mask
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
                solid += WEIGHTS[n] * ramp(d, range.noise, range.solid)
            }
            if (near > range.limit) continue
            val at = y * width + x
            if (far <= range.noise) {
                pixels[at] = 0
                continue
            }
            val color = source[at]
            val dark = smooth(ramp(far, DARK_FROM, DARK_TO))
            val cut = smooth(((solid - CUT_FROM) / (CUT_TO - CUT_FROM)).coerceIn(0f, 1f))
            val blended = ramp(away[at], range.noise, maxOf(far, PALE))
            val alpha = cut + (blended - cut) * dark
            val inside = if (cut < 1f && dark < 1f) insideColor(source, away, x, y, width, height, range) else color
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
    private fun insideColor(
        source: IntArray, away: IntArray, x: Int, y: Int, width: Int, height: Int, range: Range,
    ): Int {
        var total = 0f
        var r = 0f
        var g = 0f
        var b = 0f
        for (n in WEIGHTS.indices) {
            val i = neighbor(x, y, n, width, height)
            val body = ramp(away[i], range.limit, PALE)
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
