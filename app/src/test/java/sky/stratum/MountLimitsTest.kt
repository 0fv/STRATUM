package sky.stratum

import org.junit.Assert.*
import org.junit.Test
import sky.stratum.MountDirection.*

class MountLimitsTest {
    private val now = 1700000000000L
    private val limits = Limits(30.768333, 103.533889, 20.0, 80.0, null, emptyList())
    private fun at(ha: Double, dec: Double): Target {
        val lst = Target("", 0.0, 0.0).ha(limits.lon, now)
        return Target("M", (lst - ha).mod(360.0), dec)
    }

    @Test fun previousOnStepPointingAndOppositeSideOfMeridian() {
        val west = at(121.95, 68.7981)
        val low = limits.handLimits(west, now)
        assertEquals(18.21, low.altitude, 0.01)
        assertEquals(HandBoundary.LOW, low.boundary)
        assertEquals(setOf(NORTH, EAST), low.allowed)
        assertEquals(setOf(NORTH, WEST), limits.handLimits(at(-121.95, 68.7981), now).allowed)
        assertNotNull(limits.reject(west, now))
        assertEquals(MountDirection.entries.toSet(), limits.handLimits(at(0.0, 68.7981), now).allowed)
    }

    @Test fun upperBoundaryAndExactEdges() {
        val high = limits.handLimits(at(4.0, 35.0), now)
        assertEquals(HandBoundary.HIGH, high.boundary)
        assertEquals(setOf(NORTH, WEST), high.allowed)
        val p = at(121.95, 68.7981)
        val alt = p.horizontal(limits.lat, limits.lon, now).alt
        assertEquals(setOf(NORTH, EAST), limits.copy(min = alt).handLimits(p, now).allowed)
        assertEquals(setOf(SOUTH, WEST), limits.copy(min = 0.0, max = alt).handLimits(p, now).allowed)
    }

    @Test fun maskAndHourLimitDoNotGetBypassed() {
        val p = at(121.95, 68.7981)
        val strict = limits.copy(hour = 6.0)
        assertEquals(HandBoundary.HOUR, strict.handLimits(p, now).boundary)
        assertTrue(strict.handLimits(p, now).allowed.isEmpty())
        val mask = limits.copy(min = 0.0, mask = listOf(0.0,0.0,0.0,0.0,0.0,0.0,0.0,75.0))
        assertEquals(HandBoundary.LOW, mask.handLimits(p, now).boundary)
        assertEquals(setOf(NORTH), mask.handLimits(p, now).allowed)
        assertTrue(limits.handLimits(p.copy(dec = Double.NaN), now).allowed.isEmpty())
        assertTrue(limits.handLimits(p.copy(ra = Double.POSITIVE_INFINITY), now).allowed.isEmpty())
    }

    @Test fun localSwapAndDriverReverseApplyOnceEach() {
        val reverse = Prop("M", REVERSE_MOTION, "Switch", "Ok",
            mapOf("REVERSE_NS" to "On", "REVERSE_WE" to "Off"), true)
        assertEquals(SOUTH, NORTH.skyDirection(reverse))
        assertEquals(NORTH, NORTH.flipped(true, false).skyDirection(reverse))
        assertEquals(WEST, EAST.flipped(false, true).skyDirection(reverse))
        assertNull(NORTH.skyDirection(reverse.copy(state = "Alert")))
        assertEquals(NORTH, NORTH.skyDirection(null))
    }

    @Test fun heldMovesRecheckDirectionProgressAndReadback() {
        val state = limits.handLimits(at(121.95, 68.7981), now)
        val guard = HandLimitGuard()
        guard.checkMove(state, EAST, 1, 0)
        val stale = limits.handLimits(at(121.95, 68.7981), now + 1500)
        guard.checkMove(stale, EAST, 1, 1_500_000_000)
        assertTrue(runCatching { guard.checkMove(stale, EAST, 1, 3_000_000_000) }.isFailure)
        val worse = limits.handLimits(at(122.0, 68.7981), now)
        assertTrue(runCatching { guard.checkMove(worse, EAST, 2, 4_000_000_000) }.isFailure)
        val other = limits.handLimits(at(-121.95, 68.7981), now)
        assertTrue(runCatching { guard.checkMove(other, EAST, 3, 5_000_000_000) }.isFailure)
        val good = limits.handLimits(at(100.0, 68.7981), now)
        guard.checkMove(good, EAST, 4, 6_000_000_000)
        assertTrue(runCatching { guard.checkMove(state, EAST, 5, 7_000_000_000) }.isFailure)
    }
}
