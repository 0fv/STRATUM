package sky.stratum

import java.io.*
import java.util.function.IntPredicate
import kotlinx.coroutines.*
import org.junit.Test
import org.junit.Assert.*
import kotlin.math.*

class FullStackTest {
    private fun fits(dir:File,w:Int,h:Int,c:Int,value:(Int,Int,Int)->Float):File {
        val f=File.createTempFile("rgb",".fits",dir)
        DataOutputStream(f.outputStream().buffered()).use { out ->
            val cards=mutableListOf("SIMPLE  =                    T","BITPIX  =                  -32","NAXIS   = "+(if(c==1)"2" else "3").padStart(20),
                "NAXIS1  = "+w.toString().padStart(20),"NAXIS2  = "+h.toString().padStart(20))
            if(c>1)cards.add("NAXIS3  = "+c.toString().padStart(20))
            cards.add("END")
            out.write(cards.joinToString("") { it.padEnd(80) }.padEnd(2880).toByteArray())
            for(b in 0 until c)for(y in 0 until h)for(x in 0 until w)out.writeFloat(value(b,x,y))
            out.write(ByteArray((2880-4*c*w*h%2880)%2880))
        }
        return f
    }
    @Test fun rigid() {
        val angle=17.5*rad
        val model=Registration(cos(angle),sin(angle),27.3,-150.75)
        val stars=List(48) { Star((it*873%1021).toDouble(),(it*97%771).toDouble()) }
        val r=rigidRegistration(stars,stars.map(model::map).drop(2).shuffled(kotlin.random.Random(7)))
        assertEquals(model.a,r.a,1e-8)
        assertEquals(model.b,r.b,1e-8)
        assertEquals(model.x,r.x,1e-8)
        assertEquals(model.y,r.y,1e-8)
    }
    @Test fun rgbTiles()=runBlocking {
        val dir=kotlin.io.path.createTempDirectory().toFile()
        try {
            val w=1051;val h=211
            val first=fits(dir,w,h,3) { k,x,y->(x+y*2+k*1000).toFloat() }
            val second=fits(dir,w,h,3) { k,x,y->(x+y*2+k*1000+4).toFloat() }
            val avg=FullStack(dir)
            val out=File(dir,"rgb.fits")
            val shape=avg.integrate(2,"DARK",emptySet(),out,{ listOf(first,second)[it] to false }) { _,_-> }
            assertArrayEquals(intArrayOf(w,h,3),shape)
            val loaded=Frame.load(out)
            assertTrue(loaded.color)
            for(y in listOf(0,95,96,192,h-1))for(x in listOf(0,511,512,1024,w-1))for(k in 0..2) {
                assertEquals((x+y*2+k*1000+2).toFloat(),loaded.data[4+w*h+3*(y*w+x)+k],.001f)
            }
            val dark=fits(dir,w,h,3) { _,_,_->1f }
            check(dark.renameTo(avg.master("DARK")))
            val light=File(dir,"light.fits")
            avg.integrate(1,"LIGHT",setOf("DARK"),light,{ first to false }) { _,_-> }
            assertEquals(999f,Frame.load(light).data[5+w*h],0f)
            assertFalse(dir.listFiles()!!.any { it.extension=="tmp" || it.extension=="part" })
        } finally { dir.deleteRecursively() }
        Unit
    }
    @Test fun rotationAndAbort() {
        val dir=kotlin.io.path.createTempDirectory().toFile()
        try {
            val f=fits(dir,621,621,1) { _,x,y->(y*1000+x).toFloat() }
            val out=File(dir,"test.fits")
            val names=arrayOf(f.path,File(dir,"mean").path,out.path,"","","")
            val model=Registration(0.0,1.0,620.0,0.0)
            assertNotNull(Native.integrate(names,false,IntArray(3),0,1,model.native(1.0)) { true })
            val data=Frame.load(out)
            for(y in 0 until 621 step 3)for(x in 0 until 621 step 7)assertEquals((x*1000+620-y).toFloat(),data.data[4+y*621+x],0f)
            names[2]=File(dir,"cancel.fits").path
            assertNull(Native.integrate(names,false,IntArray(3),0,1,model.native(1.0)) { false })
        } finally { dir.deleteRecursively() }
    }
    @Test fun realInputs()=runBlocking {
        val dir=kotlin.io.path.createTempDirectory().toFile()
        val folder=File(System.getenv("STRATUM_INDEX")?:"fixtures","sky9")
        org.junit.Assume.assumeTrue(folder.isDirectory)
        try {
            val avg=FullStack(dir)
            val inputs=listOf(File("fixtures/M31.fits"),File(folder,"DSC06478.ARW"),File(folder,"Light0005.fits"))
            for((i,f) in inputs.withIndex()) {
                val out=File(dir,"$i.fits")
                val size=avg.integrate(2,"LIGHT",emptySet(),out,{ f to false }) { _,_-> }
                val original=Frame.load(f)
                val restored=Frame.load(out)
                assertTrue(abs(original.w*original.bin-size[0])<original.bin)
                assertTrue(abs(original.h*original.bin-size[1])<original.bin)
                assertEquals(original.color,restored.color)
                assertTrue(restored.stars.size>=8)
                println("FULL "+f.name+" "+size.toList()+" stars="+restored.stars.size)
            }
        } finally { dir.deleteRecursively() }
        Unit
    }
}
