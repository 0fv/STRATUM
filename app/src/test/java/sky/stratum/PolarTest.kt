package sky.stratum

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class PolarTest {
    @Test
    fun knobsAndTracking() {
        for (lat in listOf(-35.0, 45.0)) for (step in listOf(20.0, -20.0)) {
            val sign = sign(lat)
            val up = Ray(0.0, 0.0, 1.0)
            val trueAxis = celestialPole(lat) * sign
            val east = Ray(sign, 0.0, 0.0)
            val bad = trueAxis.rotate(east, 1.2).rotate(up, -2.4)
            val field = Ray(.1, .8 * sign, .6).unit()
            val f = PolarFit((-2..0).map { field.rotate(bad, step * it) }, lat)
            assertEquals(72.0, f.error().alt, 1e-7)
            assertEquals(144.0, f.error().az, 1e-7)
            val tracked = field.rotate(bad, -sign * 360.98564736629 / 144)
            val corrected = tracked.rotate(up, 2.4).rotate(east, -1.2)
            assertEquals(0.0, f.error(f.updated(corrected, 600000)).total, 1e-6)
            val cd = Plate(.001, 0.0, 0.0, -.001)
            val x = (up cross field).unit()
            val arrow = correction(cd, field, x, bad, f.error(), Star(0.0, 0.0))
            val moved = cd.ray(arrow.to, field, x).rotate(up, 2.4).rotate(east, -1.2)
            assertEquals(0.0, field.angle(moved), 1e-7)
        }
    }

    @Test
    fun rejectHazards() {
        val t = 1712312000000L
        val origin = Target("A", 25.0, 40.0)
        val lon = -origin.ha(0.0, t) - 15
        assertEquals(65.0, polarPath(origin, 20.0, 20.0, lon, 15.0, t).last().ra, 0.0)
        assertTrue(runCatching { polarPath(origin, -20.0, 20.0, lon, 15.0, t) }.isFailure)
        assertTrue(runCatching { polarPath(origin, 20.0, 20.0, lon, 60.0, t) }.isFailure)
        assertTrue(runCatching { PolarFit(List(3) { Ray(.5, .5, .5) }, 20.0) }.isFailure)
    }
}
