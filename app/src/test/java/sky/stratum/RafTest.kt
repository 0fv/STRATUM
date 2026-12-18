package sky.stratum

import java.util.Base64
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class RafTest {
    @Test fun selectOnlyRaw() {
        val p = Prop("x","CCD_CAPTURE_FORMAT","Switch","Ok",mapOf("FORMAT_1" to "On", "FORMAT_2" to "Off"), true)
        assertNull(p.rawOnly())
        assertNull(p.copy(labels=mapOf("FORMAT_1" to "RAW + JPEG","FORMAT_2" to "Fine RAW")).rawOnly())
        assertEquals("FORMAT_2",p.copy(labels=mapOf("FORMAT_2" to "RAW (Lossless Compressed)")).rawOnly())
    }

    @Test fun rejectTruncatedAndBadSignature() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val bytes=ByteBuffer.allocate(136).apply {
            put("FUJIFILMCCD-RAW ".toByteArray())
            position(28)
            put("X-T3".toByteArray())
            putInt(84,108); putInt(88,4); putInt(100,120); putInt(104,16)
        }.array()
        fun receive(data:ByteArray,size:Int) {
            val client=Indi(dir,{}, { _,_,file -> file.delete() })
            val payload=Base64.getEncoder().encodeToString(data)
            client.parse("""<setBLOBVector device="x" name="CCD1"><oneBLOB name="CCD1" size="$size" format=".RAF">$payload</oneBLOB></setBLOBVector></indi>""".byteInputStream(),true)
        }
        receive(bytes,136)
        assertTrue(runCatching { receive(bytes.copyOf(130),130) }.isFailure)
        assertTrue(runCatching { receive(bytes,137) }.isFailure)
        bytes[31]=52
        receive(bytes,136)
        bytes[0]=0
        assertTrue(runCatching { receive(bytes,136) }.isFailure)
        assertTrue(dir.list()!!.isEmpty())
        dir.delete()
    }

    @Test fun colorAndNight() {
        val frame=Frame(floatArrayOf(2f,1f,4f,0f,100f,0f,180f,90f,20f,0f,0f,0f))
        val pixel=IntArray(1)
        ToneMap(frame,false,1f).fill(frame.data,4,pixel,1)
        assertTrue((pixel[0] and 255)<(pixel[0] shr 8 and 255))
        ToneMap(frame,true,1f).fill(frame.data,4,pixel,1)
        assertEquals(0,pixel[0] and 65535)
    }
}
