package sky.stratum

import org.junit.Assert.*
import org.junit.Test

class ExtraTest {
    @Test fun guideTrend() {
        val model=RaTrend()
        assertEquals(25.0,model.estimate(1000,25.0),0.0)
        assertEquals(40.0,model.estimate(2000,40.0),0.0)
        assertEquals(62.5,model.estimate(3000,55.0),0.0)
        assertEquals(40.0,model.estimate(4000,40.0),0.0)
        model.reset()
        assertEquals(50.0,model.estimate(5000,50.0),0.0)
        assertEquals(60.0,model.estimate(6000,60.0),0.0)
        assertEquals(70.0,model.estimate(10000,70.0),0.0)
    }
    @Test fun filter() {
        assertEquals(998,filterPosition("1000","0，-2,5",2))
        assertTrue(runCatching { filterPosition("10","-20",1) }.isFailure)
        assertTrue(runCatching { filterPosition("100","1,2",3) }.isFailure)
    }
    @Test fun journal() {
        val s=frameStats(listOf("AF", "12-12 14:18:00  ! GUIDE  FRAME  M 31  LIGHT  F2  15.000s  HFR 1.25  ★ 72  frame.fits")).single()
        assertTrue(s.flagged)
        assertEquals("M 31",s.target)
        assertEquals(72,s.stars)
        assertEquals(1.25,s.hfr!!,0.0)
    }
    @Test fun hotPixels() {
        val raw=StackTest().sample(120f)
        val dark=StackTest().sample(20f)
        dark.data[100]=5000f
        assertEquals(100f,calibratePlane(raw,dark,null,null,true).data[100],0f)
        assertEquals(120f,raw.data[100],0f)
    }
}
