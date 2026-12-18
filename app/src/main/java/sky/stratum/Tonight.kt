package sky.stratum

import java.time.*
import kotlin.math.*
import kotlinx.coroutines.*

enum class SkyGroup {
    ALL, NEBULAE, GALAXIES, CLUSTERS, STARS, SAVED;

    fun includes(t: Target, saved: Set<String>) = when (this) {
        ALL -> true
        NEBULAE -> t.kind in listOf(5, 6, 7, 15)
        GALAXIES -> t.kind == 8 || t.kind == 14
        CLUSTERS -> t.kind == 3 || t.kind == 4
        STARS -> t.kind in listOf(0, 1, 17)
        SAVED -> t.name in saved
    }
}

// A night belongs to the local date on which it starts, even after midnight.
fun nightDate(at: ZonedDateTime, site: Limits): LocalDate {
    if (at.hour >= 12) return at.toLocalDate()
    val ms = at.toInstant().toEpochMilli()
    val sunAlt = solarSystem(ms)[0].date(ms).alt(site.lat,site.lon,ms)
    return if (sunAlt < -6) at.toLocalDate().minusDays(1) else at.toLocalDate()
}

data class SkyTick(val ms: Long, val sunAlt: Double, val moon: Target, val moonAlt: Double)
data class NightSky(val site: Limits, val ticks: List<SkyTick>, val midnight: Long) {
    companion object {
        suspend fun load(site: Limits, day: LocalDate, zone: ZoneId): NightSky {
            val start = day.atTime(12, 0).atZone(zone)
            val end = day.plusDays(1).atTime(12, 0).atZone(zone)
            val ticks = (0L..Duration.between(start, end).toMinutes() step 10).map { minutes ->
                currentCoroutineContext().ensureActive()
                val ms = start.plusMinutes(minutes).toInstant().toEpochMilli()
                val sky = solarSystem(ms)
                fun altitude(i: Int) = sky[i].date(ms).alt(site.lat, site.lon, ms)
                SkyTick(ms, altitude(0), sky[3], altitude(3))
            }
            return NightSky(site, ticks, day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
        }
    }
}

data class SkyFilter(val sun: Int = -12, val moon: Int = 30, val half: Int = 0) {
    init {
        require(sun in -90..0 && moon in 0..180 && half in 0..2)
    }
    fun dark(t: SkyTick, midnight: Long) = t.sunAlt <= sun &&
        (half != 1 || t.ms <= midnight) && (half != 2 || t.ms >= midnight)

    fun draftWindow(start: Long, end: Long): Map<String, String> {
        require(end > start)
        return mapOf("after" to "", "before" to "", "altFloor" to "", "moonMax" to "",
            "sunMax" to sun.toString(), "moonMin" to moon.toString(),
            "startAt" to Instant.ofEpochMilli(start).toString(), "stopAt" to Instant.ofEpochMilli(end).toString())
    }
}

data class SkyWindow(val first: Int, val last: Int, val peak: Int, val altitude: Double) {
    val minutes get() = (last - first) * 10
}
data class NightPick(val target: Target, val windows: List<SkyWindow>) {
    val best = windows.maxWithOrNull(compareBy<SkyWindow> { it.minutes }.thenBy { it.altitude })
}

// Use a single precession epoch for the night. The scheduler independently
// reevaluates coordinates, constraints and exposure duration at execution time.
class NightSearch(val sky: NightSky, val filter: SkyFilter) {
    private val site = sky.site
    private val dark = sky.ticks.map { filter.dark(it, sky.midnight) }
    private val moonVectors = sky.ticks.map { it.moon.direction() }
    private val maxDot = cos(filter.moon * rad)
    private val s = sin(site.lat * rad)
    private val c = cos(site.lat * rad)

    fun assess(t: Target): NightPick {
        val eod = t.date(sky.midnight)
        val u = t.direction()
        val sinDec = sin(eod.dec * rad)
        val cosDec = cos(eod.dec * rad)
        val windows = mutableListOf<SkyWindow>()
        var first = -1
        var peak = 0
        var high = -90.0
        fun altitude(i: Int): Double? {
            if (!dark[i] || (filter.moon > 0 && (u dot moonVectors[i]) > maxDot)) return null
            val ha = eod.ha(site.lon, sky.ticks[i].ms)
            if (site.hour != null && abs(ha) > site.hour * 15) return null
            val a = cosDec * cos(ha * rad)
            val alt = asin((sinDec*s + a*c).coerceIn(-1.0, 1.0)) / rad
            if (alt !in site.min..site.max) return null
            if (site.mask.isNotEmpty()) {
                val az = atan2(-cosDec*sin(ha*rad), sinDec*c - a*s) / rad
                if (alt < site.floor(az)) return null
            }
            return alt
        }
        for (i in 0..sky.ticks.size) {
            val alt = if (i == sky.ticks.size) null else altitude(i)
            if (alt == null) {
                if (first >= 0 && i - first >= 2) windows.add(SkyWindow(first, i-1, peak, high))
                first = -1
            } else {
                if (first == -1 || alt > high) {
                    high = alt
                    peak = i
                }
                if (first == -1) first = i
            }
        }
        return NightPick(t, windows)
    }

    suspend fun find(catalog: List<Target>, group: SkyGroup, saved: Set<String>, magnitude: Int?,
                     query: String, byDuration: Boolean): List<NightPick> {
        val q = query.replace(" ", "")
        val matches = mutableListOf<NightPick>()
        for ((i, t) in catalog.withIndex()) {
            if (i % 64 == 0) currentCoroutineContext().ensureActive()
            if (!group.includes(t, saved)) continue
            if (group != SkyGroup.SAVED && magnitude != null && (t.magnitude ?: 99.0) > magnitude) continue
            if (q.isNotEmpty() && !(t.name + t.alias).replace(" ", "").contains(q, true)) continue
            val pick = assess(t)
            if (pick.best != null || group == SkyGroup.SAVED) matches.add(pick)
        }
        return matches.sortedWith(compareByDescending<NightPick> { it.best != null }
            .thenByDescending { if (byDuration) it.best?.minutes else 0 }
            .thenBy { it.target.magnitude ?: 99.0 }.thenBy { it.target.name })
    }
}
