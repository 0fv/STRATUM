package sky.stratum

import kotlin.math.abs

internal const val REVERSE_MOTION = "TELESCOPE_REVERSE_MOTION"

// Local pad swaps select an INDI command. The driver's axis reversal acts
// on that command, so test the resulting direction in equatorial coordinates.
internal fun MountDirection.skyDirection(reverse: Prop?): MountDirection? {
    if (reverse == null) return this
    if (reverse.state !in setOf("Idle", "Ok") || reverse.writeOnly) return null
    return when (reverse.fields["REVERSE_$axis"]) {
        "On" -> flipped(true, true)
        "Off" -> this
        else -> null
    }
}

internal enum class HandBoundary { FREE, LOW, HIGH, HOUR, INVALID }

internal data class HandLimits(
    val boundary: HandBoundary,
    val allowed: Set<MountDirection>,
    val altitude: Double = Double.NaN,
    val clearance: Double = Double.NaN,
)

// Probe one arcsecond on the selected axis, at a fixed time. Comparing
// positions at different times would include Earth's rotation in the test.
private const val AXIS_STEP = 1.0 / 3600
private const val EPS = 1e-9

internal fun Limits.handLimits(current: Target, now: Long): HandLimits {
    val invalid = HandLimits(HandBoundary.INVALID, emptySet())
    if (current.ra !in 0.0..360.0 || current.dec !in -90.0..90.0) return invalid
    fun outsideHour(p: Target) = hour != null && abs(p.ha(lon, now)) > hour * 15
    if (outsideHour(current)) return HandLimits(HandBoundary.HOUR, emptySet())

    val here = current.horizontal(lat, lon, now)
    val lower = floor(here.az)
    if (lower >= max) return invalid
    val clearance = here.alt - lower
    val boundary = when {
        clearance <= EPS -> HandBoundary.LOW
        here.alt >= max - EPS -> HandBoundary.HIGH
        else -> return HandLimits(HandBoundary.FREE, MountDirection.entries.toSet(), here.alt, clearance)
    }
    val allowed = MountDirection.entries.filterTo(mutableSetOf()) { dir ->
        val next = when (dir) {
            MountDirection.NORTH -> current.copy(dec = current.dec + AXIS_STEP)
            MountDirection.SOUTH -> current.copy(dec = current.dec - AXIS_STEP)
            MountDirection.EAST -> current.copy(ra = current.ra + AXIS_STEP)
            MountDirection.WEST -> current.copy(ra = current.ra - AXIS_STEP)
        }
        if (next.dec !in -90.0..90.0 || outsideHour(next)) return@filterTo false
        val there = next.horizontal(lat, lon, now)
        val nextClearance = there.alt - floor(there.az)
        if (boundary == HandBoundary.LOW) {
            there.alt > here.alt + EPS && there.alt <= max && nextClearance > clearance + EPS
        } else {
            there.alt < here.alt - EPS && nextClearance >= 0
        }
    }
    return HandLimits(boundary, allowed, here.alt, clearance)
}

// One instance per hold. A recovering move must not introduce a new
// violation. Use the best readback to detect even a gradual drift away.
internal class HandLimitGuard {
    private var previous: HandBoundary? = null
    private var bestHeight = Double.NEGATIVE_INFINITY
    private var bestClearance = Double.NEGATIVE_INFINITY
    private var lastRevision: Long? = null
    private var lastUpdate = 0L

    fun checkMove(state: HandLimits, direction: MountDirection, revision: Long, nanos: Long) {
        check(direction in state.allowed) { "LIMIT · ${state.boundary} · ${direction.letter}" }
        if (state.boundary != HandBoundary.FREE) {
            check(previous == null || previous == state.boundary) { "ALT" }
            // A new wall-clock time on the same coordinates is not a new
            // measurement. Sidereal drift alone could trip the trend check.
            if (revision == lastRevision) {
                check(nanos - lastUpdate < 3_000_000_000L) { "EQUATORIAL_EOD_COORD · no update" }
                return
            }
            lastRevision = revision
            lastUpdate = nanos
            // Allow a few arcseconds of rounding in mount telemetry.
            val tolerance = 3.0 / 3600
            val low = state.boundary == HandBoundary.LOW
            val height = if (low) state.altitude else -state.altitude
            check(height >= bestHeight - tolerance &&
                (!low || state.clearance >= bestClearance - tolerance)) { "ALT · ${state.altitude.f(3)}°" }
            bestHeight = maxOf(bestHeight, height)
            bestClearance = maxOf(bestClearance, state.clearance)
        }
        previous = state.boundary
    }
}
