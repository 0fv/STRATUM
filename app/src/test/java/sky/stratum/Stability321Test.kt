package sky.stratum

import java.io.File
import org.junit.Test
import org.junit.Assert.*
import org.junit.Assume

class Stability321Test {
    private val light=Entry31("L","L.fits",1,100,"",1,"2026-12-14","M31",0,30.0,
        "1","CCD","A","C","100","10",-10.0,"-10","640×480×1","1x1","0,0","MONO","X",0.0)
    private val dark=light.copy(id="D",kind=1)
    private val readings=listOf(-10.1,-10.0,-9.9)
    @Test fun drift(){
        for(k in listOf(1,4)){
            val rows=List(30){dark.copy(kind=k,id="D$it",temp=readings[it%3])}
            assertEquals(30,rows.shuffled().calibrationBatches().single().size)
            assertEquals(3,rows.calibrationBatches(0.0).size)
            assertEquals(2,(rows+rows.first().copy(temp=-9.4)).calibrationBatches(10.0).size)
            assertEquals(2,(rows+rows.first().copy(temp=null)).calibrationBatches().size)
            assertEquals(2,(rows+rows.first().copy(setpoint="-9")).calibrationBatches().size)
            assertEquals(2,rows.mapIndexed{i,e->e.copy(cooling="U",night="2026-12-"+(14+i%2))}.calibrationBatches().size)
        }
    }
    @Test fun temperatureEndpoints(){
        val raw=readings.map{dark.copy(id=it.toString(),temp=it)}
        fun match(gap:Double)=resolve31(light,FlatMode.AUTO,emptyList(),raw,emptyList(),Life(gap=gap),lightTemps=readings)
        assertEquals(3,match(DEFAULT_GAP).picks.getValue(1).rows.size)
        assertNull(match(0.0).picks[1])
        assertEquals(2,resolve31(light,FlatMode.AUTO,emptyList(),raw,emptyList(),lightTemps=listOf(-10.0,-10.5)).picks.getValue(1).rows.size)
        val flat=light.copy(kind=3)
        assertNull(resolve31(flat,FlatMode.DARK_FLAT,emptyList(),listOf(dark.copy(kind=4)),emptyList(),
            flatTemps=listOf(-10.0,-10.6)).picks[4])
    }
    @Test fun masterRangeAndRanking(){
        val edge=Master31(File("edge"),dark,10,"NONE",listOf("D"),emptyList(),2)
        val center=edge.copy(file=File("center"),source=dark.copy(temp=-10.2),minTemp=-10.2,maxTemp=-10.2)
        val wide=edge.copy(file=File("wide"),minTemp=-10.2,maxTemp=-9.8)
        val p=resolve31(light,FlatMode.AUTO,emptyList(),emptyList(),listOf(edge,center,wide),lightTemps=listOf(-10.0,-10.4))
        assertEquals(center,p.picks[1]?.master)
        assertTrue(p.checks.getValue(wide.file).errors.isNotEmpty())
    }
    @Test fun roiFallback(){
        val s=job31(light.copy(bin=""),1,30,30.0,0).recipe()
        assertEquals(listOf(0,0,640,480),s.roi)
        assertEquals("",s["bin"])
        assertEquals(listOf(1,2,20,30),job31(light.copy(bin=""),1,30,30.0,0,plannedRoi=listOf(1,2,20,30)).recipe().roi)
    }
    @Test fun sensorSwitch(){
        fun recipe(fmt:String)=Recipe(mapOf("sensorFormat" to fmt))
        for(fmt in listOf("RAW16","MONO16","RGB24","BGR 24"))
            assertThrows(IllegalArgumentException::class.java){recipe(fmt).verifySensorFormat(null)}
        val p=Prop("CCD","CCD_CAPTURE_FORMAT","Switch","Ok",mapOf("a" to "On","b" to "Off"),true,
            labels=mapOf("a" to "RAW8","b" to "MONO16"))
        val r=recipe("MONO16")
        val change=cameraChanges(r,mapOf(p.key to p),"CCD").first()
        assertEquals(mapOf("b" to "On"),change.entries)
        change.validate(p)
        assertThrows(IllegalArgumentException::class.java){change.validate(p.copy(writable=false))}
        assertThrows(IllegalArgumentException::class.java){r.verifySensorFormat(p)}
        assertThrows(IllegalArgumentException::class.java){r.sensorSetting(p.copy(labels=mapOf("a" to "MONO16","b" to "MONO16")))}
        r.verifySensorFormat(p.copy(fields=mapOf("a" to "Off","b" to "On")))
    }
    @Test fun independentStacks(){
        val script="""stack bias rej sigma 2 4 -nonorm
            stack dark rej w 3 3 -32b
            stack pp_flat rej mad 1.5 6 -norm=mul
            register light
            stack r_light rej linear 2.5 3.5 -32b"""
        val recipe=parseProcessingScript(script)
        assertEquals(StackParams(),recipe.masterStacks[1])
        assertEquals(StackParams(1,2.0,4.0),recipe.masterStacks[2])
        assertEquals(StackParams(5,1.5,6.0),recipe.masterStacks[3])
        assertEquals(StackParams(7,2.5,3.5),StackParams(recipe.method,recipe.lo,recipe.hi))
        for(bad in listOf("rej w 1 3","rej unsupported 2 3","rej w 3 3 -unknown"))
            assertThrows(IllegalStateException::class.java){parseProcessingScript(script.replace("rej w 3 3",bad))}
    }
    @Test fun cancelPerSolve(){
        val index=File(System.getenv("STRATUM_INDEX")?:"fixtures","index-4107.fits")
        Assume.assumeTrue(index.exists())
        val frame=Frame.load(File("fixtures/M31.fits"))
        val xy=frame.stars.take(100).flatMap{listOf(it.x,it.y)}.toDoubleArray()
        var calls=0
        assertNull(Native.blind(index.path,xy,frame.w,frame.h,5){++calls<2})
        assertTrue(calls>=2)
    }
}
