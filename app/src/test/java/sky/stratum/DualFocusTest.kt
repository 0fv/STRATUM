package sky.stratum

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DualFocusTest {
    private fun stars(n: Int): Frame {
        val pixels = FloatArray(4 + 96 * 48)
        pixels[0] = 96f
        pixels[1] = 48f
        pixels[2] = 1f
        repeat(n) {
            val center = 4 + 96 * 24 + 16 + it * 24
            pixels[center] = 100f
            for (delta in listOf(1, -1, 96, -96)) pixels[center + delta] = 45f
        }
        return Frame(pixels)
    }

    @Test fun requireBothAndInvalidateOnlyRetakenPath() {
        val trials = DualFocus(FocusTrial(stars(3)), FocusTrial(stars(1)))
        val first = trials.confirm(false)
        assertTrue(first.main.confirmed)
        assertFalse(first.complete)
        val both = first.confirm(true)
        assertTrue(both.complete)
        assertFalse(both.confirm(true).complete)
        val retake = both.invalidate(false, true)
        assertTrue(retake.main.confirmed)
        assertFalse(retake.complete)
        assertNull(retake.guide.frame)
        assertEquals(both.guide.hfr, retake.guide.previous)
        assertFalse(retake.confirm(true).complete)
        assertFalse(both.invalidate(true, true).complete)
    }

    @Test fun emptyOrSparseFramesCannotPass() {
        val pair = DualFocus(FocusTrial(stars(2)), FocusTrial(stars(0)))
        assertFalse(pair.confirm(false).main.confirmed)
        assertFalse(pair.confirm(true).guide.confirmed)
        assertFalse(pair.confirm(false, true).main.confirmed)
        assertTrue(pair.confirm(true, true).guide.confirmed)
    }

    @Test fun neverUsePrimarySensorAsGuideOrCompeteWithPhd() {
        assertFalse(guideAvailable("A", "A", false, false))
        assertFalse(guideAvailable("A", "", false, false))
        assertFalse(guideAvailable("A", "B", false, true))
        assertTrue(guideAvailable("A", "B", false, false))
        assertTrue(guideAvailable("A", "A", true, false))
    }

    @Test fun guideFocusStopsAfterInFlightFrameAndDoesNotReuseStaleHfr() = runBlocking {
        val session = GuideFocusRun("B", false, 1.0, loop = true)
        var calls = 0
        session.acquire {
            when (++calls) {
                1 -> stars(1)
                2 -> { session.stop(); stars(0) }
                else -> error("Unexpected extra exposure")
            }
        }
        val result = requireNotNull(session.reading)
        assertEquals(2, calls)
        assertEquals(2, result.number)
        assertNull(result.trial.hfr)
        assertEquals(stars(1).hfr, result.trial.previous)
        assertEquals(stars(1).hfr, result.best)
    }

    @Test fun guideFocusSingleAndStopBeforeFirstExposure() = runBlocking {
        val single = GuideFocusRun("B", false, 1.0, loop = false)
        single.acquire { check(single.reading == null); stars(2) }
        assertEquals(1, single.reading?.number)
        assertEquals(2, single.reading?.trial?.frame?.stars?.size)
        assertEquals(stars(2).hfr, single.reading?.trial?.hfr)
        val stopped = GuideFocusRun("A", true, 1.0, loop = true)
        stopped.stop()
        stopped.acquire { error("Stopped while connecting") }
        assertNull(stopped.reading)
    }

    @Test fun guideFocusRejectsIsolatedPeaksWithUnrelatedNearbyNoise() {
        val dark = stars(0)
        val center = 4 + 96 * 24 + 32
        dark.data[center] = 100f
        for (delta in listOf(5, -5, 480, -480)) dark.data[center + delta] = 45f
        assertTrue(dark.stars.isNotEmpty())
        val reading = GuideReading.measure(dark, null)
        assertTrue(reading.trial.frame!!.stars.isEmpty())
        assertNull(reading.trial.hfr)
        assertNull(reading.best)
    }

    @Test fun guideFocusTracksWidthOfSimulatedStar() {
        fun star(sigma: Double): Frame {
            val frame = stars(0)
            for (y in -6..6) for (x in -6..6) {
                frame.data[4 + 96 * (24 + y) + 48 + x] =
                    (1000 * kotlin.math.exp(-(x*x + y*y) / (2*sigma*sigma))).toFloat()
            }
            return frame
        }
        val wide = GuideReading.measure(star(2.0), null)
        val sharp = GuideReading.measure(star(1.0), wide)
        val wider = GuideReading.measure(star(2.5), sharp)
        assertTrue(sharp.trial.hfr!! < wide.trial.hfr!!)
        assertEquals(sharp.trial.hfr, wider.trial.previous)
        assertEquals(sharp.trial.hfr, wider.best)
    }
}
