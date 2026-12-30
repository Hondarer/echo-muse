package jp.nuits.echomuse.service

import java.time.Duration
import java.time.Instant

/** Reads the rain radar for the standby cards. The maps have several times as many files, so they are read only while it rains or is about to. */
internal class RainWatch(private val radar: RainSource, private val clock: () -> Instant = Instant::now) {
    @Volatile private var last: Rain? = null
    private var region: Region? = null
    private var asked: Instant? = null

    /** The rain from now on, or null if nothing is known. */
    fun now(region: Region?): Rain? = last?.takeIf { it.region == region }?.from(clock())

    /** With the maps, while it rains at the place of the user or is about to. */
    fun map(region: Region?): Rain? =
        last?.takeIf { it.region == region && it.maps && Duration.between(it.time, clock()) < MAP_AGE && it.from(clock())?.wet == true }

    /** Reads the radar if it is time to. Call it often. */
    suspend fun update(region: Region, maps: Boolean) {
        val wet = now(region)?.wet == true
        val due = asked?.plus(if (wet || this.region == region && now(region) == null) WET else DRY)
        if (this.region == region && due != null && clock() < due) return
        this.region = region
        asked = clock()
        var fresh = radar.load(region, maps && wet)
        if (maps && fresh != null && !fresh.maps && fresh.from(clock())?.wet == true) fresh = radar.load(region) ?: fresh
        last = fresh ?: last
    }

    companion object {
        /** While it rains or is about to, and after a failure. */
        val WET: Duration = Duration.ofMinutes(10)
        val DRY: Duration = Duration.ofMinutes(30)
        /** An older map tells nothing about now. */
        private val MAP_AGE: Duration = Duration.ofMinutes(25)
    }
}
