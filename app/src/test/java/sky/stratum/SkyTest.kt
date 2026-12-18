package sky.stratum
import java.io.File
import org.junit.Test
import org.junit.Assume

class SkyTest {
 @Test fun samples() {
    val dir=File(System.getenv("STRATUM_INDEX")?:"fixtures")
    val files=File(dir,"sky9").listFiles().orEmpty().sorted()
    Assume.assumeTrue(files.isNotEmpty() && File("native/host").exists())
    val indexes=dir.listFiles().orEmpty().filter{it.name.startsWith("index-41")}.sortedBy{ kotlin.math.abs(it.name.substring(6,10).toInt()-4111) }
    for(file in files){
        val f=Frame.load(file)
        val xy=f.stars.flatMap{listOf(it.x,it.y)}.toDoubleArray()
        var hit=false
        for(idx in indexes){
            val r=Native.blind(idx.path,xy,f.w,f.h,3)?:continue
            println("SKY "+file.name+" "+f.sensor+" "+f.stars.size+" "+idx.name+" "+r.take(9))
            hit=true
            break
        }
        if(!hit)println("MISS "+file.name+" "+f.stars.size)
    }
 }
}
