package sky.stratum

import kotlin.math.*

// Standard PixInsight/Siril Midtones Transfer Function: MTF(m, x)
fun mtf(m: Double, x: Double): Double {
    if (x <= 0.0) return 0.0
    if (x >= 1.0) return 1.0
    if (abs(x - m) < 1e-12) return 0.5
    return ((m - 1.0) * x) / ((2.0 * m - 1.0) * x - m)
}

// Compute PixInsight/Siril MAD-based STF shadow clip & midtone balance
fun stfParams(median: Double, mad: Double, high: Double, targetBg: Double = 0.25): Pair<Double, Double> {
    val sigma = max(1e-8, 1.4826 * mad)
    val c0 = median - 2.8 * sigma
    val span = max(1e-8, high - c0)
    val normMed = ((median - c0) / span).coerceIn(1e-6, 0.999)
    val m = mtf(targetBg, normMed).coerceIn(1e-5, 0.99999)
    return c0 to m
}

// Same asinh transfer as the original renderer, within one 8-bit level;
// optional stf=true applies standard Siril/PixInsight MAD-based MTF auto-stretch.
class ToneMap(frame: Frame, night: Boolean, stretch: Float, mono:Boolean=false, auto:Boolean=true, neutral:Boolean=false, val stf:Boolean=false) {
    private val colorOffset = if (frame.color && !night && !mono) 4 + frame.w * frame.h else 0
    private val balanced=neutral&&colorOffset!=0
    private val base = if (balanced&&auto)frame.bg-frame.sigma else if (!auto) 0.0 else if (colorOffset != 0) maxOf(0.0, frame.bg - 2 * frame.sigma) else frame.bg - frame.sigma
    // Keep enough highlight headroom on a noisy first exposure. A white
    // point only a few sigma above the sky exaggerates chroma fluctuations.
    private val gain = 4096.0 * stretch / (if(balanced&&auto) maxOf(32*frame.sigma,frame.whitePoint-base) else if (!auto) maxOf(1e-8,frame.whitePoint) else if (colorOffset != 0) maxOf(frame.whitePoint - base, 1e-8) else frame.high - frame.low + 5 * frame.sigma)
    // Display-only sky balancing. Never change the live FITS or camera buffer.
    private val floor = DoubleArray(3){c->
        if(!balanced)base else {
            val n=frame.w*frame.h
            val level=(0 until n step maxOf(1,n/4096)).map {frame.data[colorOffset+it*3+c].toDouble()}.median()
            base+level-frame.bg
        }
    }
    private val stfShadow: DoubleArray
    private val stfSpan: DoubleArray
    private val stfTable: Array<IntArray>
    private val table = if (night) red else gray

    init {
        if (stf && auto) {
            val targetBg = (0.25 * stretch.toDouble().coerceIn(0.25, 3.0)).coerceIn(0.08, 0.55)
            val high = maxOf(frame.whitePoint, frame.high, frame.bg + 10 * frame.sigma + 1e-6)
            if (colorOffset != 0) {
                val n = frame.w * frame.h
                val step = maxOf(1, n / 4096)
                stfShadow = DoubleArray(3)
                stfSpan = DoubleArray(3)
                stfTable = Array(3) { c ->
                    val vals = (0 until n step step).map { frame.data[colorOffset + it * 3 + c].toDouble() }
                    val med = vals.median()
                    val mad = vals.map { abs(it - med) }.median().takeIf { it > 0 } ?: (frame.sigma / 1.4826)
                    val (c0, m) = stfParams(med, mad, high, targetBg)
                    stfShadow[c] = c0
                    stfSpan[c] = 4096.0 / maxOf(1e-8, high - c0)
                    IntArray(4097) {
                        val v = (255.0 * mtf(m, it / 4096.0)).toInt().coerceIn(0, 255)
                        0xff000000.toInt() or (v * 65793)
                    }
                }
            } else {
                val (c0, m) = stfParams(frame.bg, frame.sigma / 1.4826, high, targetBg)
                stfShadow = doubleArrayOf(c0, c0, c0)
                val sp = 4096.0 / maxOf(1e-8, high - c0)
                stfSpan = doubleArrayOf(sp, sp, sp)
                val lut = IntArray(4097) {
                    val v = (255.0 * mtf(m, it / 4096.0)).toInt().coerceIn(0, 255)
                    val px = 0xff000000.toInt() or (v * 65793)
                    if (night) px and 0xffff0000.toInt() else px
                }
                stfTable = arrayOf(lut, lut, lut)
            }
        } else {
            stfShadow = DoubleArray(0)
            stfSpan = DoubleArray(0)
            stfTable = emptyArray()
        }
    }

    fun fill(src: FloatArray, offset: Int, dst: IntArray, size: Int, step: Int = 1, start: Int = 0) {
        if (stfTable.isNotEmpty()) {
            if (colorOffset != 0) {
                for (i in 0 until size) {
                    val j = colorOffset + 3 * (offset - 4 + i * step)
                    val r = stfTable[0][((src[j] - stfShadow[0]) * stfSpan[0]).toInt().coerceIn(0, 4096)]
                    val g = stfTable[1][((src[j + 1] - stfShadow[1]) * stfSpan[1]).toInt().coerceIn(0, 4096)]
                    val b = stfTable[2][((src[j + 2] - stfShadow[2]) * stfSpan[2]).toInt().coerceIn(0, 4096)]
                    dst[start + i] = (r and -65536) or (g and 0xff00) or (b and 255)
                }
                return
            }
            val lut = stfTable[0]
            val c0 = stfShadow[0]
            val sp = stfSpan[0]
            for (i in 0 until size) {
                val u = ((src[i * step + offset] - c0) * sp).toInt().coerceIn(0, 4096)
                dst[start + i] = lut[u]
            }
            return
        }
        if (colorOffset != 0) {
            for (i in 0 until size) {
                val j = colorOffset + 3 * (offset - 4 + i * step)
                val r = gray[((src[j] - floor[0]) * gain).toInt().coerceIn(0,4096)]
                val g = gray[((src[j+1] - floor[1]) * gain).toInt().coerceIn(0,4096)]
                val b = gray[((src[j+2] - floor[2]) * gain).toInt().coerceIn(0,4096)]
                dst[start+i] = (r and -65536) or (g and 0xff00) or (b and 255)
            }
            return
        }
        for (i in 0 until size) {
            val u = ((src[i * step + offset] - base) * gain).toInt().coerceIn(0, 4096)
            dst[start + i] = table[u]
        }
    }

    private companion object {
        val gray = IntArray(4097) {
            val v = if (it == 4096) 255 else (255 * asinh(5.0 * it / 4096) / asinh(5.0)).toInt()
            0xff000000.toInt() or (v * 65793)
        }
        val red = IntArray(gray.size) { gray[it] and 0xffff0000.toInt() }
    }
}
