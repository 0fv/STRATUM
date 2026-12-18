package sky.stratum

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class CoarsePolarTest {
    private fun reading(lat: Double, altitude: Double, heading: Double, declination: Double): PoleAim {
        val h = Math.toRadians(altitude)
        val a = Math.toRadians(heading)
        return requireNotNull(poleAim(lat, declination, sin(h), sin(a) * cos(h), cos(a) * cos(h)))
    }

    @Test fun northWrapAndMagneticDeclination() {
        val aim = reading(31.2, 27.0, 4.0, -5.5)
        assertEquals(358.5, aim.azimuth!!, 1e-6)
        assertEquals(1.5, aim.clockwise!!, 1e-6)
        assertEquals(4.2, aim.lift, 1e-6)
        assertEquals(-3.0, reading(31.2, 32.0, 359.0, 4.0).clockwise!!, 1e-6)
    }

    @Test fun southUsesPositiveAltitudeAndTrueSouth() {
        val aim = reading(-33.0, 40.0, 178.0, 8.0)
        assertEquals(186.0, aim.azimuth!!, 1e-6)
        assertEquals(-6.0, aim.clockwise!!, 1e-6)
        assertEquals(-7.0, aim.lift, 1e-6)
        assertEquals(0.0, reading(-33.0, 33.0, 182.0, -2.0).clockwise!!, 1e-6)
    }

    @Test fun screenRotationAndObjectiveEdges() {
        val axes = listOf(1 to 1, 0 to -1, 1 to -1, 0 to 1)
        for (rotation in 0..3) {
            assertEquals(axes[rotation], screenAxis(rotation, 0))
            assertEquals(1 to 1, screenAxis(rotation, rotation))
            assertEquals(1 to -1, screenAxis(rotation, (rotation + 2) % 4))
        }
        assertEquals(0 to 1, screenAxis(0, 1))
    }

    @Test fun unusableHeadingStillAllowsAltitude() {
        val tilt = requireNotNull(poleAim(25.0, 8.0, .5, null, null))
        assertEquals(-5.0, tilt.lift, 1e-6)
        assertNull(tilt.azimuth)
        assertNull(tilt.clockwise)
        assertNull(reading(31.0, 89.9, 15.0, 0.0).clockwise)
        assertNull(reading(90.0, 85.0, 25.0, 0.0).azimuth)
        assertNull(poleAim(95.0, 0.0, .4, null, null))
        assertNull(poleAim(23.0, 0.0, Double.NaN, null, null))
        assertNull(poleAim(23.0, 0.0, 1.1, null, null))
    }

    @Test fun fieldUsesThreeAxesAndMicrotesla() {
        assertEquals(50.0, vectorMagnitude(floatArrayOf(-18f, 24f, -40f)), 1e-6)
        assertEquals(50.0, vectorMagnitude(floatArrayOf(40f, -18f, 24f)), 1e-6)
        assertEquals(48.625, expectedMicrotesla(48625f)!!, 1e-6)
        assertNull(expectedMicrotesla(Float.NaN))
        assertNull(expectedMicrotesla(0f))
    }

    @Test fun disturbedStrengthRemainsMeasurable() {
        val strength = vectorMagnitude(floatArrayOf(0f, 130f, 0f))
        assertEquals(130.0, strength, 1e-6)
        assertFalse(usableField(strength, 49.0, 3))
    }

    @Test fun suppressDisturbedMagneticReadings() {
        assertTrue(usableField(50.0, 48.0, 2))
        assertFalse(usableField(50.0, 48.0, 1))
        assertFalse(usableField(15.0, 48.0, 3))
        assertFalse(usableField(65.0, 48.0, 3))
        assertFalse(usableField(Double.NaN, 48.0, 3))
    }
}
