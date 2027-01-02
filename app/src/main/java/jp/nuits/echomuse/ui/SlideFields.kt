package jp.nuits.echomuse.ui

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

private fun problem(at: String, why: String): Nothing = throw SlideProblem(at, why)

private fun Any?.words(at: String): String {
    if (this !is String || isBlank()) problem(at, "Give non-empty text.")
    return this
}

private fun Any?.amount(at: String): Double {
    val n = (this as? Number)?.toDouble()
    if (n == null || !n.isFinite() || abs(n) > 1e12) problem(at, "Give a finite number between -1e12 and 1e12.")
    return n
}

private fun Any?.cell(at: String) {
    if (this is Number) amount(at) else words(at)
}

private fun JSONObject.index(key: String, range: IntRange, at: String) {
    if (!has(key)) return
    val n = opt(key).amount(at)
    if (n % 1 != 0.0 || n.toInt() !in range) problem(at, "Give an integer from ${range.first} to ${range.last}.")
}

private fun Any?.fields(at: String) = this as? JSONObject ?: problem(at, "Give an object.")

private fun Any?.array(at: String, most: Int): JSONArray {
    if (this !is JSONArray || length() !in 1..most) problem(at, "Give a list of 1 to $most items.")
    return this
}

private inline fun JSONArray.each(at: String, check: (Any?, String) -> Unit) {
    for (i in 0 until length()) check(opt(i), "$at[$i]")
}

// Bound nesting before asking org.json to serialize even fields we do not draw.
private fun checkDepth(value: Any?, depth: Int) {
    if (depth > 16) problem("slide", "Remove deeply nested fields.")
    when (value) {
        is JSONObject -> value.keys().forEach { checkDepth(value.opt(it), depth + 1) }
        is JSONArray -> for (i in 0 until value.length()) checkDepth(value.opt(i), depth + 1)
        is String -> if (value.length > 16384) problem("slide", "Keep the slide within 16384 bytes.")
    }
}

/** Check types before org.json can turn a wrong value into a string or a default. */
internal fun checkSlide(slide: JSONObject) {
    checkDepth(slide, 0)
    slide.opt("title").words("title")
    if (slide.has("detail")) slide.opt("detail").words("detail")
    slide.index("left_percent", 30..70, "left_percent")
    slide.opt("parts").array("parts", 2).each("parts") { raw, at ->
        val part = raw.fields(at)
        val type = part.opt("type").words("$at.type")
        for (key in listOf("title", "unit", "tone")) if (part.has(key)) part.opt(key).words("$at.$key")
        if (part.has("tone")) SlideColors.of(part.getString("tone"), "$at.tone")
        when (type) {
            "text" -> part.opt("text").words("$at.text")
            "image" -> part.opt("path").words("$at.path")
            "drawing" -> part.opt("svg").words("$at.svg")
            "usage" -> part.opt("items").also {
                val most = if (slide.getJSONArray("parts").length() > 1) 4 else 8
                if (it is JSONArray && it.length() > most) problem("$at.items", "$most fit here: 8 in a slide with one part, and 4 in each of two parts. Put the others into another slide. Do not add them up.")
            }.array("$at.items", 8).each("$at.items") { value, path ->
                val item = value.fields(path)
                item.opt("name").words("$path.name")
                val period = UsagePeriod.of(item.opt("period").words("$path.period")) ?: problem("$path.period", "Use one of: ${UsagePeriod.keys}.")
                if (!item.isNull(period.end)) item.opt(period.end).words("$path.${period.end}")
                if (!item.isNull(period.wrongEnd)) problem("$path.${period.wrongEnd}", "Use resets for 5h, week and month, and expires for once.")
                if (item.has("unit")) item.opt("unit").words("$path.unit")
                val limit = if (item.has("limit")) item.opt("limit").amount("$path.limit") else 100.0
                // Less would overflow the percentage.
                if (limit < .01) problem("$path.limit", "Use 0.01 or more.")
                if (item.has("used") == item.has("left")) problem(path, "Give either used or left.")
                val key = if (item.has("left")) "left" else "used"
                val figure = item.opt(key).amount("$path.$key")
                if (figure < 0) problem("$path.$key", "Use 0 or more.")
                if (key == "left" && figure > limit) problem("$path.left", "Use at most the limit, which is 100 (percent) if you give none.")
                if (figure / limit > 9.99) problem("$path.$key", "This is more than 999% of the limit. Check both.")
            }
            "list", "steps", "numbers", "bars" -> {
                val most = when (type) { "numbers" -> 3; "bars" -> 7; else -> 6 }
                val items = part.opt("items").array("$at.items", most)
                if (type == "bars") part.index("mark", 1..items.length(), "$at.mark")
                items.each("$at.items") { value, path ->
                    if (value is JSONObject && value.has("note")) value.opt("note").words("$path.note")
                    when (type) {
                        "numbers" -> {
                            val item = value.fields(path)
                            item.opt("label").words("$path.label")
                            item.opt("value").cell("$path.value")
                            if (item.has("tone")) SlideColors.of(item.opt("tone").words("$path.tone"), "$path.tone")
                        }
                        "bars" -> {
                            val item = value.fields(path)
                            item.opt("name").words("$path.name")
                            if (item.opt("value").amount("$path.value") < 0) problem("$path.value", "Use 0 or more.")
                        }
                        else -> if (value is JSONObject) value.opt("text").words("$path.text") else value.words(path)
                    }
                }
            }
            "table" -> {
                val columns = part.opt("columns").array("$at.columns", 5)
                columns.each("$at.columns") { cell, path ->
                    // The corner above the row headings can be blank.
                    if (cell != "" || path != "$at.columns[0]" || columns.length() == 1) cell.words(path)
                }
                part.index("mark", 1..columns.length(), "$at.mark")
                part.opt("rows").array("$at.rows", 6).each("$at.rows") { row, path ->
                    if (row !is JSONArray || row.length() != columns.length()) problem(path, "Give ${columns.length()} cells.")
                    row.each(path) { cell, field -> cell.cell(field) }
                }
            }
            "line" -> {
                val labels = part.opt("labels").array("$at.labels", 31)
                labels.each("$at.labels") { label, path -> label.words(path) }
                if (part.has("from")) part.opt("from").amount("$at.from")
                part.opt("series").array("$at.series", 3).each("$at.series") { value, path ->
                    val series = value.fields(path)
                    val points = series.opt("values")
                    if (points !is JSONArray || points.length() != labels.length()) problem("$path.values", "Give ${labels.length()} values.")
                    points.each("$path.values") { point, field -> if (point !== JSONObject.NULL) point.amount(field) }
                    series.opt("name").words("$path.name")
                }
            }
            else -> problem("$at.type", "Unknown type \"${type.take(40)}\". See echo_muse.slide.guide.")
        }
    }
    if (slide.toString().toByteArray().size > 16384) problem("slide", "Keep the slide within 16384 bytes.")
}
