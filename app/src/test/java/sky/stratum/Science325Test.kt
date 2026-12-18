package sky.stratum

import java.io.File
import java.nio.file.Files
import org.junit.*
import org.junit.Assert.*

class Science325Test {
    private val dir=Files.createTempDirectory("siril325").toFile()
    private fun file(name:String)=File(dir,"$name.fits")
    @After fun close(){dir.deleteRecursively()}

    @Test fun sixScripts(){
        val scripts=listOf("scripts","extra-scripts").flatMap{File("fixtures/$it").listFiles()!!.filter{f->f.extension=="ssf"}}
        assertEquals(6,scripts.size)
        val recipes=scripts.map{parseProcessingScript(it.readText())}
        assertEquals(setOf("Ha","Ha + OIII","RGB",""),recipes.map{it.channels}.toSet())
        assertTrue(recipes.single{it.mosaic}.drizzleFlat.isNotEmpty())
        val r="register light\nstack r_light rej 3 3"
        parseProcessingScript("requires 1.4.5 1.4.6\n$r")
        for(bad in listOf("requires 1.4.6","requires 1.99.0","requires 1.2.0 1.4.5"))assertThrows(Exception::class.java){parseProcessingScript("$bad\n$r")}
        val flat=parseProcessingScript(r.replace("register light","register light -drizzle -flat=f"))
        assertTrue(3 in flat.masters)
        assertThrows(Exception::class.java){parseProcessingScript("calibrate light -flat=x\nregister pp_light -drizzle -flat=z\nstack r_pp_light med")}
    }

    @Test fun seqRoundtrip(){
        val h=listOf(1.0,0.0,3.0,0.0,1.0,5.0,0.0,0.0,1.0)
        val m=seqMatrix(h,100)
        assertEquals(-3.0,m[2],1e-9);assertEquals(5.0,m[5],1e-9)
        assertArrayEquals(h.toDoubleArray(),seqMatrix(m,100).toDoubleArray(),1e-10)
        val frames=(1..2).map{Shot(Photo("s_$it.fits",0,1),listOf("96","80","1"),0,1.0,1.0,1.0,1.0,1.0,1.0,emptyList(),emptyList())}
        val s=selectionText(frames,frames.first().id).second+"R0 1 1 1 1 1 9 H 1 0 0 0 1 0 0 0 1\nR0 1 1 1 1 1 9 H "+h.joinToString(" ")
        val selected=selectionFile(s,frames)
        val restored=selectionFile(selectionText(selected.rows,selected.reference).second,frames)
        assertEquals(-3.0,restored.rows.last().fit!!.map(Star(0.0,0.0)).x,1e-10)
        assertThrows(Exception::class.java){selectionFile(s.replace("1 0 3.0","1 0 0").substringBeforeLast(" H ")+ " H 0 0 0 0 0 0 0 0 0",frames)}
    }

    @Test fun bayerAndPixelMath(){
        val src=file("bayer")
        writeScience(src,96,80,1,emptyMap()){_,y,v->for(i in v.indices)v[i]=if(i%2==0&&y%2==0)500f else 100f}
        for(ch in listOf("H","O")){
            val opts=doubleArrayOf(0.0,2.0,3.0,3.0,30.0,2.0,0.0,1.0,0.0,0.0,0.0,1.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0)
            assertNotNull(Native.reduce(arrayOf(file(ch).path,"","","",ch+":0112",src.path),opts){true})
            ScienceFits(file(ch)).use{
                assertEquals(1,it.planes)
                assertEquals(if(ch=="H")500f else 100f,it.row(40)[40],1e-4f)
            }
        }
        matchOxygen(file("H"),file("O"),file("match")){}
        val programs=statPrograms("median(\$T)+round(tan(pi/4))+mod(8,3)+stddev(R)+mad(G)",listOf(file("O").path)){}
        val options=LinearSettings(tool=3).options(1.0)+programs
        assertNotNull(Native.process(arrayOf(file("math").path,file("O").path),options){true})
        ScienceFits(file("math")).use{assertEquals(103f,it.row(30)[10],1e-5f)}
    }

    @Test fun mosaicAndDistortion(){
        val meta=mapOf("CRPIX1" to "48","CRPIX2" to "40","CTYPE1" to "RA---TAN","CTYPE2" to "DEC--TAN",
            "CRVAL1" to "359.99","CRVAL2" to "22","CDELT1" to "-0.01","CDELT2" to "0.01")
        writeScience(file("a"),96,80,1,meta){_,_,v->v.fill(100f)}
        writeScience(file("b"),96,80,1,meta+("CRPIX1" to "0")){_,_,v->v.fill(200f)}
        makeMosaic(listOf(file("a"),file("b")),file("out"),20){}
        ScienceFits(file("out")).use{
            assertEquals(144,it.w)
            assertEquals(100f,it.row(30)[20],1e-4f)
            assertEquals(150f,it.row(30)[72],1e-4f)
            assertEquals(200f,it.row(30)[123],1e-4f)
        }
        val a=ScienceFits(file("a")).use{it.header}
        val b=a+mapOf("CTYPE1" to "RA---TAN-SIP","CTYPE2" to "DEC--TAN-SIP","A_ORDER" to "2","B_ORDER" to "2","A_2_0" to "0.001")
        val p=DoubleArray(2)
        check(TangentTile(b).projection(TangentTile(a))(67.0,37.0,p))
        assertEquals(67.4,p[0],1e-6)
        check(TangentTile(a).projection(TangentTile(b))(p[0],p[1],p))
        assertEquals(67.0,p[0],1e-5)
    }

    @Test fun fluxRatioAndTime(){
        writeScience(file("lc"),96,80,1,mapOf("DATE-OBS" to "2025-01-01T00:00:00")){_,y,v->
            v.fill(100f);if(y==30){v[20]+=200f;v[60]+=100f}
        }
        val p=curvePoint(file("lc"),listOf(Star(20.0,30.0),Star(60.0,30.0)),4,0,2.0)
        assertEquals(-.752575,p.delta,.000001)
        assertTrue("00:00:01Z" in LightCurve(listOf(p),emptyList(),4).csv())
    }
}
