package sky.stratum

import java.io.File
import java.util.Locale
import kotlin.math.*

object Native {
    init {
        System.loadLibrary("stratum")
    }

    external fun blind(path: String, xy: DoubleArray, w: Int, h: Int, seconds: Int, active: java.util.function.BooleanSupplier? = null): DoubleArray?

    external fun tycho(path:String,ra:Double,dec:Double,radius:Double):DoubleArray?
    external fun layers(paths:Array<String>,args:DoubleArray,alive:java.util.function.IntPredicate):DoubleArray?
    external fun process(paths:Array<String>,args:DoubleArray,alive:java.util.function.IntPredicate):DoubleArray?
    external fun snapshot(path:String,data:FloatArray,count:Int,seconds:Double):Boolean
    external fun sensor(paths:Array<String>,raw:Boolean):Array<String>?
    external fun sensorPreview(paths:Array<String>,limit:Int):FloatArray?
    external fun profiles(paths:Array<String>,points:DoubleArray):DoubleArray?
    external fun reduce(paths:Array<String>,options:DoubleArray,alive:java.util.function.IntPredicate):DoubleArray?
    external fun develop(paths:Array<String>,proxy:FloatArray?,options:DoubleArray,alive:java.util.function.IntPredicate):IntArray?


    external fun unpack(input: ByteArray, offset: Int, length: Int, out: ByteArray, state: IntArray): Int

    external fun raw(path: String,budget:Int,fine:Boolean): FloatArray?

    external fun integrate(files:Array<String>,camera:Boolean,shape:IntArray,index:Int,total:Int,transform:DoubleArray,
                           alive:java.util.function.IntPredicate):IntArray?

    external fun read(path: String): FloatArray?
    external fun patchFitsHeader(path: String, keys: Array<String>, values: Array<String>): Boolean

    external fun earth(utc:Double):DoubleArray?
    external fun teme(elements:DoubleArray,utc:Double):DoubleArray?
    external fun solar(utc: Double): DoubleArray?

    external fun epoch(ra: Double, dec: Double, jd: Double, back: Boolean): DoubleArray

    external fun field(catalog: FloatArray, ra: Double, dec: Double, radius: Double): DoubleArray
}

fun Double.f(n: Int = 2) = String.format(Locale.US, "%." + n + "f", this)

fun Double.wrap() = ((this + 180).mod(360.0)) - 180

fun jd(t: Long = System.currentTimeMillis()) = 2440587.5 + t / 86400000.0

const val rad = PI / 180

data class Target(val name: String, val ra: Double, val dec: Double, val alias: String = "",
                  val kind: Int = 255, val magnitude: Double? = null) {
    fun date(t: Long = System.currentTimeMillis(), back: Boolean = false): Target {
        val a = Native.epoch(ra, dec, jd(t), back)
        return copy(ra = a[0], dec = a[1])
    }

    fun ha(lon: Double, t: Long = System.currentTimeMillis()) =
        (280.46061837 + 360.98564736629 * (jd(t) - 2451545) + lon - ra).wrap()

    fun alt(lat: Double, lon: Double, t: Long = System.currentTimeMillis()) =
        asin(
            sin(lat * rad) * sin(dec * rad) +
                cos(lat * rad) * cos(dec * rad) * cos(ha(lon, t) * rad)
        ) / rad

    fun xyz(lon: Double, t: Long): List<Double> {
        val h = ha(lon, t) * rad
        return listOf(cos(dec * rad) * cos(h), cos(dec * rad) * sin(h), sin(dec * rad))
    }
}

fun polar(p: List<List<Double>>, lat: Double): Pair<Double, Double> {
    fun diff(i: Int) = DoubleArray(3) { p[i][it] - p[0][it] }
    val a = diff(1)
    val b = diff(2)
    val v = DoubleArray(3) { a[(it + 1) % 3] * b[(it + 2) % 3] - a[(it + 2) % 3] * b[(it + 1) % 3] }
    require(abs(v[2]) > 1e-6 && abs(lat) < 88)
    return atan(v[0] / v[2]) / rad * 60 to -atan(v[1] / v[2] / cos(lat * rad)) / rad * 60
}

data class Star(val x: Double, val y: Double, val flux: Double = 0.0, val hfr: Double = 0.0) {
    operator fun minus(b: Star) = Star(x - b.x, y - b.y)

    val len
        get() = hypot(x, y)
}

fun List<Double>.median() = sorted()[size / 2]

class Frame(val data: FloatArray, val source:File?=null, private val guideFocus: Boolean = false) {
    val w = data[0].toInt()
    val h = data[1].toInt()
    val color = data.size == 4 + 4 * w * h
    val isRaf get()=source?.extension.equals("raf",true)
    val sensor get()=when(data[3]){-6f->"X-TRANS";-2f->"BAYER";else->if(color)"RGB" else "MONO"}
    val bin = data[2].toDouble()
    private val sample = run {
        val stride = max(1, w * h / 40000)
        FloatArray((w * h + stride - 1) / stride) { data[4 + stride * it] }.apply { sort() }
    }
    val bg = sample[sample.size / 2].toDouble()
    val sigma = max(1e-8, (sample[sample.size * 84 / 100].toDouble() - sample[sample.size * 16 / 100]) / 2)
    val low = bg - 2 * sigma
    val whitePoint = sample[sample.size * 999 / 1000].toDouble()
    val high = max(bg + 8 * sigma, whitePoint)
    val hist = run {
        IntArray(96).apply {
            sample.forEach { this[((it - low) / (high - low) * 95).toInt().coerceIn(0, 95)]++ }
        }
    }
    val stars by lazy { detect() }

    // The 13x13 flux aperture can collect enough unrelated noise around a hot
    // pixel to pass the normal flux check. Require a resolved core for focus.
    private fun hasStarCore(i: Int): Boolean {
        val threshold = bg + max(3 * sigma, (data[i] - bg) * .10)
        var neighbors = 0
        for (y in -1..1) for (x in -1..1) {
            if (x == 0 && y == 0) continue
            val v = data[i + y * w + x]
            if (v > data[i]) return false
            if (v > threshold) neighbors++
        }
        return neighbors >= 3
    }

    private fun detect(): List<Star> {
        val found = mutableListOf<Star>()
        val threshold = bg + 5 * sigma
        val rings = DoubleArray(100)
        for (y in 7 until h - 7) for (x in 7 until w - 7) {
            val i = 4 + y * w + x
            val p = data[i]
            if (
                p <= threshold ||
                    p <= data[i - 1] ||
                    p < data[i + 1] ||
                    p <= data[i - w] ||
                    p < data[i + w]
            )
                continue
            if (guideFocus && !hasStarCore(i)) continue
            var sx = 0.0
            var sy = 0.0
            var sum = 0.0
            for (b in -6..6) for (a in -6..6) {
                val f = max(0.0, data[i + a + w * b] - bg - sigma)
                sx += a * f
                sy += b * f
                sum += f
            }
            if (sum < 1.55 * (p - bg) || abs(sx / sum) > 2 || abs(sy / sum) > 2) continue
            rings.fill(0.0)
            val cx = sx / sum
            val cy = sy / sum
            for (b in -6..6) for (a in -6..6) {
                rings[(sqrt((a - cx) * (a - cx) + (b - cy) * (b - cy)) * 10).toInt().coerceAtMost(99)] +=
                    max(0.0, data[i + a + w * b] - bg - sigma)
            }
            var r = 0
            var light = 0.0
            while (light < sum / 2 && r < 100) light += rings[r++]
            found += Star(x + sx / sum, y + sy / sum, sum, r * 0.1 * bin)
            if (found.size >= 6000) return found.sortedByDescending { it.flux }.take(100)
        }
        return found.sortedByDescending { it.flux }.take(100)
    }

    val hfr by lazy { stars.take(25).map { it.hfr }.median() }

    companion object {
        fun load(f: File, fine:Boolean=false):Frame {
            val decoder=if(f.isRaw()) RawDecoder else FitsDecoder
            return Frame(requireNotNull(decoder.decode(f,fine)) { "Decode · "+f.extension.uppercase() },f)
        }
    }
}

fun shift(ref: List<Star>, cur: List<Star>, limit: Double = 24.0): Star {
    val ds =
        ref.take(18).mapNotNull { s ->
            cur.minByOrNull {
                val dx = it.x - s.x
                val dy = it.y - s.y
                dx * dx + dy * dy
            }?.let { it - s }?.takeIf { it.len < limit }
        }
    require(ds.size >= 3) { "<3 ★" }
    return Star(ds.map { it.x }.median(), ds.map { it.y }.median())
}

// Fit global hyperbola HFR^2(x)=a*x^2+b*x+c and parabola HFR(x)=a*x^2+b*x+c,
// choosing the higher-R^2 model (like KStars CurveFit), with 3-point local fallback.
data class FocusFit(val position: Int, val r2: Double)

private fun fitQuadratic(sorted: List<Pair<Int, Double>>, x0: Double, scale: Double, squareY: Boolean): Pair<Int, Double>? {
    var s0 = 0.0; var s1 = 0.0; var s2 = 0.0; var s3 = 0.0; var s4 = 0.0
    var t0 = 0.0; var t1 = 0.0; var t2 = 0.0
    for ((px, hfr) in sorted) {
        val u = (px - x0) / scale
        val y = if (squareY) hfr * hfr else hfr
        val u2 = u * u
        s0 += 1.0; s1 += u; s2 += u2; s3 += u2 * u; s4 += u2 * u2
        t0 += y; t1 += u * y; t2 += u2 * y
    }
    val det = s0 * (s2 * s4 - s3 * s3) - s1 * (s1 * s4 - s2 * s3) + s2 * (s1 * s3 - s2 * s2)
    if (abs(det) < 1e-12) return null
    val c0 = (t0 * (s2 * s4 - s3 * s3) - s1 * (t1 * s4 - s3 * t2) + s2 * (t1 * s3 - s2 * t2)) / det
    val c1 = (s0 * (t1 * s4 - s3 * t2) - t0 * (s1 * s4 - s2 * s3) + s2 * (s1 * t2 - t1 * s2)) / det
    val c2 = (s0 * (s2 * t2 - s3 * t1) - s1 * (s1 * t2 - s2 * t1) + t0 * (s1 * s3 - s2 * s2)) / det
    if (c2 <= 1e-9) return null
    val fitted = (x0 + (-c1 / (2.0 * c2)) * scale).roundToInt()
    val meanY = t0 / s0
    var ssRes = 0.0; var ssTot = 0.0
    for ((px, hfr) in sorted) {
        val u = (px - x0) / scale
        val y = if (squareY) hfr * hfr else hfr
        val pred = c0 + c1 * u + c2 * u * u
        ssRes += (y - pred) * (y - pred)
        ssTot += (y - meanY) * (y - meanY)
    }
    val r2 = if (ssTot > 1e-12) (1.0 - ssRes / ssTot).coerceIn(0.0, 1.0) else 1.0
    return fitted to r2
}

fun focusFit(samples: List<Pair<Int, Double>>): FocusFit {
    val sorted = samples.sortedBy { it.first }
    val i = sorted.indices.minBy { sorted[it].second }
    require(i > 0 && i < sorted.lastIndex) { "HFR ∪" }
    val (x, b) = sorted[i]
    val a = sorted[i - 1].second
    val c = sorted[i + 1].second
    val q = a * a + c * c - 2 * b * b
    require(q > 0) { "HFR ∪" }
    val local = (x + (x - sorted[i - 1].first) * (a * a - c * c) / (2 * q)).roundToInt()
    if (sorted.size < 4) return FocusFit(local, 1.0)
    val x0 = x.toDouble()
    val scale = (sorted.last().first - sorted.first().first).toDouble().coerceAtLeast(1.0)
    val lo = sorted[i - 1].first; val hi = sorted[i + 1].first
    val best = listOfNotNull(
        fitQuadratic(sorted, x0, scale, squareY = true),
        fitQuadratic(sorted, x0, scale, squareY = false),
    ).filter { it.first in lo..hi }.maxByOrNull { it.second }
    return if (best != null && best.second >= 0.65) FocusFit(best.first, best.second)
    else FocusFit(local, best?.second ?: 0.0)
}

fun focusVertex(samples: List<Pair<Int, Double>>): Int = focusFit(samples).position

data class Solution(
    val center: Target,
    val dx: Double,
    val dy: Double,
    val markers: List<Star>,
    val plate: Plate? = null,
)

// Narrow-field pair hypotheses at a known scale, verified against additional stars.
fun match(t: Target, observed: List<Star>, sky: List<Star>, scale: Double): Solution {
    val a = observed.take(32)
    val b = sky.take(72)
    require(a.size >= 8 && b.size >= 8) { "<8 ★" }
    var best = 7
    var sol: Solution? = null
    // Reuse the catalog pair lengths and projection buffers across hypotheses.
    val n = b.size
    val lengths = DoubleArray(n * n)
    val px = DoubleArray(n)
    val py = DoubleArray(n)
    val used = IntArray(n)
    var pass = 0
    for (i in 0 until min(6, a.size)) for (j in i + 1 until a.size) {
        val d = a[j] - a[i]
        val dist = d.len
        if (dist < 50) continue
        for (k in lengths.indices) {
            if (k % (n + 1) == 0) continue
            var len = lengths[k]
            if (len == 0.0) {
                val left = b[k / n]
                val right = b[k % n]
                len = hypot(left.x - right.x, left.y - right.y)
                if (len == 0.0) continue
                lengths[k] = len
                lengths[(k % n) * n + k / n] = len
            }
            val ratio = dist / len
            if (abs(ratio * scale - 1) > 0.035) continue
            val u = b[k / n]
            val e = b[k % n] - u
            for (sign in 1 downTo -1 step 2) {
                val c = (d.x * e.x + d.y * e.y * sign) / (len * len)
                val s = (d.y * e.x - d.x * e.y * sign) / (len * len)
                val off = Star(a[i].x - (c*u.x-sign*s*u.y), a[i].y - (s*u.x+sign*c*u.y))
                for (m in b.indices) {
                    px[m] = c*b[m].x-sign*s*b[m].y+off.x
                    py[m] = s*b[m].x+sign*c*b[m].y+off.y
                }
                pass++
                var count = 0
                for (p in a.indices) {
                    if (count + a.size - p <= best) break
                    for (m in b.indices) {
                        if (abs(px[m]-a[p].x) >= 3 || abs(py[m]-a[p].y) >= 3) continue
                        if (used[m] != pass) {
                            used[m] = pass
                            count++
                        }
                        break
                    }
                }
                if (count <= best) continue
                val marks = List(n) { Star(px[it],py[it]) }
                val x = -(c * off.x + s * off.y) / (ratio * ratio) * rad
                val y = sign * (s * off.x - c * off.y) / (ratio * ratio) * rad
                val m = cos(t.dec * rad) - y * sin(t.dec * rad)
                val ra = t.ra + atan2(x, m) / rad
                val dec = atan2(sin(t.dec * rad) + y * cos(t.dec * rad), hypot(x, m)) / rad
                best = count
                sol =
                    Solution(
                        t.copy(ra = ra.mod(360.0), dec = dec),
                        off.x,
                        off.y,
                        marks,
                        Plate(
                            c / (ratio * ratio),
                            s / (ratio * ratio),
                            -sign * s / (ratio * ratio),
                            sign * c / (ratio * ratio),
                        ),
                    )
                if (best >= 12) return sol
            }
        }
    }
    return requireNotNull(sol) { "WCS ?" }
}

fun solve(frame: Frame, t: Target, catalog: FloatArray, arcsec: Double): Solution {
    val scale = arcsec * frame.bin / 3600
    val pts =
        Native.field(
            catalog,
            t.ra,
            t.dec,
            hypot(frame.w.toDouble(), frame.h.toDouble()) * scale * .85,
        )
    return match(
        t,
        frame.stars.map { it - Star(frame.w * .5, frame.h * .5) },
        (pts.indices step 2).map { Star(pts[it], pts[it + 1]) },
        scale,
    )
}

// Only load five-degree tiles intersecting the field, even near a pole or RA=0.
fun reference(input: java.io.InputStream, t: Target, radius: Double): FloatArray {
    data class Entry(val mag: Int, val x: Float, val y: Float)
    val list = mutableListOf<Entry>()
    java.io.DataInputStream(input.buffered(65536)).use { stream ->
        val sizes = IntArray(36 * 72) { stream.readInt() }
        var skip = 0L
        val cy = cos(t.dec * rad)
        val sy = sin(t.dec * rad)
        for ((i, n) in sizes.withIndex()) {
            val y = (i / 72) * 5 - 87.5
            val x = (i % 72) * 5 + 2.5
            if (
                sy * sin(y * rad) + cy * cos(y * rad) * cos((t.ra - x) * rad) <
                    cos((radius + 3.6) * rad)
            ) {
                skip += n
                continue
            }
            while (skip > 0) {
                val used = stream.skip(skip)
                check(used > 0)
                skip -= used
            }
            repeat(n / 9) {
                val a = stream.readFloat()
                val b = stream.readFloat()
                val mag = stream.readUnsignedByte()
                if (
                    sy * sin(b * rad) + cy * cos(b * rad) * cos((t.ra - a) * rad) >
                        cos(radius * rad)
                )
                    list += Entry(mag, a, b)
            }
        }
    }
    list.sortBy { it.mag }
    return FloatArray(2 * min(list.size, 512)) {
        if (it % 2 == 0) list[it / 2].x else list[it / 2].y
    }
}

// HA is in degrees. Allow 30 seconds for readout and control latency.
// Supports both Northern (WEST -> EAST) and Southern (EAST -> WEST) pier conventions.
fun flipWaitMs(west: Boolean, east: Boolean, ha: Double, seconds: Double, offset: Double = .25, south: Boolean = false): Long? {
    require(offset in 0.0..2.0) { "Flip 0–2°" }
    check(west xor east) { "PIER ?" }
    val postSide = if (south) west else east
    if (postSide || ha + (seconds + 30) / 240 < 0) return null
    require(ha in -15.0..3.0) { "HA" }
    return ((offset - ha).coerceAtLeast(0.0) * 240000).toLong()
}
