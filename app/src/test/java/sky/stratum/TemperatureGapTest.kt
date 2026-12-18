package sky.stratum

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class TemperatureGapTest {
    private fun entry(kind:Int,t:Double)=Entry31("$kind-$t","frame.fits",1,100,"",1,"2026-12-14","M31",
        kind,30.0,"1","CCD","A","C","100","10",t,"-8","640×480×1","1x1","0,0","MONO","X",0.0)

    @Test fun decimalBoundaryMatchesRawAndMaster() {
        for(k in listOf(1,4)) {
            val target=entry(if(k==1)0 else 3,-7.8)
            val dark=entry(k,-8.3)
            assertTrue(target.temp!!-dark.temp!! > 0.5)
            val rows=listOf(dark,entry(k,-7.8))
            assertEquals(2,rows.calibrationBatches().single().size)
            val master=Master31(File("master"),entry(k,-8.05),2,"NONE",listOf("a","b"),emptyList(),2,
                minTemp=-8.3,maxTemp=-7.8)
            val plan=resolve31(target,FlatMode.AUTO,emptyList(),listOf(dark),listOf(master))
            val choices=plan.options.getValue(k)
            assertEquals(setOf("LIB","MASTER"),choices.map{it.origin}.toSet())
            assertTrue(choices.all{"ΔT 0.5°C" in it.warnings})
            val outside=entry(k,-8.301)
            assertEquals(2,listOf(outside,rows.last()).calibrationBatches().size)
            val rejected=resolve31(target,FlatMode.AUTO,emptyList(),listOf(outside),listOf(master.copy(minTemp=-8.301)))
            assertNull(rejected.picks[k])
            assertTrue("ΔT 0.501°C" in rejected.reasons.getValue(k))
        }
    }

    @Test fun exactModeAndInvalidRanges() {
        assertTrue(withinTemperatureGap(0.0,0.0))
        assertFalse(withinTemperatureGap(1e-13,0.0))
        assertFalse(withinTemperatureGap(-1e-13,0.5))
        assertFalse(withinTemperatureGap(Double.NaN,0.5))
        assertFalse(withinTemperatureGap(Double.POSITIVE_INFINITY,0.5))
        val dark=entry(1,-8.3)
        val next=entry(1,Math.nextUp(-8.3))
        assertEquals(2,listOf(dark,next).calibrationBatches(0.0).size)
        assertNull(resolve31(next.copy(kind=0),FlatMode.AUTO,listOf(dark),emptyList(),emptyList(),Life(gap=0.0)).picks[1])
    }

    @Test fun decodedShotBoundary() {
        fun sample(kind:Int,t:Double)=Shot(Photo("x",0,1),List(14){if(it==9)t.toString() else "1"},
            kind,0.0,1.0,1.0,1.0,1.0,1.0,emptyList(),emptyList())
        for(k in listOf(1,4)){
            val target=sample(if(k==1)0 else 3,-7.8)
            assertTrue(sample(k,-8.3).matches(target,0.5,true))
            assertFalse(sample(k,-8.301).matches(target,0.5,true))
        }
    }
}
