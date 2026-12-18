package sky.stratum

import org.junit.*
import org.junit.Assert.*
import java.io.File

class ProcessingTest {
    @Test fun standardSirilScripts(){
        val files=File("fixtures/scripts").listFiles()!!.filter {it.extension=="ssf"}
        assertEquals(3,files.size)
        for(file in files){
            val recipe=parseProcessingScript(file.readText())
            assertEquals(setOf(1,2,3),recipe.masters)
            assertEquals(file.name.contains("Drizzle"),recipe.mosaic)
            assertEquals(2,recipe.method)
        }
        for(bad in listOf("rm data","register light\nstack r_light rej 0 3","register light -bogus\nstack r_light med"))
            assertThrows(Exception::class.java){parseProcessingScript(bad)}
    }

    @Test fun recordAndMap(){
        val line="12-13 15:40:07  FRAME  M 31  LIGHT  F4  12.000s  HFR 3.20  ★ 42  I-001.fits  ·  BG 320.0  ·  SIG 3.6  ·  RMS 0.10  ·  OK"
        val record=frameStats(listOf(line)).single()
        assertEquals(true,record.accepted)
        assertEquals(.1,record.rms!!,1e-6)
        assertEquals(320.0,record.sky!!,1e-6)
        assertEquals(3.6,record.noise!!,1e-6)
        assertEquals("I-001.fits",record.name)
        assertEquals("SN Foo",readTransients("name,ra_deg,dec_deg,mag\nFoo,10,20,12.3").single().name)
        for(key in listOf("bounds","chinese","western")){
            val data=File("app/src/main/assets/$key.bin").readBytes()
            assertTrue(SkyEdges(data).project(Chart(Target("",0.0,0.0)),1.0).size>10)
        }
    }

    @Test fun movieAndSelection(){
        val root=java.nio.file.Files.createTempDirectory("ser").toFile()
        try{
            fun movie(big:Int,colors:Int=0):ByteArray{
                val header=java.nio.ByteBuffer.allocate(178).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                header.put("LUCAM-RECORDER".toByteArray())
                header.putInt(0).putInt(colors).putInt(big).putInt(32).putInt(32).putInt(16).putInt(3)
                val data=java.nio.ByteBuffer.allocate(32*32*3*2*(if(colors>=100)3 else 1)).order(if(big==1)java.nio.ByteOrder.BIG_ENDIAN else java.nio.ByteOrder.LITTLE_ENDIAN)
                repeat(3){i->repeat(1024){j->
                    data.putShort((if(i==1 && j%4<2)60000 else 10).toShort())
                    if(colors>=100)data.putShort(23).putShort(72)
                }}
                return header.array()+data.array()
            }
            for((idx,pair) in listOf(0 to 0,1 to 0,0 to 8,1 to 101).withIndex()){
                val dir=File(root,idx.toString()).apply {mkdir()}
                val sequence=SerSequence(movie(pair.first,pair.second).inputStream())
                val out=sequence.extract(dir,3,1){_,_->}.single()
                assertEquals("SER_000002.fits",out.name)
                val frame=Frame.load(out)
                if(pair.second==0)assertEquals(60000f,frame.data[4],.01f)
                if(pair.second==8)assertEquals("RGGB",out.inputStream().use {fitsHeader(it)}["BAYERPAT"])
                if(pair.second==101)assertEquals(72f,frame.data[4+1024],.01f)
            }
            val rows=(1..4).map {i->Shot(Photo("light_000"+i+".fits",0,1),listOf("32","32","1"),0,0.0,1.0,1.0,1.0,1.0,1.0,emptyList(),emptyList(),selected=i!=3)}
            val seq=selectionText(rows,rows[1].id).second
            val read=selectionFile(seq,rows.reversed())
            assertEquals(rows,read.rows)
            assertEquals(rows[1].id,read.reference)
            assertThrows(Exception::class.java){selectionFile(seq.replace("light_","wrong_"),rows)}
        }finally{root.deleteRecursively()}
    }

    @Test fun shiftedAndMoving(){
        fun frame(dx:Int,dy:Int):Frame{
            val pix=FloatArray(120*120){k->
                val x=k%120-dx;val y=k/120-dy
                if(x in 44..70 && y in 50..81)(x*y).toFloat() else 100f
            }
            return Frame(floatArrayOf(120f,120f,1f,0f)+pix)
        }
        val result=surfaceFit(frame(0,0),frame(6,-5))
        assertEquals(6.0,result.model.x,.1)
        assertEquals(-5.0,result.model.y,.1)
        val h=Fit(Registration(),0.0,20,doubleArrayOf(1.01,.1,4.0,.01,.99,5.0,.00003,.00004))
        val point=Star(80.0,14.0)
        assertEquals(0.0,(h.unmap(h.map(point))-point).len,1e-8)
        val delta=Star(5.0,-3.0)
        assertEquals(0.0,(h.map(Star(85.0,11.0))-h.shiftReference(delta).map(point)).len,1e-8)
        assertEquals(cometTime("2026-01-01T06:00:00Z"),cometTime("2026-01-01T06:00:00"))
    }
    @Test fun guidingHint(){
        val advisor=GuideAdvisor()
        var error=0.0
        for(i in 1..481){
            val pulse=if(i%3==0)-12 else 6
            error+=pulse+10*kotlin.math.sin(2*Math.PI*i/120)
            advisor.add(i*1000L,error,pulse)
        }
        assertEquals(120.0,advisor.estimate()!!.seconds,1.0)
        advisor.add(510000L,0.0,0)
        assertNull(advisor.estimate())
    }

    @Test fun flatsAndReference(){
        val flat=Step(1,"M",1.0,2.0,2.0,3,2,settings="frameType=FLAT;flatADU=24000;offset=21;gain=13;skyFlat=1")
        val pairs=flat.darkFlatPairs(listOf(1.2,1.4,1.2))
        assertEquals(2,pairs.size)
        assertEquals(2,pairs.first().total)
        assertEquals("DARKFLAT",pairs.last().recipe().kind)
        assertEquals("21",pairs.last().recipe()["offset"])
        assertEquals("",pairs.last().recipe()["skyFlat"])
        val headers=mapOf("CTYPE1" to "RA---TAN","CTYPE2" to "DEC--TAN","CRVAL1" to "10","CRVAL2" to "-0.25",
            "CRPIX1" to "50.5","CRPIX2" to "50.5","NAXIS1" to "100","NAXIS2" to "100")
        val origin=referenceCenter("sample",headers)
        assertEquals(10.0,origin.ra,1e-8)
        val shifted=referenceCenter("sample",headers+mapOf("CD1_1" to "0.01","CD2_2" to "0.01","CRPIX1" to "40.5"))
        assertEquals(.1,shifted.distance(origin),1e-5)
        val esl="<SchedulerList><Job><Name>Test</Name><FITS>/home/ref.fits</FITS><Sequence>a.esq</Sequence></Job></SchedulerList>"
        assertThrows(Exception::class.java){readSchedule(esl.byteInputStream())}
        assertEquals(10.0,readSchedule(esl.byteInputStream(),references=mapOf("ref.fits" to origin)).single().target.ra,0.0)
    }

    @Test fun timedPass(){
        val row=Step(1,"M",1.0,2.0,30.0,5,2,done=7,settings="cycles=3;gap=5;stopAt=2027-02-03T01:02:03Z")
        assertEquals(3,row.passPart().total)
        assertEquals(100000L,estimateMs(row.passPart(),0.0))
        assertEquals(30000L,row.slackMs(scheduleTime(row.recipe()["stopAt"])-305000L,0.0))
    }

    @Test fun photonIntegration(){
        val f=File.createTempFile("spectra",".csv")
        try {
            val header="nm,400,500,700\nR,0,0,1\nG,0,1,0\nB,1,0,1\nfilter,1,1,0.5\nwhite,1,1,1\n"
            val data=(0..5).joinToString(""){"$it,2,1,2,3\n"}
            f.writeText(header+data)
            val stars=readSpectra(f)
            assertEquals(24,stars.rows.size)
            assertArrayEquals(doubleArrayOf(3.0,2.0,25.0/11),stars.colors.first(),1e-10)
            for(bad in listOf("nm,400,400,700","nm,400,500,NaN","nm,400,700"))
                assertThrows(Exception::class.java){f.writeText(header.replace("nm,400,500,700",bad)+data);readSpectra(f)}
        }finally{f.delete()}
    }
}
