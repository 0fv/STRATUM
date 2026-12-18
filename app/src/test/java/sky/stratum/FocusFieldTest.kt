package sky.stratum

import org.junit.Test
import org.junit.Assert.*

class FocusFieldTest {
    @Test fun edgesMatchCropsForOddSizes() {
        for (length in listOf(10,11,12,1024,1280)) {
            val stars = List(length) { Star(it+.9,0.0,hfr=1.0) }
            val bins = fieldCells(length,15,stars)
            assertEquals(0,cellEdge(length,0))
            assertEquals(length,cellEdge(length,3))
            for (i in 0..2) assertEquals(cellEdge(length,i+1)-cellEdge(length,i),bins[i].count)
        }
    }

    @Test fun touchZoomAndPanBounds() {
        assertEquals(-100f,panAxis(0f,100f,0f,2f,1200f,600),.001f)
        assertEquals(-80f,panAxis(-100f,100f,20f,1f,1200f,600),.001f)
        assertEquals(300f,panAxis(0f,100f,800f,1f,1200f,600),.001f)
        assertEquals(0f,panAxis(0f,100f,-800f,1f,200f,600),.001f)
    }

    @Test fun regionMediansAndSparseStars() {
        val points = listOf(1.0,1.5,2.5,40.0).map { Star(10.0,10.0,hfr=it) } +
            listOf(Star(0.0,0.0,hfr=1.0), Star(30.0,30.0,hfr=2.0),Star(29.99,29.99,hfr=1.0),
                Star(23.0,24.0,hfr=Double.NaN),Star(-1.0,5.0,hfr=2.0))
        val cells = fieldCells(30,30,points)
        assertEquals(9,cells.size)
        assertEquals(FieldCell(4,2.0),cells[4])
        assertEquals(FieldCell(1,null),cells[8])
        assertEquals(6,cells.sumOf { it.count })
        assertTrue(runCatching { fieldCells(0,1,points) }.isFailure)
    }
    @Test fun zoneFitAndRejectedScans() {
        val samples = (0..6).map { i ->
            FieldSample(i*50,List(9) { j ->
                val delta=i-(if(j==4) 3 else j)
                FieldCell(5,1.0+delta*delta*.3)
            })
        }
        assertEquals(150,samples.cellFocus(4))
        assertEquals(100,samples.cellFocus(2))
        assertNull(samples.cellFocus(0))
        assertNull(samples.take(6).cellFocus(4))
        assertNull(samples.reversed().cellFocus(4))
        assertNull(samples.map { it.copy(cells=List(9){FieldCell(2,null)}) }.cellFocus(4))
        assertNull(samples.map { it.copy(cells=List(9){FieldCell(6,1.0)}) }.cellFocus(4))
    }
}
