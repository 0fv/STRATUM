package sky.stratum

import java.io.File
import org.junit.*
import org.junit.Assert.*

class BlindTest {
    @Test
    fun noHints() {
        val dir = File(System.getenv("STRATUM_INDEX") ?: "fixtures")
        val files =
            dir.listFiles()
                .orEmpty()
                .filter { it.name.startsWith("index-41") && it.extension == "fits" }
                .sorted()
        Assume.assumeTrue(files.isNotEmpty() && File("native/host").exists())
        val frame = Frame.load(File("fixtures/M31.fits"))
        frame.data[3] = 0f
        val xy = frame.stars.flatMap { listOf(it.x, it.y) }.toDoubleArray()
        var found = 0
        for (file in files) {
            val r = Native.blind(file.absolutePath, xy, frame.w, frame.h, 12)
            println(file.name + " " + r?.take(9))
            if (r != null) {
                assertEquals(10.84291, r[0], .02)
                assertEquals(41.26710, r[1], .02)
                assertEquals(5.3638, r[2], .08)
                found++
            }
        }
        assertTrue(found > 0)
    }

    @Test
    fun independentSkyFields() {
        val f = File(System.getenv("STRATUM_INDEX") ?: "fixtures", "index-4109.fits")
        Assume.assumeTrue(f.exists() && File("native/host").exists())
        val cases =
            listOf(
                Target("south", 82.5, -35.0),
                Target("wrap", 359.8, 12.0),
                Target("high", 210.0, 74.0),
            )
        for ((i, t) in cases.withIndex()) {
            // Construct a test image only. No sky coordinates pass into blind().
            val refs = reference(File("app/src/main/assets/guide.bin").inputStream(), t, 1.7)
            val xy = Native.field(refs, t.ra, t.dec, 1.7)
            val angle = 0.5 + i
            val c = kotlin.math.cos(angle) * 600
            val s = kotlin.math.sin(angle) * 600
            val stars =
                (xy.indices step 2)
                    .map {
                        val u = xy[it]
                        val v = if (i == 0) -xy[it + 1] else xy[it + 1]
                        Star(640 + c * u - s * v, 512 + s * u + c * v)
                    }
                    .filter { it.x in 0.0..1280.0 && it.y in 0.0..1024.0 }
                    .take(100)
            val r =
                requireNotNull(
                    Native.blind(
                        f.path,
                        stars.flatMap { listOf(it.x, it.y) }.toDoubleArray(),
                        1280,
                        1024,
                        12,
                    )
                ) {
                    t.name
                }
            println(t.name + " " + r.take(9))
            assertEquals(0.0, (r[0] - t.ra).wrap(), .02)
            assertEquals(t.dec, r[1], .02)
            assertEquals(6.0, r[2], .05)
        }
    }

    @Test
    fun blindBudgetClampsAndExpires() {
        var nowNs = 1_000_000_000L
        val budget = BlindBudget(10_000L) { nowNs }
        assertFalse(budget.expired())
        assertEquals(6, budget.remainingSeconds(6))
        assertEquals(-2, budget.remainingSeconds(-2))
        assertTrue(budget.continueSolving { true })
        assertFalse(budget.continueSolving { false })

        nowNs += 7_500_000_000L
        assertFalse(budget.expired())
        assertEquals(3, budget.remainingSeconds(6))
        assertEquals(-2, budget.remainingSeconds(-2))

        nowNs += 1_800_000_000L
        assertEquals(1, budget.remainingSeconds(6))
        assertEquals(-1, budget.remainingSeconds(-2))

        nowNs += 700_000_000L
        assertTrue(budget.expired())
        assertEquals(0, budget.remainingSeconds(6))
        assertEquals(0, budget.remainingSeconds(-2))
        assertFalse(budget.continueSolving { true })
    }

    @Test
    fun blindBudgetUnlimitedNeverExpires() {
        var nowNs = 0L
        val unlimited = BlindBudget(0L) { nowNs }
        nowNs = 300_000_000_000L
        assertFalse(unlimited.expired())
        assertEquals(6, unlimited.remainingSeconds(6))
        assertEquals(-2, unlimited.remainingSeconds(-2))
        assertTrue(unlimited.continueSolving { true })
    }
}
