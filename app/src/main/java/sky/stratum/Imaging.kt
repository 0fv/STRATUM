package sky.stratum

import java.io.File
import java.io.RandomAccessFile

enum class CaptureFormat { AUTO, FITS, RAW }

val rawTypes=setOf("cr2","cr3","nef","nrw","arw","raf","rw2","orf","pef","dng")
fun File.isRaw()=extension.lowercase() in rawTypes
fun String.rawSuffix()=lowercase().removeSuffix(".z").removePrefix(".").takeIf { it in rawTypes }
fun File.mime()=when(extension.lowercase()) {
    "raf"->"image/x-fuji-raf"
    "dng"->"image/x-adobe-dng"
    in rawTypes->"application/octet-stream"
    else->"application/fits"
}

data class CameraCapabilities(val name:String,val capture:Prop?,val transfer:Prop?) {
    val single=capture?.rawOnly()
    val native=transfer?.let { "FORMAT_NATIVE" in it.fields && (it.writable || it.on("FORMAT_NATIVE")) }==true
    fun preferRaw(mode:String):Boolean {
        if(mode==CaptureFormat.FITS.name)return false
        if(mode==CaptureFormat.RAW.name)return true
        return native && single!=null && Regex("(?i)canon|nikon|sony|fuji|lumix|panasonic|olympus|om system|pentax|eos").containsMatchIn(name)
    }
}

// Bound the prefix scan and JPEG allocation. A missed thumbnail falls back to RAW.
class PreviewExtractor {
    private var prev=-1
    private var last=-1
    private var start=-1L
    private var cursor=0L
    private var attempts=0
    fun accept(file:File,b:ByteArray,n:Int,flush:()->Unit,emit:(ByteArray)->Unit):Boolean {
        if(cursor>=16L*1024*1024 || attempts>=8)return true
        for(i in 0 until n){
            val v=b[i].toInt() and 255
            if(prev==255 && last==216 && v==255 && start<0)start=cursor-2
            if(last==255 && v==217 && start>=0){
                val size=cursor-start+1
                val pos=start
                start=-1
                if(size in 12000L..12582912L){
                    flush()
                    val jpeg=ByteArray(size.toInt())
                    RandomAccessFile(file,"r").use { it.seek(pos);it.readFully(jpeg) }
                    attempts++
                    if(runCatching { emit(jpeg);true }.getOrDefault(false))return true
                }
            }
            prev=last
            last=v
            cursor++
        }
        return false
    }
}

interface ImageDecoder { fun decode(file:File,fine:Boolean=false):FloatArray? }
object FitsDecoder:ImageDecoder {
    override fun decode(file:File,fine:Boolean)=Native.read(file.path)
}
object RawDecoder:ImageDecoder {
    private val lock=Any()
    override fun decode(file:File,fine:Boolean)=synchronized(lock) {
        Native.raw(file.path,(Runtime.getRuntime().maxMemory()/1048576L).coerceIn(96,384).toInt(),fine)
    }
}

// Retry on uneven sky backgrounds. Estimate a robust floor per tile,
// reject extended structures and limit bright clusters to keep field coverage.
object StarAnalyzer {
    fun isolated(f:Frame):List<Star>{
        val stars=mutableListOf<Star>()
        val tmp=FloatArray(256)
        for(y in 7 until f.h-7 step 96) for(x in 7 until f.w-7 step 96){
            val right=minOf(f.w-7,x+96)
            val bottom=minOf(f.h-7,y+96)
            var n=0
            for(j in y until bottom step 6)for(i in x until right step 6)tmp[n++]=f.data[4+j*f.w+i]
            if(n<16)continue
            tmp.sort(0,n)
            val bg=tmp[n/2]
            val noise=maxOf(1e-6f,(tmp[n*84/100]-tmp[n*16/100])*.5f)
            val local=mutableListOf<Star>()
            for(j in y until bottom)for(i in x until right){
                val k=4+j*f.w+i
                val peak=f.data[k]
                if(peak<bg+5*noise || peak<=f.data[k-1] || peak<f.data[k+1] ||
                    peak<=f.data[k-f.w] || peak<f.data[k+f.w])continue
                var flux=0.0;var dx=0.0;var dy=0.0;var rim=0.0
                for(a in -3..3)for(b in -3..3){
                    val v=maxOf(0.0,(f.data[k+a+b*f.w]-bg-noise).toDouble())
                    flux+=v;dx+=a*v;dy+=b*v
                    if(a*a+b*b>=9)rim+=v
                }
                if(flux<1.4*(peak-bg) || rim>.45*flux || kotlin.math.hypot(dx,dy)>flux)continue
                local.add(Star(i+dx/flux,j+dy/flux,flux))
            }
            stars.addAll(local.sortedByDescending{it.flux}.take(4))
        }
        return stars.sortedByDescending{it.flux}.take(100)
    }
}

// For a strongly distorted wide-angle lens, fit the central field where TAN
// remains accurate. Keep the optical centre and pixel scale of the analysis frame.
internal fun Frame.centralField(fraction:Double=.25):Frame? {
    val side=(minOf(w,h)*fraction).toInt().and(-2)
    if(side<160)return null
    val x=(w-side+1)/2
    val y=(h-side+1)/2
    val cropped=FloatArray(4+side*side)
    cropped[0]=side.toFloat()
    cropped[1]=side.toFloat()
    cropped[2]=bin.toFloat()
    for(row in 0 until side){
        val from=4+(y+row)*w+x
        data.copyInto(cropped,4+row*side,from,from+side)
    }
    return Frame(cropped)
}
