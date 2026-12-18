package sky.stratum

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class CameraTest {
    @Test fun fragmentedPreview() {
        val f=kotlin.io.path.createTempFile().toFile()
        try {
            val prefix=byteArrayOf(-1,-40,3,-1,-39,-1,-40)
            val payload=byteArrayOf(-1,-32)+ByteArray(13000)+byteArrayOf(-1,-39)
            f.writeBytes(prefix+payload)
            val x=PreviewExtractor()
            assertFalse(x.accept(f,prefix,prefix.size,{}, {fail()}))
            var jpeg=ByteArray(0)
            assertTrue(x.accept(f,payload,payload.size,{}, {jpeg=it}))
            assertArrayEquals(byteArrayOf(-1,-40)+payload,jpeg)
        }finally{f.delete()}
    }
    @Test fun routing(){
        val t=Prop("camera","CCD_TRANSFER_FORMAT","Switch","Ok",mapOf("FORMAT_NATIVE" to "Off","FORMAT_FITS" to "On"),true)
        val c=t.copy(name="CCD_CAPTURE_FORMAT",fields=mapOf("FORMAT_RAW" to "On"))
        assertTrue(CameraCapabilities("Sony",c,t).preferRaw("AUTO"))
        assertFalse(CameraCapabilities("QHY",c,t).preferRaw("AUTO"))
        assertFalse(CameraCapabilities("Sony",c,t.copy(writable=false)).preferRaw("AUTO"))
        assertFalse(CameraCapabilities("Canon EOS",c,t).preferRaw("FITS"))
    }
    @Test fun originalBytesSurviveUnknownModels(){
        val dir=kotlin.io.path.createTempDirectory().toFile()
        val bytes=kotlin.random.Random(9).nextBytes(144117)
        val payload=Base64.getEncoder().encodeToString(bytes)
        for(ext in rawTypes-"raf"){
            var count=0
            Indi(dir,{}, {_,_,f->
                assertTrue(f.isRaw())
                assertEquals(ext,f.extension)
                assertArrayEquals(bytes,f.readBytes())
                f.delete()
                count++
            }).use{it.parse("""<setBLOBVector name="CCD1" device="camera"><oneBLOB name="CCD1" format=".${ext.uppercase()}" size="${bytes.size}">$payload</oneBLOB></setBLOBVector></indi>""".byteInputStream(),true)}
            assertEquals(1,count)
        }
        dir.delete()
    }
}
