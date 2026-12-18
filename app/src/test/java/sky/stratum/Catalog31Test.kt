package sky.stratum

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.io.File

class Catalog31Test {
    private val light=Entry31("l","l.fits",1,1024,"",1,"2026-12-14","M31",0,120.0,"L","CCD","A","C","100","10",-10.0,
        shape="100×100×1",bin="1x1",roi="0,0",cfa="MONO",optical="opt1",angle=0.0)
    private val dark=light.copy(id="d",kind=1)
    private val bias=light.copy(id="b",kind=2,exposure=.01)
    private val flat=light.copy(id="f",kind=3,exposure=2.5)
    private val df=flat.copy(id="df",kind=4)
    private val entries=listOf(dark,flat,bias,df)
    @Test fun types(){
        listOf("Light Frame","dark","offset","flat","Flat DARK").forEachIndexed{i,s->assertEquals(i,classifyFrame(s,""))}
        assertEquals(4,classifyFrame("","DarkFlat_01.fit"))
        assertEquals(-1,classifyFrame("","DSC001.RAF"))
    }
    @Test fun rejectConflicts(){
        for(x in listOf(dark.copy(device="B"),dark.copy(camera="X"),dark.copy(offset="9"),dark.copy(gain="90"),
            dark.copy(temp=-10.1),dark.copy(exposure=120.001),dark.copy(shape="50×50×1"),dark.copy(bin="2x2"),
            dark.copy(roi="10,10"),dark.copy(cfa="0112"),flat.copy(optical="opt2"),flat.copy(angle=1.0),flat.copy(filter="R")))
            assertTrue(x.toString(),suitability(x,light,Life(gap=0.0)).errors.isNotEmpty())
        val fuzzy=suitability(dark.copy(temp=-10.2),light,Life(gap=1.0))
        assertTrue(fuzzy.errors.isEmpty()&&fuzzy.warnings.isNotEmpty())
        assertTrue(suitability(dark.copy(temp=null),light,Life()).warnings.contains("TEMP?"))
        assertTrue(suitability(dark.copy(temp=null),light,Life(strict=true)).errors.isNotEmpty())
    }
    @Test fun uncooled(){
        val d=dark.copy(cooling="U")
        val l=light.copy(cooling="U")
        assertTrue(suitability(d,l,Life()).errors.isEmpty())
        assertTrue("NIGHT" in suitability(d.copy(night="2026-12-13"),l,Life()).errors)
        assertTrue(suitability(df,light,Life()).errors.isNotEmpty())
        assertTrue(suitability(df,flat,Life()).errors.isEmpty())
    }
    @Test fun lifecycle(){
        val date=LocalDate.parse(light.night)
        assertNull(ageWarning(bias,Life(),date.plusMonths(5)))
        assertEquals("REVIEW",ageWarning(bias,Life(),date.plusMonths(6)))
        assertEquals("RENEW",ageWarning(bias,Life(),date.plusMonths(12)))
        assertEquals("RENEW",ageWarning(dark,Life(),date.plusMonths(6)))
        assertNull(ageWarning(dark,Life(dark=9),date.plusMonths(6)))
    }
    @Test fun flatPolicies(){
        fun plan(m:FlatMode,rows:List<Entry31>)=resolve31(light,m,emptyList(),rows,emptyList())
        val p=plan(FlatMode.BIAS,entries)
        assertTrue(!p.needs(4)&&p.needs(2)&&4 !in p.picks&&p.missing.isEmpty())
        assertEquals("DARKFLAT",plan(FlatMode.AUTO,entries).flatUse)
        assertEquals("BIAS",plan(FlatMode.AUTO,entries-df).flatUse)
        assertEquals("NONE",plan(FlatMode.NONE,entries).flatUse)
        assertTrue(plan(FlatMode.AUTO,listOf(flat)).uncorrected)
        assertEquals(setOf(2),plan(FlatMode.BIAS,entries-bias).missing)
        assertEquals(setOf(4),plan(FlatMode.DARK_FLAT,entries-df).missing)
        assertEquals(setOf(4),plan(FlatMode.DARK_FLAT,entries-df+df.copy(mark=-1)).missing)
    }
    @Test fun precedenceAndVersion(){
        val m=Master31(File("test.fits"),flat,10,"DARKFLAT",listOf("f"),emptyList(),2)
        fun pick(mode:FlatMode,sel:List<Entry31>)=resolve31(light,mode,sel,entries,listOf(m)).flat?.origin
        assertEquals("SELECT",pick(FlatMode.AUTO,listOf(flat)))
        assertEquals("MASTER",pick(FlatMode.AUTO,emptyList()))
        assertEquals("LIB",pick(FlatMode.BIAS,emptyList()))
        assertEquals("LIB",pick(FlatMode.NONE,emptyList()))
    }
    @Test fun queue(){
        val d=job31(light,1,30,light.exposure,0)
        val pair=job31(flat,4,15,flat.exposure,0)
        assertEquals("DARKFLAT",pair.recipe().kind)
        assertEquals("10",d.recipe()["offset"])
        assertEquals(2,outstanding31(listOf(d,d,pair),emptyList()).size)
        assertEquals(10,outstanding31(listOf(d),listOf(d.copy(done=10))).single().total)
        assertTrue(outstanding31(listOf(d),listOf(d)).isEmpty())
    }
}
