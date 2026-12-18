package sky.stratum

import org.junit.Assert.*
import org.junit.Test
import java.io.*
import kotlinx.coroutines.runBlocking
class StackTest {
    fun sample(value:Float,w:Int=32)=Frame(FloatArray(w*w+4) {
        when(it){0,1->w.toFloat();2->1f;3->0f;else->value}
    })
    @Test fun matchedMasters() {
        val raw=sample(120f)
        val out=calibratePlane(raw,sample(20f),sample(5f),sample(90f))
        assertEquals(100f,out.data[4],0f)
        assertEquals(120f,raw.data[4],0f)
        assertTrue(runCatching { calibratePlane(raw,null,null,sample(0f)) }.isFailure)
        assertTrue(runCatching { calibratePlane(raw,sample(3f,30),null,null) }.isFailure)
        val dir=kotlin.io.path.createTempDirectory().toFile()
        val lib=Masters(dir)
        lib.save("DARK",raw)
        assertArrayEquals(raw.data,lib.read("DARK").data,0f)
        lib.save("DARK",out)
        assertEquals(100.0,lib.read("DARK").bg,0.0)
        dir.deleteRecursively()
    }
    @Test fun registerAndWrite()=runBlocking {
        val raw=Frame.load(File("fixtures/M31.fits"))
        val f=previewPlane(raw)
        val b=f.data.copyOf()
        for(i in 4 until f.data.size-3)b[i+3]=f.data[i]
        val translated=Frame(b)
        val s=registration(f.stars,translated.stars)
        assertEquals(3.0,s.x,.02)
        assertEquals(0.0,s.y,.02)
        val a=Average(true)
        a.push(f);a.push(translated)
        val r=a.result()
        assertEquals(2,a.count)
        assertEquals(f.stars.first().x,r.stars.first().x,.1)
        val file=File.createTempFile("stack-test-",".fits")
        file.outputStream().use { writePlane(r,it) }
        assertEquals(0L,file.length()%2880L)
        val check=Frame.load(file)
        assertArrayEquals(r.data.copyOfRange(4,r.data.size),check.data.copyOfRange(4,check.data.size),0f)
        file.delete()
        Unit
    }
    @Test fun masterAverageAndDenoise()=runBlocking {
        val a=Average(false)
        a.push(sample(100f));a.push(sample(90f))
        assertEquals(95.0,a.result().bg,0.0)
        assertEquals(95.0,enhance(a.result(),true,true).bg,0.0)
        assertTrue(runCatching { registration(emptyList(),emptyList()) }.isFailure)
    }
}
