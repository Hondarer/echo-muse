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

    /** The middle of the corners of the largest outline, as latitude and longitude. Good enough to place a label. */
    val middle: Pair<Double, Double> by lazy {
        val largest = outlines.maxBy { it.size }
        val count = largest.size / 2
        (0 until count).sumOf { largest[2 * it + 1].toDouble() } / count to (0 until count).sumOf { largest[2 * it].toDouble() } / count
    }
}

/** Reads lines of "code, name, English name, outlines", divided by tabs. Outlines are "longitude,latitude" in 1/1000 degrees. */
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

    companion object {
        const val ASSET = "disaster/areas.tsv"
        private const val KM_PER_DEGREE = 111.2

        fun distanceKm(latitude1: Double, longitude1: Double, latitude2: Double, longitude2: Double): Double = KM_PER_DEGREE * hypot(
            latitude1 - latitude2, (longitude1 - longitude2) * cos(Math.toRadians((latitude1 + latitude2) / 2)),
        )
    }
}
