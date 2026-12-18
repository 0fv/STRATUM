package sky.stratum

import java.io.File
import org.junit.Test
import org.junit.Assert.*
import kotlin.math.*

class OrbitsTest {
    val iss="""ISS (ZARYA)
1 25544U 98067A   26318.94812294  .00009771  00000+0  18276-3 0  9999
2 25544  51.6323 274.0377 0007413  26.4902 333.6464 15.49382049595126"""
    @Test fun tleAndPass() {
        val sat=readTle(iss).single()
        assertEquals(.00018276,sat.values[1],1e-10)
        val ms=scheduleTime("2026-11-14T22:45:17.822Z")
        assertEquals(jd(ms),sat.values[0],1e-7)
        val teme=Native.teme(sat.values,jd(ms))!!
        assertTrue(sqrt(teme.sumOf { it*it }) in 6700.0..6900.0)
        val intervals=passes(ms) { t->sat.topocentric(t,32.0,119.0).alt(32.0,119.0,t) }
        assertTrue(intervals.size in 2..12)
        assertTrue(intervals.all { it.peak in 0.0..90.0 && it.end>=it.start })
        assertTrue(runCatching { readTle(iss.replace("245","246").dropLast(1)+"7") }.isFailure)
        assertNull(sat.safeWindow(intervals.first(),Limits(32.0,119.0,20.0,80.0,null,emptyList()),0.0,ms+10*86400000))
    }
    @Test fun referenceVector() {
        val sgp4=doubleArrayOf(2451723.28495062,.28098e-4,34.2682,348.7242,.1859667,331.7664,19.3264,10.82419157)
        assertArrayEquals(doubleArrayOf(7022.4653,-1400.0830,.03995),Native.teme(sgp4,sgp4[0]),.002)
    }
    @Test fun minorBodies() {
        val table=File("app/src/main/assets/orbits.tsv").readLines().map(SmallBody::parse)
        assertEquals(13134,table.size)
        assertEquals(table.size,table.map { it.name }.distinct().size)
        for (alias in listOf("1I/", "2I/", "3I/ATLAS")) {
            assertTrue(table.single { it.name.startsWith(alias) }.e > 1.0)
        }
        val hyper=table.single { it.name=="(A/2024 U2)" }
        assertEquals(162.12541197,hyper.tp-hyper.epoch,1e-5)
        assertEquals(hyper.q,hyper.heliocentric(hyper.tp).norm,1e-8)
        val ms=scheduleTime("2026-12-01T00:00:00Z")
        for(c in table.filterIndexed { i,_->i%20==0 }) {
            assertEquals(c.q,c.heliocentric(c.tp).norm,1e-6)
            val t=c.position(ms)
            assertTrue(t.ra in 0.0..360.0 && t.dec in -90.0..90.0)
        }
        val circle=SmallBody("X",0.0,1.0,0.0,0.0,0.0,0.0,0.0)
        assertEquals(-1.0,circle.heliocentric(PI/.01720209895).x,1e-8)
        for(e in listOf(.99999,1.0,1.00001)) {
            val c=circle.copy(e=e)
            assertEquals(c.heliocentric(-40.0).norm,c.heliocentric(40.0).norm,1e-7)
        }
    }
}
