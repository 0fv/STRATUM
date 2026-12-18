package sky.stratum
import org.junit.Assert.*
import org.junit.Test
import java.io.File
class FieldReleaseTest {
    @Test fun timingIncludesRepeatsAndGapNotCompletedExposures(){
        val s=Step(name="M45",ra=0.0,dec=0.0,seconds=5.0,total=4,filter=0,done=2,settings="cycles=2;gap=3")
        assertEquals(57000L,estimateMs(s,2.0))
        assertEquals(13000L,estimateMs(s.copy(settings="cycles=0;gap=3"),0.0))
        assertEquals(0L,estimateMs(s.copy(done=8),0.0))
    }
    @Test fun headerAndFallback(){
        val tags=File("fixtures/M31.fits").inputStream().use(::fitsHeader)
        assertEquals(2.0,tags.getValue("EXPTIME").toDouble(),.00001)
        assertTrue(tags.getValue("OBJCTDEC").contains("41 16"))
        assertEquals("Red",tags.getValue("FILTER"))
        assertTrue(fitsHeader("broken".byteInputStream()).isEmpty())
        assertTrue(validName("X-T3 / scope".replace("/","·")))
        assertFalse(validName(""));assertFalse(validName("../file"))
    }
    @Test fun reportSeparatesLightAndCalibration(){
        val data="2026-12-13T12:00:00Z\tFRAME  M 31  LIGHT  F1  5.000s  HFR 1.2  ★ 300  test\n"+
            "2026-12-13T12:00:05Z\t! GUIDE  FRAME  M 31  LIGHT  F1  8.000s  HFR —  ★ —  b\n"+
            "2026-12-13T12:00:15Z\tFRAME  M 31  DARK  F1  8.000s  HFR —  ★ —  c\n"+
            "2026-12-13T12:00:16Z\tGUIDE_RMS  1.25\n2026-12-13T12:00:20Z\tAF  /  1250"
        val s=nightSummary(data,false)
        listOf("M 31   1/2","5.0 s","50.0%","1.25 px","1250").forEach { assertTrue(s,s.contains(it)) }
        assertFalse(nightSummary("",true).contains("NaN"))
    }
    @Test fun weatherAndQuality(){
        assertEquals(20.0,dewPoint(20.0,100.0)!!,.01)
        assertNull(dewPoint(15.0,0.0));assertNull(dewPoint(15.0,120.0))
        val good=Shot(Photo("a.fits",0,10),List(13){""},0,100.0,2.0,1.0,2.0,3.0,.96,List(45){Star(1.0,1.0)},emptyList())
        val base=referenceQuality(listOf(good))
        assertTrue(qualityFlags(good,base).isEmpty())
        assertEquals(6,qualityFlags(good.copy(bg=200.0,hfr=6.0,stars=emptyList(),round=.1,noise=8.0,guide="! GUIDE"),base).size)
        assertTrue(qualityFlags(good.copy(kind=1,stars=emptyList()),base).isEmpty())
    }
}
