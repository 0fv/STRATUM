package sky.stratum

import org.junit.Test
import org.junit.Assert.*
import kotlin.math.*

class PointingTest {
    private val now=1800000000000L
    @Test fun invertHorizon() {
        for(lat in listOf(-89.0,-32.0,0.0,53.0,89.0))for(lon in listOf(-179.0,35.0,179.0))
            for(a in 10..350 step 20) {
                val t=Target("X",a.toDouble(),a/2.0-90)
                assertEquals(0.0,t.distance(t.horizontal(lat,lon,now).equatorial(lat,lon,now)),1e-7)
            }
    }
    @Test fun solveAlignment() {
        val axis=Ray(.24,.34,.9).unit()
        val samples=List(8) { i->
            val t=Target("P",30.0+12*i,-5.0+i*i)
            val r=t.direction()
            SamplePoint(t,r,r.rotate(axis,.68))
        }
        val model=PointingModel(samples)
        assertTrue(model.rms<.001)
        val p=Ray(.1,.05,.9).unit()
        assertTrue(model.correct(p.rotate(axis,.68)).angle(p)<.001)
        assertTrue(runCatching { PointingModel(List(3) { samples.first() }) }.isFailure)
    }
    @Test fun stationSequence() {
        val roof=Observatory(StationMode(true,true),"D","C","L")
        val light=Step(name="A",ra=25.0,dec=20.0,seconds=5.0,total=20,filter=0)
        roof.validate(listOf(light),true,true,true,"W")
        assertEquals(listOf("FLAT_LIGHT_OFF","UNPARK","SHUTTER_OPEN","UNPARK"),roof.opening.map { it.key })
        assertEquals(listOf("FLAT_LIGHT_OFF","PARK","SHUTTER_CLOSE","PARK"),roof.closing.map { it.key })
        assertTrue(runCatching { roof.validate(listOf(light),true,true,true,"") }.isFailure)
        val flats=Observatory(StationMode(cover=true,flats=true),"","C","L")
        assertTrue(runCatching { flats.validate(listOf(light),false,false,false,"") }.isFailure)
        flats.validate(listOf(light.copy(settings="frameType=FLAT")),false,false,false,"")
        assertEquals("FLAT_LIGHT_ON",flats.opening.last().key)
        assertEquals("FLAT_LIGHT_OFF",flats.closing.first().key)
    }
}
