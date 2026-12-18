package sky.stratum

import kotlin.math.*
import org.junit.Test
import org.junit.Assert.*

class PeriodicGuideTest {
    @Test fun twoConsistentCycles() {
        val guide=PeriodicGuide(120.0)
        var e=0.0
        var cmd=0
        var improved=0
        for(i in 0..360) {
            val delta=55.0*cos((i-.5)*2*PI/120)
            e+=delta+cmd
            val out=guide.estimate(i*1000L,e,cmd)
            if(i<=240 || abs(e)<25)assertEquals(e,out,0.0)
            assertTrue(abs(e-out)<=min(80.0,abs(e)*.2)+1e-6)
            if((out-e)*cos((i+.5)*2*PI/120)>0)improved++
            cmd=if(abs(out)<25)0 else (-out*.65).roundToInt()
        }
        assertTrue(guide.ready)
        assertTrue(improved>80)
        assertEquals(30.0,guide.estimate(380000,30.0,0),0.0)
        assertFalse(guide.ready)
    }
    @Test fun rejectNoiseAndInconsistentCycles() {
        val guide=PeriodicGuide(120.0)
        for(i in 0..600) {
            val e=if(i<240)30.0*sin(i*PI/60)*(-1.0).pow(i/120) else if(i%2==0)100.0 else 120.0
            assertEquals(e,guide.estimate(i*1000L,e,0),0.0)
            assertFalse(guide.ready)
        }
        assertThrows(IllegalArgumentException::class.java){ PeriodicGuide(0.0) }
    }
}
