package jp.nuits.echomuse.service

import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Made-up reports around the region of the user, to try the screens and the voice before real ones can be received. */
internal class DisasterSamples(private val region: Region, private val areas: MapAreas, private val coasts: MapAreas, private val text: (Text) -> String) {
    enum class Text { HEAVY_RAIN, HEAVY_RAIN_DANGER, THUNDER, STRONG_WIND, PERIOD, EPICENTER, NO_TSUNAMI }

    private val home = areas.at(region.latitude, region.longitude)

    fun warnings(now: Instant, danger: Boolean): RegionWarnings {
        val near = areas.all.filter { it !== home }.sortedBy { distance(it, region.latitude, region.longitude) }.take(3)
        return RegionWarnings(
            home.code, now,
            listOf(
                Warning(text(if (danger) Text.HEAVY_RAIN_DANGER else Text.HEAVY_RAIN), if (danger) 4 else 3),
                Warning(text(Text.THUNDER), 2), Warning(text(Text.STRONG_WIND), 2),
            ),
            text(Text.PERIOD), near.associate { it.code to if (danger) 3 else 2 } + (home.code to if (danger) 4 else 3), sample = true,
        )
    }

    /** [strong] shakes the region of the user with 5弱, otherwise with 3. */
    fun quake(now: Instant, strong: Boolean, id: String = UUID.randomUUID().toString()): Quake {
        val latitude = region.latitude - 0.2
        val longitude = region.longitude + 1.3
        val epicenterKm = MapAreas.distanceKm(region.latitude, region.longitude, latitude, longitude)
        val levels = Shaking.entries
        val home = if (strong) Shaking.FIVE_LOW else Shaking.THREE
        val places = areas.all.mapNotNull { area ->
            val (middleLatitude, middleLongitude) = area.middle
            // One step weaker or stronger for each 60 km that the place is farther or nearer than the user.
            val steps = (distance(area, latitude, longitude) - epicenterKm) / 60
            levels.getOrNull((home.ordinal - Math.round(steps).toInt()).coerceAtMost(home.ordinal + 1))
                ?.let { ShakenPlace(area.name, middleLatitude, middleLongitude, it) }
        }.filter { it.name != this.home.name } + ShakenPlace(this.home.name, region.latitude, region.longitude, home)
        return Quake(
            id, now.minus(Duration.ofMinutes(4)), now, text(Text.EPICENTER), latitude, longitude,
            if (strong) 6.4 else 5.2, 40, places.maxOf { it.shaking }, home, places, text(Text.NO_TSUNAMI), sample = true,
        )
    }

    /** The first report: no epicenter, and only what shook with 3 or more. */
    fun early(now: Instant): Quake = quake(now, strong = false).let { quake ->
        quake.copy(place = "", latitude = null, longitude = null, magnitude = null, depthKm = null, tsunami = "", places = quake.places.filter { it.shaking >= Shaking.THREE })
    }

    /** The coast of the user has the warning, or the nearest one if the user lives inland, and those around an advisory. */
    fun tsunami(now: Instant, warning: Boolean): Tsunami {
        val byDistance = coasts.all.sortedBy { it.distanceKm(region.latitude, region.longitude) }
        val near = coasts.coastsOf(region.latitude, region.longitude).ifEmpty { byDistance.take(1) }.map { it.code }
        return Tsunami(now, byDistance.take(7).mapIndexed { i, coast ->
            val strong = warning && (coast.code in near || i < 3)
            CoastTsunami(
                coast.code, coast.name, if (strong) TsunamiLevel.WARNING else TsunamiLevel.ADVISORY,
                now.plus(Duration.ofMinutes(20L + 10 * i)).truncatedTo(ChronoUnit.MINUTES), height = if (strong) "3m" else "1m",
            )
        }, near, sample = true)
    }

    private fun distance(area: MapArea, latitude: Double, longitude: Double) =
        area.middle.let { (middleLatitude, middleLongitude) -> MapAreas.distanceKm(latitude, longitude, middleLatitude, middleLongitude) }
}
