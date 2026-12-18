package sky.stratum
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Xp325Test{
    @Test fun offlineLibraryAndXp(){
        val data=responseGrid(File("app/src/main/assets/spcc.bin").inputStream())
        check(data.size==409)
        val weights=ResponseWeights(data){mapOf("xpWB_REF" to "Average Spiral Galaxy","xpOSC_SENSOR" to "Sony IMX571")[it].orEmpty()}
        val white=data.first{it.type=="WB_REF"&&it.name=="Average Spiral Galaxy"}
        check(weights.rgb(white.values).all{kotlin.math.abs(it-1.0)<1e-8})
        val buf=ByteBuffer.allocate(128+4+7*701).order(ByteOrder.LITTLE_ENDIAN)
        buf.position(48)
        buf.put(3).put(1).put(2).put(1).put(1)
        buf.position(128);buf.putInt(7)
        for(i in 0..6){
            buf.putInt(((if(i==6)90.0 else 10.0+i*.01)*Int.MAX_VALUE/360).toInt())
            buf.putInt(0).putShort(0).putShort(0).putShort(9000).put(3)
            repeat(343){buf.putShort(0x3c00)}
        }
        val field=XpField(Target("ref",10.0,0.0),1.0,weights)
        field.read(buf.array().inputStream()){}
        field.read(buf.array().inputStream()){}
        check(field.result().colors.size==6)
        check(field.result().rows.size==24)
        check(runCatching{field.read(buf.array().copyOf(200).inputStream()){}}.isFailure)
    }
}
