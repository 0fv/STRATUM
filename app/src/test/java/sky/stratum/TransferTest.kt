package sky.stratum

import java.io.*
import java.util.Base64
import java.util.zip.DeflaterOutputStream
import org.junit.Test
import org.junit.Assert.*

class TransferTest {
    @Test fun fragmentedBase64() = fragments(false)
    @Test fun directBase64() {
        org.junit.Assume.assumeTrue(File("native/host").exists())
        fragments(true)
    }
    @Test fun riceAndPlainMatch() {
        val plain = File("native/host/control.fits")
        val rice = File("native/host/compressed.fits.fz")
        org.junit.Assume.assumeTrue(plain.exists() && rice.exists())
        val a = Frame.load(plain)
        val b = Frame.load(rice)
        assertEquals(1365,a.w)
        assertEquals(1003,a.h)
        assertArrayEquals(a.data,b.data,0f)
        assertEquals(a.stars,b.stars)
    }

    @Test fun directRejectsCorruption() {
        org.junit.Assume.assumeTrue(File("native/host").exists())
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val client = Indi(dir, {}, { _,_,_ -> fail("invalid payload accepted") })
        for (bad in listOf("A", "AA==QQ", "ABCD@E", "Q===", "ABCD&", "ABCD=")) {
            val xml = """<setBLOBVector name="CCD1" device="sim"><oneBLOB name="CCD1" format=".fits" size="4">$bad</oneBLOB></setBLOBVector></indi>"""
            assertTrue(runCatching { client.parse(xml.byteInputStream(),true) }.isFailure)
            assertTrue(dir.list()!!.isEmpty())
        }
        dir.delete()
    }

    private fun fragments(fast: Boolean) {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        for (n in listOf(49151,49152,49153,1000003)) for (z in listOf(false,true)) {
            val src = kotlin.random.Random(n).nextBytes(n)
            val payload = if (z) ByteArrayOutputStream().also {
                DeflaterOutputStream(it).use { out -> out.write(src) }
            }.toByteArray() else src
            val encoded = Base64.getMimeEncoder(76, "\r\n".toByteArray()).encodeToString(payload)
            val format = if(z) ".fits.z" else ".fits"
            val xml = """<setBLOBVector name="CCD1" device="sim"><oneBLOB name="CCD1" format="$format" size="$n">$encoded</oneBLOB></setBLOBVector></indi>"""
            var done=false
            val c=Indi(dir,{},{_,_,f->
                assertArrayEquals(src,f.readBytes())
                done=true
                f.delete()
            })
            c.parse(object:FilterInputStream(xml.byteInputStream()){
                override fun read(b:ByteArray,off:Int,len:Int)=super.read(b,off,minOf(len,197))
            }, fast)
            assertTrue(done)
            assertTrue(dir.list()!!.isEmpty())
        }
        dir.delete()
    }
}
