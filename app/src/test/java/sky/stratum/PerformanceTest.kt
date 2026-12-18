package sky.stratum

import kotlin.math.*
import org.junit.Test
import org.junit.Assert.*

class PerformanceTest {
    @Test fun stretchMatchesAndPreservesFrame() {
        val d = FloatArray(65540) { (it - 4).toFloat() }
        d[0] = 256f
        d[1] = 256f
        d[2] = 1f
        val original = d.copyOf()
        val f = Frame(d)
        val out = IntArray(65536)
        for (s in listOf(.1f, .65f, 1f, 2.7f, 4f)) for (night in listOf(true,false)) {
            val tone = ToneMap(f,night,s)
            tone.fill(d,4,out,out.size)
            for (i in out.indices) {
                val v = (255 * asinh(5*(d[i+4]-f.bg+f.sigma)*s/(f.high-f.low+5*f.sigma))/asinh(5.0)).toInt().coerceIn(0,255)
                val red = (out[i] ushr 16) and 255
                assertTrue(abs(red-v)<=1)
                assertEquals(if(night) 0 else red*257,out[i] and 65535)
            }
        }
        assertTrue(d.contentEquals(original))
    }

    @Test fun statisticsMatchOriginal() {
        val f=Frame(FloatArray(90004){ when(it) {
            0,1 -> 300f
            2 -> 1f
            else -> sin(it.toDouble()).toFloat()
        } })
        val old = (4 until f.data.size step 2).map{ f.data[it].toDouble() }.sorted()
        assertEquals(old[22500],f.bg,0.0)
        assertEquals((old[37800]-old[7200])/2,f.sigma,0.0)
        assertEquals(old.size,f.hist.sum())
    }
}
