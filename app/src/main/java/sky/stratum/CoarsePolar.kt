package sky.stratum

import kotlin.math.*

/** Direction along the screen towards the objective, in clockwise quarter turns from the top. */
internal fun screenAxis(rotation: Int, edge: Int): Pair<Int, Int> =
    when ((edge - rotation).mod(4)) {
        0 -> 1 to 1
        1 -> 0 to 1
        2 -> 1 to -1
        else -> 0 to -1
    }

internal data class PoleAim(val altitude: Double, val azimuth: Double?, val lift: Double, val clockwise: Double?)

/** World axes are magnetic east, magnetic north and up. Corrections act on the mount base. */
internal fun poleAim(
    lat: Double, declination: Double, up: Double, east: Double?, north: Double?
): PoleAim? {
    if (lat !in -90.0..90.0 || up !in -1.001..1.001) return null
    val altitude = Math.toDegrees(asin(up.coerceIn(-1.0, 1.0)))
    val heading = if (east != null && north != null && east.isFinite() && north.isFinite() &&
        declination.isFinite() && hypot(east, north) > .035 && abs(altitude) < 88 && abs(lat) < 90)
        (Math.toDegrees(atan2(east, north)) + declination).mod(360.0)
    else null
    val target = if (lat < 0) 180.0 else 0.0
    return PoleAim(altitude, heading, abs(lat) - altitude, heading?.let { (target - it).wrap() })
}

// Reject obvious magnetic disturbances. A plausible magnitude cannot exclude a directional bias.
internal fun plausibleStrength(measured: Double, predicted: Double) =
    predicted.isFinite() && predicted > 0 && measured / predicted in .75..1.25

internal fun usableField(measured: Double, predicted: Double, accuracy: Int) =
    accuracy >= 2 && plausibleStrength(measured, predicted)

// TYPE_MAGNETIC_FIELD reports three axes in µT. Keep disturbed values visible for diagnosis.
internal fun vectorMagnitude(v: FloatArray): Double {
    val x = v[0].toDouble()
    val y = v[1].toDouble()
    val z = v[2].toDouble()
    return sqrt(x * x + y * y + z * z)
}

internal fun expectedMicrotesla(nanotesla: Float): Double? =
    (nanotesla / 1000.0).takeIf { it.isFinite() && it > 0.0 }
