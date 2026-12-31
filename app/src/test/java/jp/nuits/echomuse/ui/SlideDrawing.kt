package jp.nuits.echomuse.ui

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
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
 * PROTOTYPE. Draws a small part of SVG on a canvas. It knows only shapes and texts, so there is nothing that could run a script
 * or load a file, and everything else is refused by name.
 */
internal object SlideDrawing {
    private const val MAX_CHARS = 8_000
    private const val MAX_SHAPES = 200
    private const val MAX_DEPTH = 8
    private const val MIN_TEXT = 15f
    private val SHAPES = setOf("rect", "circle", "ellipse", "line", "polyline", "polygon", "path", "text")
    private val STYLE = setOf("fill", "stroke", "stroke-width", "stroke-dasharray", "opacity", "transform", "font-size", "font-weight", "text-anchor")
    private val PLACE = setOf("x", "y", "width", "height", "rx", "ry", "cx", "cy", "r", "x1", "y1", "x2", "y2", "points", "d", "viewBox", "xmlns", "id")
    private val NUMBER = Regex("""[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?""")

    private data class Look(val fill: String = "ink", val stroke: String = "none", val width: Float = 2f, val dash: String = "", val opacity: Float = 1f, val size: Float = 20f, val bold: Boolean = false, val anchor: String = "start")

    fun draw(canvas: Canvas, svg: String, box: RectF, at: String) {
        fun no(why: String): Nothing = throw SlideProblem(at, why)
        if (svg.length > MAX_CHARS) no("Too long. At most $MAX_CHARS characters.")
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(StringReader(svg))
        }
        val looks = ArrayDeque(listOf(Look()))
        var shapes = 0
        var scale = 0f
        canvas.save()
        val floor = canvas.saveCount
        try {
            while (true) {
                when (parser.nextToken()) {
                    XmlPullParser.END_DOCUMENT -> break
                    XmlPullParser.DOCDECL, XmlPullParser.ENTITY_REF, XmlPullParser.PROCESSING_INSTRUCTION ->
                        if (parser.eventType != XmlPullParser.ENTITY_REF || parser.text == null) no("DOCTYPE, entities and processing instructions are not allowed.")
                    XmlPullParser.START_TAG -> {
                        val name = parser.name
                        if (name != "svg" && name != "g" && name !in SHAPES) no("<$name> is not allowed. Use only g, ${SHAPES.joinToString(", ")}.")
                        if (looks.size > MAX_DEPTH) no("Too many groups inside each other.")
                        for (i in 0 until parser.attributeCount) parser.getAttributeName(i).let { if (it !in STYLE && it !in PLACE) no("The attribute $it of <$name> is not allowed.") }
                        fun value(key: String): String? = parser.getAttributeValue(null, key)
                        fun length(key: String, usual: Float = 0f) = value(key)?.let { it.toFloatOrNull()?.takeIf { n -> n.isFinite() && abs(n) < 1e5f } ?: no("$key=\"$it\" of <$name> is not a plain number.") } ?: usual
                        val look = looks.last().let { up -> Look(
                            value("fill") ?: up.fill, value("stroke") ?: up.stroke, length("stroke-width", up.width), value("stroke-dasharray") ?: up.dash,
                            up.opacity * length("opacity", 1f).coerceIn(0f, 1f), length("font-size", up.size), value("font-weight")?.let { it == "bold" } ?: up.bold, value("text-anchor") ?: up.anchor,
                        ) }
                        canvas.save()
                        value("transform")?.let { canvas.concat(matrix(it, ::no)) }
                        looks += look
                        if (name == "svg") {
                            if (scale > 0) no("Only one <svg>.")
                            val view = value("viewBox")?.let { NUMBER.findAll(it).map { n -> n.value.toFloat() }.toList() }?.takeIf { it.size == 4 && it[2] > 0 && it[3] > 0 } ?: no("Give a viewBox. The area is ${box.width().toInt()} x ${box.height().toInt()}.")
                            scale = minOf(box.width() / view[2], box.height() / view[3])
                            canvas.clipRect(box)
                            canvas.translate(box.centerX() - view[2] * scale / 2, box.centerY() - view[3] * scale / 2)
                            canvas.scale(scale, scale)
                            canvas.translate(-view[0], -view[1])
                        } else if (scale == 0f) no("Begin with <svg viewBox=\"...\">.")
                        else if (name != "g") {
                            if (++shapes > MAX_SHAPES) no("Too many shapes. At most $MAX_SHAPES.")
                            if (name == "text") {
                                val x = length("x"); val y = length("y")
                                if (look.size * scale < MIN_TEXT) no("font-size ${look.size} is too small to read here. Use at least ${(MIN_TEXT / scale).toInt() + 1}.")
                                val words = parser.nextText()
                                val font = DisasterPanel.paint(look.size, look.bold, SlideColors.of(look.fill, at)).apply { alpha = (look.opacity * 255).toInt() }
                                val wide = font.measureText(words)
                                val left = when (look.anchor) { "middle" -> x - wide / 2; "end" -> x - wide; else -> x }
                                val corners = floatArrayOf(left, y, left + wide, y).also(canvas.matrix::mapPoints)
                                if (corners[0] < box.left - 2 || corners[2] > box.right + 2) no("The text \"$words\" goes beyond the edge.")
                                canvas.drawText(words, left, y, font)
                                // nextText has gone to the end of the element.
                                looks.removeLast()
                                canvas.restore()
                            } else canvas.shape(look, at, Path().apply {
                                when (name) {
                                    "rect" -> length("x").let { x -> length("y").let { y -> addRoundRect(x, y, x + length("width"), y + length("height"), length("rx"), length("ry", length("rx")), Path.Direction.CW) } }
                                    "circle" -> addCircle(length("cx"), length("cy"), length("r"), Path.Direction.CW)
                                    "ellipse" -> addOval(length("cx") - length("rx"), length("cy") - length("ry"), length("cx") + length("rx"), length("cy") + length("ry"), Path.Direction.CW)
                                    "line" -> { moveTo(length("x1"), length("y1")); lineTo(length("x2"), length("y2")) }
                                    "path" -> addPath(path(value("d").orEmpty(), ::no))
                                    else -> {
                                        val p = NUMBER.findAll(value("points").orEmpty()).map { it.value.toFloat() }.toList()
                                        for (i in 0 until p.size / 2) if (i == 0) moveTo(p[0], p[1]) else lineTo(p[2 * i], p[2 * i + 1])
                                        if (name == "polygon") close()
                                    }
                                }
                            }, filled = name != "line")
                        }
                    }
                    XmlPullParser.END_TAG -> { looks.removeLast(); canvas.restore() }
                }
            }
            if (shapes == 0) no("There is nothing to draw.")
        } catch (e: XmlPullParserException) {
            no("This is not valid XML, near line ${e.lineNumber}.")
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
            val dash = NUMBER.findAll(look.dash).map { n -> n.value.toFloat() }.filter { n -> n > 0 }.toList()
            if (dash.isNotEmpty()) { it.strokeCap = Paint.Cap.BUTT; it.pathEffect = DashPathEffect((if (dash.size % 2 == 0) dash else dash + dash).toFloatArray(), 0f) }
        })
    }

    private fun matrix(value: String, no: (String) -> Nothing) = Matrix().apply {
        for (step in Regex("""(\w+)\s*\(([^)]*)\)""").findAll(value)) {
            val n = NUMBER.findAll(step.groupValues[2]).map { it.value.toFloat() }.toList()
            when (step.groupValues[1]) {
                "translate" -> preTranslate(n.getOrElse(0) { 0f }, n.getOrElse(1) { 0f })
                "scale" -> preScale(n.getOrElse(0) { 1f }, n.getOrElse(1) { n.getOrElse(0) { 1f } })
                "rotate" -> preRotate(n.getOrElse(0) { 0f }, n.getOrElse(1) { 0f }, n.getOrElse(2) { 0f })
                else -> no("transform allows only translate, scale and rotate.")
            }
        }
    }

    private fun path(d: String, no: (String) -> Nothing): Path = Path().apply {
        var x = 0f; var y = 0f; var sx = 0f; var sy = 0f; var cx = 0f; var cy = 0f
        var before = ' '
        for (part in Regex("""([MmLlHhVvCcSsQqTtAaZz])([^MmLlHhVvCcSsQqTtAaZz]*)""").findAll(d)) {
            var command = part.groupValues[1][0]
            val big = command.uppercaseChar()
            // The two flags of an arc can stand without a space, which is refused rather than misread.
            val n = NUMBER.findAll(part.groupValues[2]).map { it.value.toFloat() }.toList()
            val each = mapOf('M' to 2, 'L' to 2, 'H' to 1, 'V' to 1, 'C' to 6, 'S' to 4, 'Q' to 4, 'T' to 2, 'A' to 7, 'Z' to 0).getValue(big)
            if (each == 0) { close(); x = sx; y = sy; before = 'Z'; continue }
            if (n.isEmpty() || n.size % each != 0) no("The path command $command needs $each numbers.")
            for (p in n.chunked(each)) {
                val low = command.isLowerCase()
                val ox = if (low) x else 0f
                val oy = if (low) y else 0f
                val mirrorX = 2 * x - cx; val mirrorY = 2 * y - cy
                var kx = x; var ky = y
                val end = when (big) { 'H' -> p[0] + ox to y; 'V' -> x to p[0] + oy; else -> p[each - 2] + ox to p[each - 1] + oy }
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
