package sky.stratum

import org.junit.Test
import org.junit.Assert.*

class Fix324Test {
    private val target = Target("M31",10.0,41.0)
    private fun esq(kind:String,fmt:String, d:Int=0, root:String="")=readSequence(
        "<SequenceQueue>$root<Job><Type>$kind</Type><Exposure>2</Exposure><Count>3</Count><Format>$fmt</Format><Encoding>FITS</Encoding><GuideDitherPerJob>$d</GuideDitherPerJob></Job></SequenceQueue>".byteInputStream(),target,emptyMap()).single()
    @Test fun formats(){
        val row=esq("Light","RAW16")
        val draft=JobDraft(row,copy=true)
        assertEquals("RAW16",draft.draft(target).recipe()["sensorFormat"])
        val df=esq("Flat","RAW16").darkFlatPairs(listOf(2.0,2.0)).single()
        assertEquals("RAW16",df.recipe()["sensorFormat"])
        val other=df.copy(settings=df.settings.replace("RAW16","RAW8"))
        assertEquals(2,outstanding31(listOf(df),listOf(other)).sumOf{it.total})
        assertTrue(outstanding31(listOf(df),listOf(df)).isEmpty())
    }
    @Test fun ditherExchange(){
        for((d,local) in mapOf(-1 to "0",0 to "",1 to "1",2 to "2")){
            val row=esq("Light","RAW16",d)
            assertEquals(local,row.recipe()["ditherN"])
            val xml=sequenceXml(listOf(row),emptyMap())
            assertTrue(xml.contains("<GuideDitherPerJob>$d</GuideDitherPerJob>"))
            fun parse(s:String)=readSequence(s.byteInputStream(),target,emptyMap()).single().recipe()
            assertEquals(local,parse(xml)["ditherN"])
            if(d==0)assertEquals("0",parse(xml.replace(" stratumDither='ekos'",""))["ditherN"])
        }
    }
    @Test fun limitsExchange(){
        val limits="""<GuideDeviation enabled="true">1.2</GuideDeviation><GuideStartDeviation enabled="true">0.6</GuideStartDeviation>
            <RefocusEveryN enabled="true">30</RefocusEveryN><RefocusOnTemperatureDelta enabled="true">2</RefocusOnTemperatureDelta>
            <RefocusOnMeridianFlip enabled="true"/><HFRCheck enabled="true"><HFRCheckAlgorithm>2</HFRCheckAlgorithm>
            <HFRCheckThreshold>10</HFRCheckThreshold><HFRCheckFrames>2</HFRCheckFrames></HFRCheck>"""
        val row=esq("Light","RAW16",root=limits)
        val recipe=row.recipe()
        assertEquals("30",recipe["RefocusEveryN"])
        assertEquals("1.2",recipe["GuideDeviation"])
        val copy=JobDraft(row,copy=true).draft(target)
        val xml=sequenceXml(listOf(row,copy),emptyMap())
        assertEquals(1,Regex("<GuideDeviation ").findAll(xml).count())
        val rows=readSequence(xml.byteInputStream(),target,emptyMap())
        for(s in rows)assertEquals(recipe.limitsXml(),s.recipe().limitsXml())
        assertTrue(runCatching{sequenceXml(listOf(row,esq("Light","RAW16")),emptyMap())}.isFailure)
        assertTrue(esq("Light","RAW16",root=limits.replace("true","false")).recipe().limitsXml().isEmpty())
        val g=recipe.guideLimits()!!
        repeat(3){assertTrue(g.sample(.25,2.0))}
        assertTrue(g.startReady)
        assertTrue(g.sample(.5,2.0))
        assertFalse(g.startReady || g.exceeded)
        assertFalse(g.sample(.61,2.0))
        assertTrue(g.exceeded)
        g.reset()
        assertFalse(g.exceeded)
        val h=EkosHfr(recipe)
        h.focused(2.0)
        h.focused(4.0)
        assertFalse(h.due(4.0))
        assertTrue(h.due(3.4))
    }
    @Test fun flatCalibration(){
        val suffix="\nregister pp_light\nstack r_pp_light rej 3 3"
        val a=parseProcessingScript("calibrate light -dark=d"+suffix)
        val b=parseProcessingScript("calibrate flat -dark=d\ncalibrate light -flat=f"+suffix)
        val l=Entry31("l","l.fits",1,1,"",1,"2026-12-15","M31",0,30.0,cooling="C",temp=-10.0)
        val f=l.copy(id="flat",kind=3,exposure=2.0)
        val df=f.copy(id="df",kind=4)
        val dark=l.copy(id="d",kind=1)
        fun resolve(vararg rows:Entry31)=resolve31(l,FlatMode.AUTO,rows.toList(),emptyList(),emptyList())
        val p=resolve(f,df)
        val q=resolve(f,dark)
        assertEquals(setOf(3,4),b.masters)
        assertEquals(FlatMode.DARK_FLAT,b.requiredMode)
        assertTrue(b.missing(p).isEmpty())
        assertEquals(setOf(4),b.missing(q))
        assertTrue(a.missing(q).isEmpty())
        assertTrue(1 in b.excluded)
        val master=Master31(java.io.File("flat.fits"),f,8,"DARKFLAT",listOf("flat"),emptyList(),2)
        fun reuse(correction:String)=resolve31(l,FlatMode.DARK_FLAT,emptyList(),emptyList(),
            listOf(master.copy(correction=correction)),disabled=b.excluded,allowLightBias=false)
        assertTrue(b.missing(reuse("DARKFLAT")).isEmpty())
        for(wrong in listOf("NONE","BIAS","?"))assertTrue(3 in b.missing(reuse(wrong)))
        assertEquals("RAW16",job31(f,4,2,2.0,0,sensorFormat="RAW16").recipe()["sensorFormat"])
    }
    @Test fun normalization(){
        fun norm(s:String)=parseProcessingScript("# test\nstack $s\nregister pp_light\nstack r_pp_light rej 3 3")
        norm("dark rej 3 3 -nonorm")
        norm("pp_flat rej 3 3 -norm=mul")
        for(bad in listOf("dark rej 3 3 -norm=mul","pp_flat rej 3 3 -nonorm","bias rej 3 3 -norm=mul")){
            val e=runCatching{norm(bad)}.exceptionOrNull()
            assertTrue(e?.message?.contains("SSF · 2 · stack $bad")==true)
        }
    }
}
