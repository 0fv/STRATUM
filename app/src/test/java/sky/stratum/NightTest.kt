package sky.stratum

import org.junit.Test
import org.junit.Assert.*
import java.time.*

class NightTest {
    @Test fun recipeRoundtripAndLegacy() {
        val r=Recipe(mapOf("frameType" to "LIGHT","temp" to "-15","roi" to "0,10,100,200","after" to "23:11","gain" to "200"))
        assertEquals(r,Recipe.parse(r.pack()))
        assertTrue(Recipe.parse("").light)
        assertEquals(listOf(0,10,100,200),r.roi)
        for(bad in listOf("bin=0","gap=NaN","roi=0,3,1,0","after=25:00","frameType=DARK;angle=3","temperature=5","flatADU=3")) {
            assertTrue(bad,runCatching { Recipe.parse(bad) }.isFailure)
        }
    }
    @Test fun exposureWindow() {
        assertTrue(withinWindow("22:00","04:30",LocalTime.MIDNIGHT))
        assertFalse(withinWindow("22:00","04:30",LocalTime.of(4,30)))
        assertFalse(withinWindow("22:00","04:30",LocalTime.NOON))
        assertTrue(withinWindow("22:00","",LocalTime.of(23,59)))
        assertFalse(withinWindow("","04:30",LocalTime.NOON))
    }
    @Test fun readbackAndBounds() {
        val p=Prop("d","CCD_CONTROLS","Number","Ok",mapOf("Gain" to "12.01","Offset" to "0"),true,
            numbers=mapOf("Gain" to NumberSpec("0","100")))
        val changes=cameraChanges(Recipe.parse("gain=12;offset=0"),mapOf(p.key to p),"d")
        changes.forEach { it.validate(p) }
        assertFalse(changes.first().matches(p))
        assertTrue(changes.last().matches(p))
        assertFalse(changes.last().matches(p.copy(state="Busy")))
        assertTrue(runCatching { Setting(p.name,mapOf("Gain" to "110")).validate(p) }.isFailure)
        assertTrue(runCatching { changes.first().validate(p.copy(writable=false)) }.isFailure)
        assertTrue(runCatching { cameraChanges(Recipe.parse("gain=3"),emptyMap(),"d") }.isFailure)
    }
    @Test fun mosaicSerpentineAndWrap() {
        val t=Target("test",359.99,74.0)
        val g=LayoutGrid(3,3,20.0,0.0,1.0,1.0)
        val a=g.tiles(t)
        assertEquals(9,a.size)
        assertEquals(0.0,t.distance(a[4]),1e-7)
        assertEquals(.8,t.distance(a[5]),.001)
        assertTrue(a[5].ra<10 && a[3].ra>300)
        assertEquals("test R2C3",a[3].name)
        val c=Chart(t)
        val b=c.project(c.offset(.2,-.12,"X"))!!
        assertEquals(.2,b.first,1e-9)
        assertEquals(-.12,b.second,1e-9)
        assertTrue(runCatching { g.copy(cols=0) }.isFailure)
    }
    @Test fun solarEphemeris() {
        val sky=solarSystem(Instant.parse("2024-04-08T18:00:00Z").toEpochMilli())
        assertEquals(9,sky.size)
        assertTrue(sky[0].distance(sky[3])<2.0)
        assertTrue(sky.all { it.ra in 0.0..360.0 && it.dec in -90.0..90.0 })
        assertTrue(sky[0].dec in 6.0..9.0)
    }
    @Test fun refocusAndFlat() {
        val p=FocusPolicy(5.0,1.5,3.0)
        assertFalse(p.due(1000,5.0,6.0,3.0))
        assertTrue(p.due(300000,null,null,null))
        assertTrue(p.due(300,8.0,5.0,null))
        assertTrue(p.due(0,null,null,3.01))
        assertNull(nextFlat(1.0,31000.0,30000.0))
        assertEquals(4.0,nextFlat(1.0,2000.0,30000.0)!!,0.0)
        assertTrue(runCatching { nextFlat(1.0,0.0,30000.0) }.isFailure)
    }
    @Test fun horizonsAndFlip() {
        val l=Limits(30.0,0.0,15.0,88.0,5.0,listOf(50.0,10.0,10.0,0.0,10.0,10.0,10.0,20.0))
        assertEquals(35.0,l.floor(-22.5),1e-6)
        assertEquals(15.0,l.floor(90.0),1e-6)
        assertEquals(240000L,flipWaitMs(true,false,0.0,120.0,1.0))
        assertTrue(runCatching { flipWaitMs(true,false,0.0,120.0,-1.0) }.isFailure)
        assertEquals("280.0",mountGeo(30.0,-80.0)["LONG"])
    }
}
