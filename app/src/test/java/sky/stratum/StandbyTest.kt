package sky.stratum
import org.junit.Test
import org.junit.Assert.*

class StandbyTest {
    @Test fun coordinates(){
        assertEquals("RA  00h 42m 44s    DEC  +41° 16′ 09″",Target("M31",10.68479,41.26906).standbyCoordinates())
        assertEquals("RA  00h 00m 00s    DEC  −00° 30′ 00″",Target("wrap",359.999999,-.5).standbyCoordinates())
        assertEquals("—",Target("bad",Double.NaN,0.0).standbyCoordinates())
    }
    @Test fun followsCenterAndNeighbourDirection(){
        val a=Target("A",359.9,0.0,magnitude=5.0)
        val b=Target("B",0.1,2.0,magnitude=6.0)
        val c=Target("C",179.0,1.0,magnitude=4.0)
        val objects=listOf(a,b,c)
        val east=nearbyObjects(Chart(a),objects).single()
        assertEquals("B",east.first.name)
        assertTrue(east.second.first>0&&east.second.second>0)
        val west=nearbyObjects(Chart(b),objects).single()
        assertEquals("A",west.first.name)
        assertTrue(west.second.first<0&&west.second.second<0)
        assertTrue(nearbyObjects(Chart(c),objects).isEmpty())
    }
}
