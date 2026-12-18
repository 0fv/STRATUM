package sky.stratum

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class DitherTest {
    @Test fun decimalAndDefault() {
        assertEquals(4.0, parseDitherPx(" "))
        assertEquals(0.5, parseDitherPx(".5"))
        assertEquals(6.25, parseDitherPx("6,25"))
        assertEquals(20.0, parseDitherPx("20.0"))
        for (bad in listOf("NaN", "Infinity", "4f", "1..2", "-1", "0", "0.49", "20.1"))
            assertNull(bad, parseDitherPx(bad))
    }

    @Test fun spiralUsesConfiguredAxisLimit() {
        for (px in listOf(0.5, 4.0, 6.25, 20.0)) {
            val path = (0..24).map { spiralTarget(it, px) }
            assertEquals(25, path.distinct().size)
            assertEquals(Star(px / 2, 0.0), path[1])
            assertTrue(path.all { abs(it.x) <= px && abs(it.y) <= px })
            assertTrue(Star(-px, px) in path)
        }
    }

    @Test fun followAllCornersAndReturnToOrigin() {
        val ref = listOf(Star(80.0,80.0), Star(220.0,90.0), Star(80.0,210.0), Star(180.0,200.0))
        for (fraction in listOf(0.65, 1.0)) {
            var last = Star(0.0,0.0)
            for (step in 1..25) {
                val target = spiralTarget(step % 25, 20.0)
                for (k in listOf(0.0, fraction, 1.0)) {
                    val pos = Star(last.x + k * (target.x - last.x), last.y + k * (target.y - last.y))
                    val current = ref.map { Star(it.x + pos.x, it.y + pos.y) }
                    last = guideShift(ref, current, last, target)
                    assertEquals(0.0, (last - pos).len, 1e-9)
                }
            }
        }
    }
}
