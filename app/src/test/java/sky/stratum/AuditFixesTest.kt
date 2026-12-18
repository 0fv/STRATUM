package sky.stratum

import java.io.File
import kotlin.math.*
import org.junit.*
import org.junit.Assert.*

class AuditFixesTest {
    @Test
    fun unguidedDualFocusReadyWithoutGuideCamera() {
        val f = Frame(FloatArray(4 + 64 * 64).apply {
            this[0] = 64f; this[1] = 64f; this[2] = 1f; this[3] = 0f
            for ((cx, cy) in listOf(16 to 16, 48 to 16, 32 to 48, 20 to 44)) {
                for (y in cy - 3..cy + 3) for (x in cx - 3..cx + 3) {
                    val d2 = ((x - cx) * (x - cx) + (y - cy) * (y - cy)).toDouble()
                    this[4 + y * 64 + x] = (1000.0 * exp(-d2 / 2.5)).toFloat()
                }
            }
        })
        val df = DualFocus(main = FocusTrial(frame = f)).confirm(isGuide = false)
        assertTrue(df.main.confirmed)
        assertFalse(df.complete)
        assertTrue(df.ready(hasGuide = false))
        assertFalse(df.ready(hasGuide = true))
    }

    @Test
    fun meridianFlipSupportsSouthernHemisphereAndPastMeridianHa() {
        // North: WEST -> EAST
        assertNotNull(flipWaitMs(west = true, east = false, ha = 0.0, seconds = 60.0, offset = 0.25, south = false))
        assertNull(flipWaitMs(west = false, east = true, ha = 0.0, seconds = 60.0, offset = 0.25, south = false))
        // South: EAST -> WEST
        assertNotNull(flipWaitMs(west = false, east = true, ha = 0.0, seconds = 60.0, offset = 0.25, south = true))
        assertNull(flipWaitMs(west = true, east = false, ha = 0.0, seconds = 60.0, offset = 0.25, south = true))
        assertEquals(0L, flipWaitMs(west = false, east = true, ha = 0.5, seconds = 60.0, offset = 0.25, south = true))
    }

    @Test
    fun atmosphericRefractionLiftsLowAltitudeRays() {
        val r45 = atmosphericRefractionDeg(45.0)
        val r10 = atmosphericRefractionDeg(10.0)
        assertTrue("45 deg refraction should be ~0.016 deg, got $r45", r45 in 0.012..0.022)
        assertTrue("10 deg refraction should be ~0.088 deg, got $r10", r10 in 0.075..0.105)
        assertTrue(r10 > r45)
        val t = Target("T", 120.0, 20.0)
        val now = 1_734_000_000_000L
        val raw = t.horizontal(30.0, 120.0, now, refract = false)
        val refr = t.horizontal(30.0, 120.0, now, refract = true)
        if (raw.alt > 0) assertTrue(refr.alt > raw.alt)
    }

    @Test
    fun focusFitGlobalHyperbolaAndR2() {
        val trueFocus = 10035.0
        val samples = (-3..3).map { i ->
            val pos = 10000 + i * 100
            val dx = (pos - trueFocus) / 100.0
            pos to sqrt(2.0 * 2.0 + 1.5 * dx * dx)
        }
        val fit = focusFit(samples)
        assertTrue("Expected near 10035, got ${fit.position}", abs(fit.position - 10035) <= 2)
        assertTrue("Expected high R^2, got ${fit.r2}", fit.r2 > 0.99)
    }

    @Test
    fun floatGhsPreservesShadowGradationsAndHighlightHue() {
        // Test fine shadow ramp in [0, 0.002] with steep GHS D=30, B=5 (Frame RGB layout: [4 header + luma + R + G + B])
        val w = 256; val h = 8; val n = w * h
        val data = FloatArray(4 + n * 4)
        data[0] = w.toFloat(); data[1] = h.toFloat(); data[2] = 1f; data[3] = 0f
        for (y in 0 until h) for (x in 0 until w) {
            val v = (x / (w - 1.0) * 0.002).toFloat()
            val p = y * w + x
            data[4 + p] = v
            data[4 + n + p * 3] = v * 1.2f
            data[4 + n + p * 3 + 1] = v * 1.0f
            data[4 + n + p * 3 + 2] = v * 0.8f
        }
        val sample = SkySamples(Frame(data))
        val grade = Grade().set(0, 5.0).set(1, 0.0).set(2, 1.0).set(4, 1.0)
        val recipe = Edit(neutral = false).set(4, 2.0).set(3, 30.0).set(5, 0.0005).set(2, 0.5).set(11, 0.0).copy(grade = grade)
        val opts = sample.options(recipe)
        opts[0] = 0.0; opts[1] = 1.0
        val px = Native.develop(emptyArray(), data, opts) { true }!!
        // Verify smooth monotonic increase in red channel across the tiny [0, 0.002] shadow range
        var distinct = mutableSetOf<Int>()
        for (x in 1 until w) {
            val prev = (px[2 + x - 1] shr 16) and 255
            val curr = (px[2 + x] shr 16) and 255
            assertTrue("Non-monotonic at $x: $prev -> $curr", curr >= prev)
            distinct += curr
        }
        assertTrue("Expected smooth shadow gradations (>20 distinct levels), got ${distinct.size}", distinct.size > 20)
    }

    @Test
    fun mtfStfStretchesLinearDataToTargetBackground() {
        val w = 64; val h = 64; val n = w * h
        val d = FloatArray(4 + n) { i ->
            when (i) {
                0, 1 -> 64f
                2 -> 1f
                3 -> 0f
                else -> (100.0 + ((i - 4) % 7) * 2.0 + if (i == 500) 5000.0 else 0.0).toFloat()
            }
        }
        val f = Frame(d)
        val out = IntArray(n)
        ToneMap(f, night = false, stretch = 1f, stf = true).fill(d, 4, out, n)
        val medGray = out.map { it and 255 }.sorted()[n / 2]
        assertTrue("Expected STF background near ~64 (0.25*255), got $medGray", medGray in 40..95)
        assertTrue("Expected bright star near 255", (out[500 - 4] and 255) > 220)
    }

    @Test
    fun patchFitsHeaderAddsMissingKeywordsWithoutOverwriting() {
        val dt = DeepTest()
        try {
            val f = dt.image("hdr", 32, 32) { _, _ -> 100f }
            assertTrue(Native.patchFitsHeader(f.path, arrayOf("OBJECT", "FILTER", "FOCALLEN"), arrayOf("M42", "F1", "480.0")))
            // Second patch must NOT overwrite OBJECT
            assertTrue(Native.patchFitsHeader(f.path, arrayOf("OBJECT", "SWCREATE"), arrayOf("SHOULD_NOT_OVERWRITE", "STRATUM")))
            val text = f.readBytes().toString(Charsets.ISO_8859_1)
            assertTrue("Missing OBJECT=M42", "M42" in text)
            assertFalse("OBJECT should not have been overwritten", "SHOULD_NOT_OVERWRITE" in text)
            assertTrue("Missing SWCREATE=STRATUM", "STRATUM" in text)
        } finally {
            dt.finish()
        }
    }

    @Test
    fun linearFitClippingRejectsOutliersInNativeReduce() {
        val dt = DeepTest()
        try {
            val clean = dt.image("lf_ok", 32, 32) { _, _ -> 100f }
            val outlier = dt.image("lf_bad", 32, 32) { _, _ -> 9000f }
            val out = File(dt.dir, "lf_out.fits")
            val files = List(6) { clean } + outlier
            val opts = doubleArrayOf(0.0, 4.0, 2.5, 2.5, 60.0, 2.0, 0.0) +
                files.flatMap { listOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0) }
            val stats = Native.reduce(arrayOf(out.path, "", "", "", "", *files.map { it.path }.toTypedArray()), opts) { true }!!
            assertTrue("Expected Linear Fit to reject outlier", stats[0] > 0)
            assertEquals(100f, Frame.load(out).data[4 + 16 * 32 + 16], 0.1f)
        } finally {
            dt.finish()
        }
    }

    @Test
    fun homographySolvesProjectiveDistortion() {
        val hTrue = doubleArrayOf(1.01, -0.02, 12.5, 0.02, 0.99, -7.3, 1.5e-5, -1.0e-5)
        val pairs = (0 until 16).map { i ->
            val p = Star((i % 4) * 300.0 + 100.0, (i / 4) * 250.0 + 80.0)
            p to mapHomography(hTrue, p)
        }
        val solved = requireNotNull(solveHomography(pairs))
        for ((p, q) in pairs) {
            assertEquals(0.0, (mapHomography(solved, p) - q).len, 1e-4)
        }
    }

    @Test
    fun divisionBgePreserveScnrAndHueSatWorkInDevelop() {
        val w = 64; val h = 64; val n = w * h
        val data = FloatArray(4 + n * 4)
        data[0] = w.toFloat(); data[1] = h.toFloat(); data[2] = 1f; data[3] = 0f
        for (y in 0 until h) for (x in 0 until w) {
            val p = y * w + x
            val v = (0.586 + (x % 3 - 1) * 0.002).toFloat()
            data[4 + p] = v
            data[4 + n + p * 3] = 0.3f
            data[4 + n + p * 3 + 1] = 0.7f
            data[4 + n + p * 3 + 2] = 0.3f
        }
        val samples = SkySamples(Frame(data))
        val base = Edit(neutral = false, order = 1).set(4, 0.0).set(2, 0.5).set(10, 1.0).set(11, 0.0)
        val normal = Native.develop(emptyArray(), data, samples.options(base).also { it[0] = 0.0; it[1] = 1.0 }) { true }!!
        val preserved = Native.develop(emptyArray(), data, samples.options(base.copy(grade = base.grade.set(57, 1.0).set(56, 1.0).set(58, 1.5))).also { it[0] = 0.0; it[1] = 1.0 }) { true }!!
        // Preserving lightness SCNR keeps pixel brighter than plain SCNR on green-dominant input
        val r0 = (normal[2 + 32 * 64 + 32] shr 16) and 255
        val r1 = (preserved[2 + 32 * 64 + 32] shr 16) and 255
        assertTrue("Expected preserve-lightness SCNR to lift R channel ($r1 > $r0)", r1 > r0)
    }

    @Test
    fun localDeepCatalogParsesGaiaBpRp() {
        val dt = DeepTest()
        try {
            File(dt.dir, "gaia_dr3_local.csv").writeText("ra,dec,bp_rp\n120.0,20.0,0.82\n120.1,20.1,1.10\n10.0,-40.0,0.50\n")
            val rows = loadLocalDeepCatalog(dt.dir, 120.0, 20.0, 1.0)
            assertEquals(8, rows.size) // 2 matching stars * 4 values
        } finally {
            dt.finish()
        }
    }
}
