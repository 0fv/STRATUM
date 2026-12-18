package sky.stratum

import java.io.File
import org.junit.*
import kotlin.math.*

class WideTest {
    @Test fun centralLinearField(){
        val dir=File(System.getenv("STRATUM_INDEX")?:"fixtures")
        val refs=mapOf("0126.NEF" to (278.287713 to -15.637906), "DSCF3722.raf" to (274.375082 to -7.128393))
        val idx=File(dir,"index-4116.fits")
        val files=File(dir,"wide").listFiles().orEmpty().filter{it.name in refs}
        Assume.assumeTrue(files.isNotEmpty() && idx.exists() && File("native/host").exists())
        for(file in files){
            val f=Frame.load(file).centralField()!!
            val xy=StarAnalyzer.isolated(f).flatMap{listOf(it.x,it.y)}.toDoubleArray()
            val hit=requireNotNull(Native.blind(idx.path,xy,f.w,f.h,-2))
            val (ra,dec)=refs.getValue(file.name)
            println("CENTER ${file.name} ${hit.take(9)}")
            Assert.assertTrue(hypot((hit[0]-ra)*cos(dec*rad),hit[1]-dec)<.05)
        }
    }
}
