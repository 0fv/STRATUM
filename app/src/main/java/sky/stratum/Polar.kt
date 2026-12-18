package sky.stratum

import java.io.File
import java.time.Instant
import kotlin.math.*

// Right-handed local frame: east, north, zenith. All internal rotations are in degrees.
data class Ray(val x: Double, val y: Double, val z: Double) {
    operator fun plus(r: Ray) = Ray(x + r.x, y + r.y, z + r.z)

    operator fun minus(r: Ray) = Ray(x - r.x, y - r.y, z - r.z)

    operator fun times(k: Double) = Ray(x * k, y * k, z * k)

    infix fun dot(r: Ray) = x * r.x + y * r.y + z * r.z

    infix fun cross(r: Ray) = Ray(y * r.z - z * r.y, z * r.x - x * r.z, x * r.y - y * r.x)

    val norm
        get() = sqrt(this dot this)

    fun unit(): Ray {
        require(norm > 1e-8) { "PA · Δ" }
        return this * (1 / norm)
    }

    fun rotate(a: Ray, deg: Double): Ray {
        val c = cos(deg * rad)
        return this * c + (a cross this) * sin(deg * rad) + a * ((a dot this) * (1 - c))
    }

    val alt
        get() = atan2(z, hypot(x, y)) / rad

    val az
        get() = atan2(x, y) / rad

    fun angle(b: Ray) = atan2((this cross b).norm, this dot b) / rad
}

private val up = Ray(0.0, 0.0, 1.0)

fun celestialPole(lat: Double) = Ray(0.0, cos(lat * rad), sin(lat * rad))

// Bennett (1982) atmospheric refraction in degrees for true altitude >= -1 deg.
fun atmosphericRefractionDeg(trueAltDeg: Double): Double {
    if (trueAltDeg < -1.0 || trueAltDeg >= 89.99) return 0.0
    val rArcmin = 1.02 / tan((trueAltDeg + 10.3 / (trueAltDeg + 5.11)) * rad)
    return (rArcmin / 60.0).coerceAtLeast(0.0)
}

fun Target.horizontal(lat: Double, lon: Double, time: Long, refract: Boolean = false): Ray {
    val (a, b, c) = xyz(lon, time)
    val r = Ray(-b, c * cos(lat * rad) - a * sin(lat * rad), a * cos(lat * rad) + c * sin(lat * rad))
    if (!refract) return r
    val alt0 = r.alt
    val dAlt = atmosphericRefractionDeg(alt0)
    if (dAlt == 0.0) return r
    val alt1 = (alt0 + dAlt).coerceAtMost(89.999) * rad
    val az = atan2(r.x, r.y)
    return Ray(cos(alt1) * sin(az), cos(alt1) * cos(az), sin(alt1))
}

private fun hinge(az: Double) = Ray(cos(az * rad), -sin(az * rad), 0.0)

data class PolarError(val alt: Double, val az: Double, val total: Double)

class PolarFit(points: List<Ray>, val lat: Double) {
    val reference = points.last()
    val north = celestialPole(lat)
    val hemi = if (lat < 0) -1.0 else 1.0
    val axis: Ray

    init {
        require(points.size == 3 && abs(lat) < 88)
        val a = points[1] - points[0]
        val b = points[2] - points[0]
        val raw = (a cross b).unit()
        axis = if ((raw dot north) * hemi < 0) raw * (-1.0) else raw
        require(axis.angle(north * hemi) < 15) { "PA · >15°" }
    }

    fun error(p: Ray = axis) =
        PolarError(
            (p.alt - abs(lat)) * 60,
            (p.az - (if (lat < 0) 180 else 0)).wrap() * 60,
            p.angle(north * hemi) * 60,
        )

    // Account for sidereal tracking since exposure 3. Solve the two physical base rotations
    // from the change in pointing. Near a singularity one knob cannot be observed.
    fun updated(now: Ray, elapsedMs: Long): Ray {
        require(elapsedMs in 0..1800000) { "PA · 30 min" }
        val predicted = reference.rotate(axis, -hemi * elapsedMs * 360.98564736629 / 86400000)
        val h = hinge(axis.az)
        var tilt = 0.0
        repeat(7) {
            val p = predicted.rotate(h, tilt)
            val derivative = (h cross p).z
            require(abs(derivative) > .10) { "PA · ALT/AZ Δ" }
            tilt += (now.z - p.z) / derivative / rad
        }
        val base = predicted.rotate(h, tilt)
        val turn = (now.az - base.az).wrap()
        require(abs(tilt) < 15 && abs(turn) < 20 && base.rotate(up, -turn).angle(now) < .001) {
            "PA · Δ"
        }
        return axis.rotate(h, tilt).rotate(up, -turn)
    }
}

// CD maps preview pixel offsets to east/north tangent-plane degrees.
data class Plate(val a: Double, val b: Double, val c: Double, val d: Double) {
    fun project(p: Ray, center: Ray, east: Ray): Star {
        val n = center cross east
        val z = p dot center
        require(z > .5) { "PA · FOV" }
        val u = (p dot east) / z / rad
        val v = (p dot n) / z / rad
        val det = a * d - b * c
        require(abs(det) > 1e-14) { "CD" }
        return Star((u * d - v * b) / det, (v * a - u * c) / det)
    }

    fun ray(s: Star, center: Ray, east: Ray) =
        (center +
                east * ((a * s.x + b * s.y) * rad) +
                (center cross east) * ((c * s.x + d * s.y) * rad))
            .unit()
}

data class Correction(val from: Star, val elbow: Star, val to: Star)

fun correction(
    plate: Plate,
    center: Ray,
    east: Ray,
    axis: Ray,
    error: PolarError,
    star: Star,
): Correction {
    val ray = plate.ray(star, center, east)
    val h = hinge(axis.az)
    // Moving the mount changes the star's sensor coordinates by the inverse rotation.
    val altOnly = ray.rotate(h, error.alt / 60)
    val final = ray.rotate(up, -error.az / 60).rotate(h, error.alt / 60)
    return Correction(
        star,
        plate.project(altOnly, center, east),
        plate.project(final, center, east),
    )
}

fun exposureMid(file: File, start: Long, seconds: Double): Long {
    if (file.isRaw()) return start + (seconds * 500).roundToLong()
    val values = mutableMapOf<String, String>()
    file.inputStream().buffered().use { src ->
        val card = ByteArray(80)
        for (i in 0..1023) {
            if (src.read(card) != 80) break
            val line = card.toString(Charsets.US_ASCII)
            val key = line.take(8).trim()
            if (key == "END") break
            if (key in listOf("DATE-OBS", "EXPTIME"))
                values[key] = line.drop(10).substringBefore('/').trim().trim('\'').trim()
        }
    }
    val utc =
        values["DATE-OBS"]?.let {
            runCatching { Instant.parse(it.trimEnd('Z') + "Z").toEpochMilli() }.getOrNull()
        }
    val base = utc?.takeIf { abs(it - start) < 60000 } ?: start
    val exp = values["EXPTIME"]?.toDoubleOrNull()?.takeIf { it in .001..120.0 } ?: seconds
    return base + (exp * 500).roundToLong()
}

fun polarPath(
    origin: Target,
    step: Double,
    lat: Double,
    lon: Double,
    minAlt: Double,
    time: Long,
): List<Target> {
    require(abs(step) in 10.0..30.0) { "RA 10°–30°" }
    val first = origin.ha(lon, time)
    for (i in 0..60) {
        val pos = origin.copy(ra = (origin.ra + 2 * step * i / 60).mod(360.0))
        val ha = pos.ha(lon, time)
        require(ha * first > 0 && abs(ha) in 4.0..175.0) { "PA · HA" }
        require(pos.alt(lat, lon, time) >= max(minAlt, 10.0)) { "PA · ALT" }
    }
    return (0..2).map { origin.copy(ra = (origin.ra + it * step).mod(360.0)) }
}
