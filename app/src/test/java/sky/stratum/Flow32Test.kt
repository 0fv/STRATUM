package sky.stratum

import java.io.File
import org.junit.Test
import org.junit.Assert.*

class Flow32Test {
    private val light=Entry31("L","L.fits",1,100,"",1,"2026-12-14","M31",0,30.0,
        "1","CCD","A","U","100","10",15.0,shape="640×480×1",bin="1x1",roi="0,0",cfa="MONO",optical="X",angle=0.0)
    private val dark=light.copy(id="D",kind=1)
    private val flat=light.copy(id="F",kind=3,exposure=2.0)
    private val bias=light.copy(id="B",kind=2,exposure=.001)
    private val df=flat.copy(id="DF",kind=4)
    private val want=job31(light,1,30,30.0,0)
    @Test fun constantCalibratedPreview(){
        val frame=Frame(floatArrayOf(96f,80f,1f,0f)+FloatArray(96*80){700f})
        for(order in 0..1){
            val a=SkySamples(frame).options(Edit(order=order))
            assertTrue(a[1].toFloat()>a[0].toFloat())
            val px=requireNotNull(Native.develop(arrayOf(""),frame.data,a){true})
            assertEquals(2+96*80,px.size)
        }
    }
    @Test fun queue(){
        fun needed(vararg rows:Step)=outstanding31(listOf(want),rows.toList()).sumOf{it.total}
        for(n in listOf(0,10,15,20,30))assertEquals(30-n,needed(want.copy(done=30-n)))
        assertEquals(30,needed(want.copy(settings=want.settings+";stopAt=2024-01-01T01:00:00Z")))
        assertEquals(10,needed(want.copy(total=10,done=10,settings=want.settings+";cycles=3")))
        assertEquals(0,needed(want.copy(settings=want.settings+";cycles=0")))
    }
    @Test fun roi(){
        assertEquals(listOf(0,0,640,480),want.recipe().roi)
        assertEquals(listOf(2,4,1280,960),job31(light.copy(bin="2x2",roi="2,4"),1,30,30.0,0).recipe().roi)
    }
    @Test fun nights(){
        val other=df.copy(id="next",night="2026-12-15",taken=2)
        for(base in listOf(flat,flat.copy(night=other.night))){
            for(rows in listOf(listOf(df,other),listOf(other,df))){
                val p=resolve31(base,FlatMode.DARK_FLAT,emptyList(),rows,emptyList())
                assertEquals(base.night,p.picks.getValue(4).rows.single().night)
            }
        }
    }
    @Test fun temperature(){
        val near=dark.copy(id="near",temp=15.1)
        val far=dark.copy(id="far",temp=18.0,taken=2)
        fun plan(temps:List<Double?>)=resolve31(light,FlatMode.AUTO,emptyList(),listOf(near,far),emptyList(),
            Life(gap=5.0,strict=true),lightTemps=temps)
        assertEquals("near",plan(listOf(15.0,15.2)).picks[1]?.first?.id)
        assertEquals("far",plan(listOf(15.0,21.0)).picks[1]?.first?.id)
        assertNull(plan(listOf(15.0,null)).picks[1])
        assertNull(plan(listOf(15.0,25.0)).picks[1])
    }
    @Test fun lightTemperatureIsNotGroupIdentity(){
        fun shot(t:String)=Shot(Photo("L",0,100),listOf("640","480","1","","CCD","M31","LIGHT","30","100",t,"1","1x1","0,0","10"),
            0,1.0,1.0,1.0,1.0,1.0,1.0,emptyList(),emptyList())
        assertEquals(shot("-12.4").group,shot("-12.6").group)
        assertNotEquals(shot("-12.4").copy(kind=1).group,shot("-12.6").copy(kind=1).group)
    }
    @Test fun pinned(){
        val a=Master31(File("a.fits"),dark,10,"NONE",listOf("d"),emptyList(),2)
        val b=a.copy(file=File("b.fits"))
        fun plan(items:List<Master31>)=resolve31(light,FlatMode.AUTO,emptyList(),emptyList(),items,overrides=mapOf(1 to "b.fits"))
        assertEquals(b,plan(listOf(a,b)).picks[1]?.master)
        assertEquals(setOf(1),plan(listOf(a)).unavailable)
        assertNull(plan(listOf(a)).picks[1])
    }
    @Test fun biasAlreadyApplied(){
        val ssf=parseProcessingScript(File("fixtures/scripts/OSC_Preprocessing.ssf").readText())
        val mode=requireNotNull(ssf.requiredMode)
        val a=resolve31(light,mode,emptyList(),listOf(dark,flat,bias,df),emptyList())
        assertEquals("BIAS",a.flatUse)
        assertTrue(ssf.missing(a).isEmpty())
        val ready=Master31(File("bias_flat.fits"),flat,20,"BIAS",listOf(flat.id),emptyList(),2)
        val b=resolve31(light,mode,emptyList(),listOf(dark),listOf(ready))
        assertNull(b.picks[2])
        assertTrue(ssf.missing(b).isEmpty())
        assertEquals(setOf(2),ssf.missing(resolve31(light,mode,emptyList(),listOf(dark,flat,df),emptyList())))
    }
    @Test fun rejectionSyntax(){
        for((key,method) in mapOf("sigma" to 1,"mad" to 5,"linear" to 7,"winsorized" to 2)){
            val r=parseProcessingScript("register light\nstack r_light rej $key 2.5 3.5 -32b")
            assertEquals(method,r.method)
            assertEquals(2.5,r.lo,0.0);assertEquals(3.5,r.hi,0.0)
        }
    }
    @Test fun sensorFormat(){
        fun esq(fmt:String)=readSequence(("<SequenceQueue><Job><Type>Light</Type><Format>"+fmt+
            "</Format><Encoding>FITS</Encoding><Exposure>30</Exposure><Count>4</Count></Job></SequenceQueue>").byteInputStream(),Target("M31",10.0,41.0),emptyMap()).single()
        val p=Prop("CCD","CCD_CAPTURE_FORMAT","Switch","Ok",mapOf("F0" to "On"),true,labels=mapOf("F0" to "RAW8"))
        assertNotEquals(esq("RAW8"),esq("RAW16"))
        esq("RAW8").recipe().verifySensorFormat(p)
        assertThrows(IllegalArgumentException::class.java){esq("RAW16").recipe().verifySensorFormat(p)}
        assertTrue(sequenceXml(listOf(esq("RAW16")),emptyMap()).contains("<Format>RAW16</Format>"))
    }
}
