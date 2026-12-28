package jp.nuits.echomuse.service

import kotlin.math.cos
import kotlin.math.hypot

/** An area for which the weather warnings of Japan are given, with the outlines of its islands and mainland. */
internal class MapArea(val code: String, val name: String, val english: String, val outlines: List<FloatArray>) {
    /** Outlines hold longitude and latitude in turn. */
    fun contains(latitude: Double, longitude: Double): Boolean = outlines.any { points ->
        var inside = false
        var j = points.size - 2
        for (i in points.indices step 2) {
            val (x1, y1) = points[i] to points[i + 1]
            val (x2, y2) = points[j] to points[j + 1]
            if ((y1 > latitude) != (y2 > latitude) && longitude < (x2 - x1) * (latitude - y1) / (y2 - y1) + x1) inside = !inside
            j = i
        }
        inside
    }

    /** How far a place is from the lines. Coasts have long straight parts, so the corners alone are not enough. */
    fun distanceKm(latitude: Double, longitude: Double): Double = outlines.minOf { points ->
        if (points.size == 2) MapAreas.distanceKm(latitude, longitude, points[1].toDouble(), points[0].toDouble())
        else (0 until points.size - 2 step 2).minOf { i ->
            val shrink = cos(Math.toRadians(latitude))
            val x = (points[i] - longitude) * shrink
            val y = points[i + 1] - latitude
            val dx = (points[i + 2] - points[i]) * shrink
            val dy = (points[i + 3] - points[i + 1]).toDouble()
            val length = dx * dx + dy * dy
            val along = if (length == 0.0) 0.0 else (-(x * dx + y * dy) / length).coerceIn(0.0, 1.0)
            hypot(x + along * dx, y + along * dy) * MapAreas.KM_PER_DEGREE
        }
    }

    /** The middle of the corners of the largest outline, as latitude and longitude. Good enough to place a label. */
    val middle: Pair<Double, Double> by lazy {
        val largest = outlines.maxBy { it.size }
        val count = largest.size / 2
        (0 until count).sumOf { largest[2 * it + 1].toDouble() } / count to (0 until count).sumOf { largest[2 * it].toDouble() } / count
    }
}

/** Reads lines of "code, name, English name (empty if there is none), outlines", divided by tabs. Outlines are "longitude,latitude" in 1/1000 degrees. */
internal class MapAreas(lines: Sequence<String>) {
    val all: List<MapArea> = lines.filter { it.isNotBlank() }.map { line ->
        val fields = line.split('\t')
        MapArea(fields[0], fields[1], fields[2], fields.drop(3).filter { it.isNotEmpty() }.map { outline ->
            val numbers = outline.split(' ', ',')
            FloatArray(numbers.size) { numbers[it].toInt() / 1000f }
        })
    }.toList()

    /** The area of a place. Simplified coasts can miss places at the sea, so the nearest area counts for them. */
    fun at(latitude: Double, longitude: Double): MapArea = all.firstOrNull { it.contains(latitude, longitude) } ?: all.minBy { area ->
        area.outlines.minOf { points ->
            (points.indices step 2).minOf { distanceKm(latitude, longitude, points[it + 1].toDouble(), points[it].toDouble()) }
        }
    }

    /** The coasts whose tsunami warnings are for this place, nearest first. Empty far from the sea. Only for [COASTS]. */
    fun coastsOf(latitude: Double, longitude: Double): List<MapArea> {
        val near = all.map { it to it.distanceKm(latitude, longitude) }.sortedBy { it.second }
        val reach = minOf(near.first().second + BORDER_KM, COAST_KM)
        return near.filter { it.second <= reach }.map { it.first }
    }

    companion object {
        const val ASSET = "disaster/areas.tsv"
        /** The areas of the first reports on an earthquake. */
        const val QUAKE_AREAS = "disaster/quake-areas.tsv"
        /** The coasts for which tsunami warnings are given, as open lines. */
        const val COASTS = "disaster/coasts.tsv"
        private const val COAST_KM = 20.0
        /** A place where two coasts meet belongs to both. */
        private const val BORDER_KM = 3.0
        const val KM_PER_DEGREE = 111.2

        fun distanceKm(latitude1: Double, longitude1: Double, latitude2: Double, longitude2: Double): Double = KM_PER_DEGREE * hypot(
            latitude1 - latitude2, (longitude1 - longitude2) * cos(Math.toRadians((latitude1 + latitude2) / 2)),
        )
    }
}
