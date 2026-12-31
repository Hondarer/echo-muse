package jp.nuits.echomuse.ui

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Rect
import android.graphics.RectF
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.StringReader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Draws a small part of SVG on a canvas. It knows only shapes and texts, so there is nothing that could run a script
 * or load a file, and everything else is refused by name.
 */
internal object SlideDrawing {
    private const val MAX_CHARS = 8_000
    private const val MAX_SHAPES = 200
    private const val MAX_DEPTH = 8
    private const val MIN_TEXT = 15f
    private val SHAPES = setOf("rect", "circle", "ellipse", "line", "polyline", "polygon", "path", "text")
    private val STYLE = setOf("fill", "stroke", "stroke-width", "stroke-dasharray", "opacity", "transform", "font-size", "font-weight", "text-anchor")
    private val PLACE = mapOf(
        "svg" to setOf("viewBox", "xmlns", "width", "height"),
        "rect" to setOf("x", "y", "width", "height", "rx", "ry"),
        "circle" to setOf("cx", "cy", "r"), "ellipse" to setOf("cx", "cy", "rx", "ry"),
        "line" to setOf("x1", "x2", "y1", "y2"), "text" to setOf("x", "y"),
        "path" to setOf("d"), "polyline" to setOf("points"), "polygon" to setOf("points"),
    )
    private val NUMBER = Regex("""[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?""")

    private data class Look(val fill: String = "ink", val stroke: String = "none", val width: Float = 2f, val dash: List<Float> = emptyList(), val opacity: Float = 1f, val size: Float = 20f, val bold: Boolean = false, val anchor: String = "start")

    fun draw(canvas: Canvas, svg: String, box: RectF, at: String) {
        fun no(why: String): Nothing = throw SlideProblem(at, why)
        if (svg.length > MAX_CHARS) no("Too long. At most $MAX_CHARS characters.")
        // Check before the parser can expand an entity, including in an attribute.
        if ("<!" in svg || "<?" in svg || Regex("&(?!(amp|lt|gt|quot|apos);)").containsMatchIn(svg))
            no("Remove comments, declarations, processing instructions and entities other than amp, lt, gt, quot and apos.")
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(StringReader(svg))
        }
        val looks = ArrayDeque(listOf(Look()))
        val matrices = ArrayDeque(listOf(Matrix()))
        val tags = ArrayDeque<String>()
        var dashes = 0
        var shapes = 0
        var scale = 0f
        canvas.save()
        val floor = canvas.saveCount
        try {
            while (true) {
                when (parser.nextToken()) {
                    XmlPullParser.END_DOCUMENT -> break
                    XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF ->
                        if (!parser.text.isNullOrBlank()) no("Put all words inside <text>.")
                    XmlPullParser.DOCDECL, XmlPullParser.PROCESSING_INSTRUCTION -> no("Remove declarations and processing instructions.")
                    XmlPullParser.START_TAG -> {
                        val name = parser.name
                        if (name != "svg" && name != "g" && name !in SHAPES) no("<${name.take(40)}> is not allowed. Use only g, ${SHAPES.joinToString(", ")}.")
                        if (tags.isEmpty() && name != "svg") no("Begin with <svg> and put all shapes inside it.")
                        if (looks.size > MAX_DEPTH) no("Use at most $MAX_DEPTH levels including svg.")
                        if (tags.lastOrNull() in SHAPES) no("Put <$name> in a group or svg.")
                        tags += name
                        val seen = mutableSetOf<String>()
                        for (i in 0 until parser.attributeCount) {
                            val key = parser.getAttributeName(i)
                            if (!seen.add(key) || key !in STYLE && key != "id" && key !in PLACE[name].orEmpty())
                                no("The attribute ${key.take(40)} of <$name> is not allowed here.")
                        }
                        fun value(key: String): String? = parser.getAttributeValue(null, key)
                        fun length(key: String, usual: Float = 0f) = value(key)?.let { number(it, ::no) } ?: usual
                        for (key in listOf("fill", "stroke")) value(key)?.let { if (it != "none") SlideColors.of(it, at) }
                        if (value("font-weight") !in listOf(null, "normal", "bold")) no("Use normal or bold.")
                        if (value("text-anchor") !in listOf(null, "start", "middle", "end")) no("Use start, middle or end.")
                        if (length("opacity", 1f) !in 0f..1f) no("Use opacity from 0 to 1.")
                        for (key in listOf("width", "height", "rx", "ry", "r", "stroke-width", "font-size"))
                            if (length(key) < 0) no("Use a non-negative $key.")
                        val dash = value("stroke-dasharray")?.let { numbers(it, ::no) }
                        if (dash != null && (dash.isEmpty() || dash.any { it < .1f })) no("Use dash lengths of at least 0.1.")
                        val look = looks.last().let { up -> Look(
                            value("fill") ?: up.fill, value("stroke") ?: up.stroke, length("stroke-width", up.width), dash ?: up.dash,
                            up.opacity * length("opacity", 1f).coerceIn(0f, 1f), length("font-size", up.size), value("font-weight")?.let { it == "bold" } ?: up.bold, value("text-anchor") ?: up.anchor,
                        ) }
                        canvas.save()
                        looks += look
                        val matrix = Matrix(matrices.last())
                        if (name == "svg") {
                            if (scale > 0) no("Only one <svg>.")
                            val view = numbers(value("viewBox").orEmpty(), ::no)
                            if (view.size != 4 || view[2] <= 0 || view[3] <= 0) no("Give viewBox with x, y, positive width and height.")
                            scale = minOf(box.width() / view[2], box.height() / view[3])
                            canvas.clipRect(box)
                            matrix.setTranslate(box.centerX() - view[2] * scale / 2, box.centerY() - view[3] * scale / 2)
                            matrix.preScale(scale, scale)
                            matrix.preTranslate(-view[0], -view[1])
                            checkScale(matrix, ::no)
                            canvas.concat(matrix)
                        } else if (scale == 0f) no("Begin with <svg viewBox='...'>.")
                        value("transform")?.let { transform(matrix, canvas, it, ::no) }
                        matrices += matrix
                        if (name in SHAPES) {
                            if (++shapes > MAX_SHAPES) no("Too many shapes. At most $MAX_SHAPES.")
                            if (name == "text") {
                                val x = length("x"); val y = length("y")
                                val vertical = floatArrayOf(0f, look.size).also(matrix::mapVectors)
                                if (kotlin.math.hypot(vertical[0], vertical[1]) < MIN_TEXT) no("Increase font-size to reach 15 pixels on screen.")
                                val words = try {
                                    parser.nextText()
                                } catch (_: XmlPullParserException) {
                                    no("Give only words inside <text>, without other elements, and close it.")
                                }
                                if (words.isBlank()) no("Give words inside <text>.")
                                if (look.fill == "none") no("Give text a fill color.")
                                val font = DisasterPanel.paint(look.size, look.bold, SlideColors.of(look.fill, at)).apply { alpha = (look.opacity * 255).toInt() }
                                val wide = font.measureText(words)
                                val left = when (look.anchor) { "middle" -> x - wide / 2; "end" -> x - wide; else -> x }
                                val bounds = Rect()
                                font.getTextBounds(words, 0, words.length, bounds)
                                val l = left + minOf(0, bounds.left)
                                val r = left + maxOf(wide, bounds.right.toFloat())
                                val top = y + minOf(font.ascent(), bounds.top.toFloat())
                                val bottom = y + maxOf(font.descent(), bounds.bottom.toFloat())
                                val corners = floatArrayOf(l, top, r, top, l, bottom, r, bottom)
                                matrix.mapPoints(corners)
                                for (i in corners.indices step 2) {
                                    if (corners[i] !in box.left..box.right || corners[i + 1] !in box.top..box.bottom)
                                        no("Move the text \"${words.take(40)}\" inside the drawing.")
                                }
                                canvas.drawText(words, left, y, font)
                                // nextText has gone to the end of the element.
                                matrices.removeLast()
                                tags.removeLast()
                                looks.removeLast()
                                canvas.restore()
                            } else {
                                val path = Path().apply {
                                    when (name) {
                                        "rect" -> length("x").let { x -> length("y").let { y -> addRoundRect(x, y, x + length("width"), y + length("height"), length("rx"), length("ry", length("rx")), Path.Direction.CW) } }
                                        "circle" -> addCircle(length("cx"), length("cy"), length("r"), Path.Direction.CW)
                                        "ellipse" -> addOval(length("cx") - length("rx"), length("cy") - length("ry"), length("cx") + length("rx"), length("cy") + length("ry"), Path.Direction.CW)
                                        "line" -> { moveTo(length("x1"), length("y1")); lineTo(length("x2"), length("y2")) }
                                        "path" -> addPath(path(value("d").orEmpty(), ::no))
                                        else -> {
                                            val p = numbers(value("points").orEmpty(), ::no)
                                            if (p.size < 4 || p.size % 2 != 0) no("Give points as pairs of coordinates.")
                                            for (i in 0 until p.size / 2) if (i == 0) moveTo(p[0], p[1]) else lineTo(p[2 * i], p[2 * i + 1])
                                            if (name == "polygon") close()
                                        }
                                    }
                                }
                                // A short path description can still produce millions of dashes.
                                if (look.stroke != "none" && look.dash.isNotEmpty()) {
                                    val measure = PathMeasure(path, false)
                                    val shortest = look.dash.min()
                                    do {
                                        val count = measure.length / shortest
                                        if (count > 20000 - dashes) no("Use longer dashes or shorter paths.")
                                        dashes += count.toInt()
                                    } while (measure.nextContour())
                                }
                                canvas.shape(look, at, path, filled = name != "line")
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        matrices.removeLast()
                        tags.removeLast()
                        looks.removeLast()
                        canvas.restore()
                    }
                }
            }
            if (shapes == 0) no("There is nothing to draw.")
        } catch (e: XmlPullParserException) {
            no("This is not valid XML, near line ${e.lineNumber}.")
        } catch (e: SlideProblem) {
            throw e
        } catch (_: Exception) {
            no("Check the XML and coordinates.")
        } finally {
            canvas.restoreToCount(floor)
            canvas.restore()
        }
    }

    private fun Canvas.shape(look: Look, at: String, path: Path, filled: Boolean) {
        val alpha = (look.opacity * 255).toInt()
        if (filled && look.fill != "none") drawPath(path, DisasterPanel.fill(SlideColors.of(look.fill, at)).also { it.alpha = alpha })
        if (look.stroke != "none") drawPath(path, DisasterPanel.line(SlideColors.of(look.stroke, at), look.width).also {
            it.alpha = alpha
            val dash = look.dash
            if (dash.isNotEmpty()) { it.strokeCap = Paint.Cap.BUTT; it.pathEffect = DashPathEffect((if (dash.size % 2 == 0) dash else dash + dash).toFloatArray(), 0f) }
        })
    }

    private fun number(raw: String, no: (String) -> Nothing): Float {
        val n = raw.takeIf(NUMBER::matches)?.toFloatOrNull()
        if (n == null || !n.isFinite() || abs(n) >= 100000) no("Use plain numbers smaller than 100000 in magnitude.")
        return n
    }

    private fun numbers(raw: String, no: (String) -> Nothing): List<Float> = buildList {
        var at = 0
        for (match in NUMBER.findAll(raw)) {
            val gap = raw.substring(at, match.range.first).trim()
            if (at > 0 && gap.isEmpty() && match.range.first == at && match.value.first() !in "+-")
                no("Separate numbers with a space or comma.")
            if (gap.isNotEmpty() && (gap != "," || isEmpty())) no("Check the numbers near ${gap.take(40)}.")
            add(number(match.value, no))
            at = match.range.last + 1
        }
        if (raw.substring(at).isNotBlank()) no("Check the numbers near ${raw.substring(at).take(40)}.")
    }

    private fun checkScale(matrix: Matrix, no: (String) -> Nothing) {
        val axes = floatArrayOf(1f, 0f, 0f, 1f)
        matrix.mapVectors(axes)
        for (i in listOf(0, 2)) {
            val scale = kotlin.math.hypot(axes[i], axes[i + 1])
            if (!scale.isFinite() || scale <= 0 || scale >= 100000) no("Keep the resulting scale above 0 and below 100000.")
        }
    }

    private fun transform(matrix: Matrix, canvas: Canvas, value: String, no: (String) -> Nothing) {
        var at = 0
        for (step in Regex("""(\w+)\s*\(([^)]*)\)""").findAll(value)) {
            if (value.substring(at, step.range.first).trim() !in listOf("", ",")) no("Check transform.")
            at = step.range.last + 1
            val n = numbers(step.groupValues[2], no)
            val change = Matrix()
            when (step.groupValues[1]) {
                "translate" -> if (n.size in 1..2) change.setTranslate(n[0], n.getOrElse(1) { 0f }) else no("Give translate one or two numbers.")
                "scale" -> if (n.size in 1..2) change.setScale(n[0], n.last()) else no("Give scale one or two numbers.")
                "rotate" -> if (n.size == 1) change.setRotate(n[0]) else if (n.size == 3) change.setRotate(n[0], n[1], n[2]) else no("Give rotate one or three numbers.")
                else -> no("transform allows only translate, scale and rotate.")
            }
            matrix.preConcat(change)
            checkScale(matrix, no)
            canvas.concat(change)
        }
        if (at == 0 || value.substring(at).isNotBlank()) no("Check transform.")
    }

    private fun path(d: String, no: (String) -> Nothing): Path = Path().apply {
        var x = 0f; var y = 0f; var sx = 0f; var sy = 0f; var cx = 0f; var cy = 0f
        if (d.trimStart().firstOrNull() !in listOf('M', 'm')) no("Begin the path with M.")
        var before = ' '
        for (part in Regex("""([MmLlHhVvCcSsQqTtAaZz])([^MmLlHhVvCcSsQqTtAaZz]*)""").findAll(d)) {
            var command = part.groupValues[1][0]
            val big = command.uppercaseChar()
            // The two flags of an arc can stand without a space, which is refused rather than misread.
            val n = numbers(part.groupValues[2], no)
            val each = mapOf('M' to 2, 'L' to 2, 'H' to 1, 'V' to 1, 'C' to 6, 'S' to 4, 'Q' to 4, 'T' to 2, 'A' to 7, 'Z' to 0).getValue(big)
            if (each == 0 && n.isNotEmpty()) no("Remove numbers after Z.")
            if (each == 0) { close(); x = sx; y = sy; before = 'Z'; continue }
            if (n.isEmpty() || n.size % each != 0) no("The path command $command needs $each numbers.")
            for (p in n.chunked(each)) {
                val low = command.isLowerCase()
                val ox = if (low) x else 0f
                val oy = if (low) y else 0f
                val mirrorX = 2 * x - cx; val mirrorY = 2 * y - cy
                var kx = x; var ky = y
                val end = when (big) { 'H' -> p[0] + ox to y; 'V' -> x to p[0] + oy; else -> p[each - 2] + ox to p[each - 1] + oy }
                if (abs(end.first) >= 100000 || abs(end.second) >= 100000) no("Keep path coordinates below 100000.")
                if (big == 'A' && (p[3] !in listOf(0f, 1f) || p[4] !in listOf(0f, 1f))) no("Use 0 or 1 for arc flags.")
                when (command.uppercaseChar()) {
                    'M' -> { moveTo(end.first, end.second); sx = end.first; sy = end.second }
                    'L', 'H', 'V' -> lineTo(end.first, end.second)
                    'C' -> { kx = p[2] + ox; ky = p[3] + oy; cubicTo(p[0] + ox, p[1] + oy, kx, ky, end.first, end.second) }
                    'S' -> { kx = p[0] + ox; ky = p[1] + oy; if (before in "CS") cubicTo(mirrorX, mirrorY, kx, ky, end.first, end.second) else cubicTo(x, y, kx, ky, end.first, end.second) }
                    'Q' -> { kx = p[0] + ox; ky = p[1] + oy; quadTo(kx, ky, end.first, end.second) }
                    'T' -> { if (before in "QT") { kx = mirrorX; ky = mirrorY }; quadTo(kx, ky, end.first, end.second) }
                    'A' -> arc(x, y, p, end.first, end.second)
                }
                // For the mirrored point of S and T.
                if (big in "CSQT") { cx = kx; cy = ky }
                x = end.first; y = end.second
                before = big
                if (command == 'M') command = 'L' else if (command == 'm') command = 'l'
            }
        }
    }

    /** From the two ends to the center, as in the notes on the implementation of SVG 1.1. */
    private fun Path.arc(x1: Float, y1: Float, p: List<Float>, x2: Float, y2: Float) {
        var rx = abs(p[0]).toDouble(); var ry = abs(p[1]).toDouble()
        if (rx == 0.0 || ry == 0.0) return lineTo(x2, y2)
        val turn = p[2] * PI / 180
        val dx = (x1 - x2) / 2.0; val dy = (y1 - y2) / 2.0
        val ux = cos(turn) * dx + sin(turn) * dy; val uy = -sin(turn) * dx + cos(turn) * dy
        val grow = ux * ux / (rx * rx) + uy * uy / (ry * ry)
        if (grow == 0.0) return
        if (grow > 1) { rx *= sqrt(grow); ry *= sqrt(grow) }
        require(rx < 100000 && ry < 100000)
        val under = rx * rx * uy * uy + ry * ry * ux * ux
        val f = sqrt(maxOf(0.0, (rx * rx * ry * ry - under) / under)) * if ((p[3] != 0f) == (p[4] != 0f)) -1 else 1
        val vx = f * rx * uy / ry; val vy = -f * ry * ux / rx
        val mx = cos(turn) * vx - sin(turn) * vy + (x1 + x2) / 2.0; val my = sin(turn) * vx + cos(turn) * vy + (y1 + y2) / 2.0
        val start = kotlin.math.atan2((uy - vy) / ry, (ux - vx) / rx)
        var sweep = kotlin.math.atan2((-uy - vy) / ry, (-ux - vx) / rx) - start
        if (p[4] != 0f && sweep < 0) sweep += 2 * PI
        if (p[4] == 0f && sweep > 0) sweep -= 2 * PI
        val parts = kotlin.math.ceil(abs(sweep) / (PI / 2)).toInt().coerceAtLeast(1)
        val a = sweep / parts
        val k = 4.0 / 3 * tan(a / 4)
        fun at(ex: Double, ey: Double) = (mx + cos(turn) * rx * ex - sin(turn) * ry * ey).toFloat() to (my + sin(turn) * rx * ex + cos(turn) * ry * ey).toFloat()
        for (i in 0 until parts) {
            val from = start + i * a; val to = from + a
            val (ax, ay) = at(cos(from) - k * sin(from), sin(from) + k * cos(from))
            val (bx, by) = at(cos(to) + k * sin(to), sin(to) - k * cos(to))
            val (ex, ey) = at(cos(to), sin(to))
            cubicTo(ax, ay, bx, by, ex, ey)
        }
    }
}
