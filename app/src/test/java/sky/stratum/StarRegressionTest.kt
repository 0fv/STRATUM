package sky.stratum

import java.io.File
import kotlin.math.*
import org.junit.Test
import org.junit.Assert.*

class StarRegressionTest {
    @Test fun centroidAndHfrRegression() {
        if (!File("native/host").exists()) org.junit.Assume.assumeTrue(false)
        val frame = Frame.load(File("fixtures/M31.fits"))
        val baseline = BaselineFrame(frame.data)
        assertEquals(baseline.stars,frame.stars)
        assertEquals(baseline.hfr,frame.hfr,0.0)
        assertArrayEquals(baseline.hist,frame.hist)
    }
}

// Frozen 0.3 algorithm for numerical regression checks.
private class BaselineFrame(val data: FloatArray) {
    val w = data[0].toInt()
    val h = data[1].toInt()
    val bin = data[2].toDouble()
    val sample = (4 until data.size step max(1, w * h / 40000)).map { data[it].toDouble() }.sorted()
    val bg = sample[sample.size / 2]
    val sigma = max(1e-8, (sample[sample.size * 84 / 100] - sample[sample.size * 16 / 100]) / 2)
    val low = bg - 2 * sigma
    val high = max(bg + 8 * sigma, sample[sample.size * 999 / 1000])
    val hist =
        IntArray(96).apply {
            sample.forEach { this[((it - low) / (high - low) * 95).toInt().coerceIn(0, 95)]++ }
        }
    val stars by lazy { detect() }

    private fun detect(): List<Star> {
        val found = mutableListOf<Star>()
        for (y in 7 until h - 7) for (x in 7 until w - 7) {
            val i = 4 + y * w + x
            val p = data[i]
            if (
                p <= bg + 5 * sigma ||
                    p <= data[i - 1] ||
                    p < data[i + 1] ||
                    p <= data[i - w] ||
                    p < data[i + w]
            )
                continue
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
            val rings = DoubleArray(100)
            for (b in -6..6) for (a in -6..6) {
                rings[(hypot(a - sx / sum, b - sy / sum) * 10).toInt().coerceAtMost(99)] +=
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

    val hfr
        get() = stars.take(25).map { it.hfr }.median()

}
