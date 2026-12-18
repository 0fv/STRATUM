package sky.stratum

import java.io.File
import org.junit.*
import org.junit.Assert.*

class WorkflowRegressionTest {
    private val d=DeepTest()
    private val t=Target("M31",10.0,41.0)
    private val s=Step(1,t.name,t.ra,t.dec,60.0,10,0,settings="frameType=LIGHT")
    @After fun clean(){d.finish()}

    @Test fun channelsAndDarkPedestals(){
        fun rgb(name:String,base:Int): File{
            val planes=(1..3).map { k->d.image(name+k,64,64){_,_->base+10f*k} }
            val out=File(d.dir,name)
            val opt=LinearSettings().options(0.0)+List(3){Registration().native(1.0).toList()}.flatten()
            assertNotNull(Native.process(arrayOf(out.path,*planes.map {it.path}.toTypedArray()),opt){true})
            return out
        }
        val l=rgb("light",100)
        val dark=rgb("dark",0)
        val stats=d.stack(listOf(l),"out",dark=dark.path)!!
        assertEquals(1.0,stats[2],0.0)
        assertTrue(Frame.load(File(d.dir,"out")).data.drop(4).all {kotlin.math.abs(it-100)<.001})
        val x=d.image("mono",64,64){_,_->2f}
        val opts=LinearSettings(tool=3).options(0.0)+pixelPrograms("(\$T-X)/Y+Z")
        val file=File(d.dir,"math")
        assertNotNull(Native.process(arrayOf(file.path,l.path,dark.path,x.path,x.path),opts){true})
        assertTrue(Frame.load(file).data.drop(4).all {kotlin.math.abs(it-52)<.001})
        assertNull(Native.process(arrayOf(file.path+"missing",l.path,x.path),opts){true})
    }

    @Test fun bigStackAndRejection(){
        val normal=d.image("normal",16,16){_,_->13f}
        val high=d.image("high",16,16){_,_->3000f}
        val many=List(512){normal}+high
        for(mode in listOf(5,6)){
            val stats=d.stack(many,"stack"+mode,mode)!!
            assertEquals(256.0,stats[0],0.0)
            assertEquals(13f,Frame.load(File(d.dir,"stack"+mode)).data[5],.001f)
        }
        val sample=List(11){normal}+high
        assertEquals(256.0,d.stack(sample,"least",7)!![0],0.0)
        assertEquals(256.0,d.stack(sample,"esd",6)!![0],0.0)
    }

    @Test fun projectiveDrizzleAndChannels(){
        val src=d.image("grid",64,64){x,_->x.toFloat()}
        val sim=listOf(1.0,0.0,0.0,0.0)
        val h=listOf(1.0,.125,0.0,0.0,1.0,0.0,0.0,0.0)
        val p=doubleArrayOf(0.0,0.0,3.0,3.0,1.0,1.0,0.0)+sim+listOf(1.0,0.0,1.0,1.0,0.0,0.0,0.0,1.0)+h
        val out=File(d.dir,"drizzle")
        assertNotNull(Native.reduce(arrayOf(out.path,"","","","",src.path),p){true})
        assertEquals(24f,Frame.load(out).data[4+32*64+20],.001f)
        val args=LinearSettings().options(0.0)+List(3){sim}.flatten()+List(3){h}.flatten()
        val rgb=File(d.dir,"rgb")
        assertNotNull(Native.process(arrayOf(rgb.path,src.path,src.path,src.path),args){true})
        assertEquals(24f,Frame.load(rgb).data[4+32*64+20],.001f)
    }

    @Test fun headerAndMatching(){
        assertEquals("00 40 00.000",fitsAngle(10.0,true))
        assertEquals("00 00 00.000",fitsAngle(359.99999999,true))
        assertEquals("-00 15 00.000",fitsAngle(-.25,false))
        fun sample(offset:Int,temp:Double):Shot{
            val f=d.image("s"+offset+temp,16,16){_,_->10f}
            check(Native.patchFitsHeader(f.path,arrayOf("OBJCTRA","OBJCTDEC","OFFSET","CCD-TEMP"),arrayOf(fitsAngle(10.0,true),fitsAngle(-.25,false),offset.toString(),temp.toString())))
            val header=f.inputStream().use {fitsHeader(it)}
            assertEquals("00 40 00.000",header["OBJCTRA"])
            val meta=Native.sensor(arrayOf(f.path,""),false)!!.toList()
            return Shot(Photo(f.name,0,f.length()),meta,0,1.0,1.0,1.0,1.0,1.0,1.0,emptyList(),emptyList())
        }
        val l=sample(10,-10.0);val other=sample(50,-10.0)
        assertNotEquals(l.group,other.group)
        assertFalse(other.copy(kind=1).matches(l))
        assertTrue(sample(10,-5.0).copy(kind=1).matches(l))
        assertFalse(sample(10,-2.6).copy(kind=1).matches(l))
        assertTrue(sample(10,-4.0).copy(kind=1).matches(l,6.0,true))
        assertFalse(l.copy(kind=1,meta=l.meta.take(13)).matches(l.copy(meta=l.meta.take(13)),5.0,true))
        assertTrue(needsReview("! REVIEW"))
        assertTrue(needsReview("! REJECTED"))
        assertFalse(needsReview("MANUAL"))
        val wheel=Prop("w","FILTER_SLOT","Number","Ok",mapOf("FILTER_SLOT_VALUE" to "3"),true)
        assertEquals(3,verifiedSlot(0,wheel))
        assertThrows(IllegalArgumentException::class.java){verifiedSlot(2,wheel)}
        assertThrows(IllegalArgumentException::class.java){verifiedSlot(3,wheel.copy(state="Busy"))}
    }

    @Test fun ekosSettings(){
        val raw="""<SequenceQueue><Job><Exposure>1</Exposure><Type>Light</Type><Count>5</Count><ISOIndex>4</ISOIndex><UploadMode>1</UploadMode><Encoding>Native</Encoding></Job></SequenceQueue>"""
        val map=mapOf(4 to "800")
        assertThrows(IllegalArgumentException::class.java){readSequence(raw.byteInputStream(),t,emptyMap())}
        val imported=readSequence(raw.byteInputStream(),t,emptyMap(),isoByIndex=map).single()
        assertEquals("800",imported.recipe()["iso"])
        assertEquals("LOCAL",imported.recipe()["transfer"])
        assertEquals("RAW",imported.recipe()["encoding"])
        val xml=sequenceXml(listOf(imported),emptyMap(),isoByIndex=map)
        assertTrue("<ISOIndex>4</ISOIndex>" in xml)
        assertEquals(imported,readSequence(xml.byteInputStream(),t,emptyMap(),isoByIndex=map).single())
        val flat=s.copy(settings="frameType=FLAT;flatADU=30000;flatTol=100;skyFlat=1")
        val dark=s.copy(settings="frameType=DARK;darkFlat=1")
        val rows=readSequence(sequenceXml(listOf(flat,dark),emptyMap()).byteInputStream(),t,emptyMap())
        assertEquals("100",rows.first().recipe()["flatTol"])
        assertEquals("1",rows.first().recipe()["skyFlat"])
        assertEquals("DARKFLAT",rows.last().recipe().kind)
        assertNotNull(nextFlat(1.0,31000.0,30000.0,100.0))
    }

    @Test fun desktopDeadlineAndExpiry(){
        val job=s.copy(done=2,settings="stopAt=2027-02-02T12:00:00Z")
        val now=scheduleTime(job.recipe()["stopAt"])-30000
        assertTrue(job.timedOut(now))
        assertFalse(job.copy(done=10).timedOut(now))
        fun pack(choice:DeadlineExport)=unpackSchedule(schedulePack(listOf(job),emptyMap(),"/tmp/Ekos",emptySet(),choice).inputStream())
        assertThrows(IllegalArgumentException::class.java){pack(DeadlineExport.REQUIRE_CHOICE)}
        val time=pack(DeadlineExport.KEEP_TIME)
        assertTrue(">At</Condition>" in time.getValue("STRATUM.esl").decodeToString())
        assertTrue(">Sequence</Condition>" in pack(DeadlineExport.KEEP_COUNT).getValue("STRATUM.esl").decodeToString())
        assertEquals(10,readPlan(time,t,emptyMap()).single().planned())
    }

    @Test fun focusApproval(){
        fun scan(vararg h:Double)=adviseFocus(h.mapIndexed {i,x->1000+50*i to x},50)
        assertNull(scan(3.2,2.8,3.7,1.9,3.8,2.6,2.7).fit)
        val good=scan(4.0,3.0,2.3,2.0,2.3,3.0,4.0)
        assertTrue(good.verified(2.1))
        assertFalse(good.verified(3.0))
        assertEquals(900,predictedFocus(1000,50,1000,20.0,15.0,30.0))
    }
}
