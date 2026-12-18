package sky.stratum

import java.io.*
import kotlin.math.*
import kotlinx.coroutines.*

// 1024-pixel luminance data, deliberately kept separate from the original.
fun previewPlane(f:Frame):Frame {
    val k=(max(f.w,f.h)+1023)/1024
    val w=f.w/k
    val h=f.h/k
    require(w>0 && h>0)
    val a=FloatArray(4+w*h)
    a[0]=w.toFloat();a[1]=h.toFloat();a[2]=(f.bin*k).toFloat();a[3]=f.data[3].coerceAtLeast(0f)
    for(y in 0 until h*k)for(x in 0 until w*k)
        a[4+(y/k)*w+x/k]+=f.data[4+y*f.w+x]/(k*k)
    return Frame(a)
}

fun Frame.like(f:Frame) = f.w==w && f.h==h && f.bin==bin
fun calibratePlane(f:Frame,dark:Frame?,bias:Frame?,flat:Frame?,defects:Boolean=false):Frame {
    listOfNotNull(dark,bias,flat).forEach { require(f.like(it)) { "Calibration size" } }
    if(dark==null && flat==null && bias==null)return f
    val a=f.data.copyOf()
    // A matched dark already includes the electronic bias.
    val black=dark?:bias
    val mid=(flat?.bg?:1.0)-(if(flat!=null)bias?.bg?:0.0 else 0.0)
    require(mid>0) { "Flat signal" }
    val limit=if(defects && dark!=null)dark.bg+max(1.0,8*dark.sigma) else Double.POSITIVE_INFINITY
    for(i in 4 until a.size) {
        if(dark!=null && dark.data[i]>limit) { a[i]=Float.NaN;continue }
        val gain=if(flat==null)1.0 else (flat.data[i]-(bias?.data?.get(i)?:0f))/mid
        a[i]=if(gain in .1..8.0) ((a[i]-(black?.data?.get(i)?:0f))/gain).toFloat() else Float.NaN
    }
    for(i in 4 until a.size) if(!a[i].isFinite()) {
        val x=(i-4)%f.w
        val neighbors=buildList<Double> {
            for(y in -1..1)for(dx in -1..1) {
                val j=i+y*f.w+dx
                if(x+dx in 0 until f.w && j in 4 until a.size && a[j].isFinite())add(a[j].toDouble())
            }
        }
        a[i]=if(neighbors.isEmpty())0f else neighbors.median().toFloat()
    }
    return Frame(a)
}

fun registration(a:List<Star>,b:List<Star>):Star {
    require(a.size>=4 && b.size>=4) { "★ < 4" }
    val votes=mutableMapOf<Pair<Int,Int>,MutableList<Star>>()
    for(p in a.take(32))for(q in b.take(48)) {
        val d=q-p
        if(abs(d.x)>80 || abs(d.y)>80)continue
        val key=(d.x/3).roundToInt() to (d.y/3).roundToInt()
        votes.getOrPut(key){ mutableListOf() }.add(d)
    }
    val mode=requireNotNull(votes.maxByOrNull { it.value.size }?.value) { "Δ > 80 px" }
    val seed=Star(mode.map { it.x }.median(),mode.map { it.y }.median())
    val matches=a.take(50).mapNotNull { p ->
        b.minByOrNull { ((it-p)-seed).len }?.let { it-p }?.takeIf { (it-seed).len<1.8 }
    }
    require(matches.size>=maxOf(4,minOf(15,min(a.size,b.size)/4))) { "Registration ?" }
    return Star(matches.map { it.x }.median(),matches.map { it.y }.median())
}

class Average(val align:Boolean) {
    var count=0
        private set
    private lateinit var base:Frame
    private lateinit var mean:FloatArray
    private lateinit var samples:IntArray
    suspend fun push(f:Frame) {
        require(!f.color)
        if(count==0) {
            base=f
            mean=f.data.copyOf()
            samples=IntArray(f.w*f.h){1}
        } else {
            require(base.like(f)) { "BIN / ROI" }
            val d=if(align)registration(base.stars,f.stars)else Star(0.0,0.0)
            val dx=floor(d.x).toInt();val dy=floor(d.y).toInt()
            val u=(d.x-dx).toFloat();val v=(d.y-dy).toFloat()
            val w=f.w
            val a=f.data
            for(y in 0 until f.h) {
                if(y%32==0)currentCoroutineContext().ensureActive()
                val py=y+dy
                if(py !in 0 until f.h || (v>0 && py==f.h-1))continue
                for(x in 0 until w) {
                    val px=x+dx
                    if(px !in 0 until w || (u>0 && px==w-1))continue
                    val i=4+py*w+px
                    val j=minOf(i+w,a.lastIndex)
                    val value=if(u==0f && v==0f)a[i] else {
                        val top=if(u==0f)a[i] else a[i]*(1-u)+a[i+1]*u
                        if(v==0f)top else top*(1-v)+(if(u==0f)a[j] else a[j]*(1-u)+a[j+1]*u)*v
                    }
                    val k=y*w+x
                    samples[k]++
                    mean[k+4]+=(value-mean[k+4])/samples[k]
                }
            }
        }
        count++
    }
    fun result():Frame {
        check(count>0)
        return Frame(mean.copyOf())
    }
}

fun enhance(f:Frame,background:Boolean,noise:Boolean):Frame {
    if(!background && !noise)return f
    val w=f.w;val h=f.h
    val a=f.data.copyOf()
    require(w>=8 && h>=8 && !f.color)
    if(background) {
        fun level(x:Int,y:Int):Double {
            val pixels=mutableListOf<Double>()
            for(dy in 0 until h/4 step 4) for(dx in 0 until w/4 step 4)
                pixels.add(f.data[4+(dy+y)*w+x+dx].toDouble())
            return pixels.median()
        }
        val tl=level(0,0);val tr=level(w*3/4,0);val bl=level(0,h*3/4);val br=level(w*3/4,h*3/4)
        for(y in 0 until h)for(x in 0 until w) {
            val u=(x.toDouble()/w-.125)/.75
            val v=(y.toDouble()/h-.125)/.75
            a[4+y*w+x]-=(((1-u)*tl+u*tr)*(1-v)+((1-u)*bl+u*br)*v-f.bg).toFloat()
        }
    }
    if(noise) {
        val orig=a.copyOf()
        for(y in 1 until h-1)for(x in 1 until w-1) {
            val i=4+y*w+x
            if(abs(orig[i]-f.bg)<3*f.sigma) {
                var sum=0f;var n=0
                for(j in -1..1)for(k in -1..1) {
                    val b=orig[i+j*w+k]
                    if(abs(orig[i]-b)<2.5*f.sigma) { sum+=b;n++ }
                }
                if(n>0)a[i]=sum/n
            }
        }
    }
    return Frame(a)
}

// Store a standard, single-plane floating point FITS. Export this derivative
// under a new name, without copying the original frame's WCS or EXIF.
fun writePlane(f:Frame,out:OutputStream) {
    require(!f.color)
    val stream=DataOutputStream(out.buffered(65536))
    val cards=listOf("SIMPLE  =                    T","BITPIX  =                  -32","NAXIS   =                    2",
        "NAXIS1  = "+f.w.toString().padStart(20),"NAXIS2  = "+f.h.toString().padStart(20),
        "HISTORY STRATUM preview luminance, reduced resolution","END")
    stream.write(cards.joinToString("") { it.padEnd(80) }.padEnd(2880).toByteArray(Charsets.US_ASCII))
    for(i in 4 until f.data.size)stream.writeFloat(f.data[i])
    stream.write(ByteArray((2880-(4*f.w*f.h)%2880)%2880))
    stream.flush()
}

class Masters(private val dir:File) {
    private fun path(kind:String):File {
        require(kind in listOf("DARK","FLAT","BIAS"))
        return File(dir,"master-$kind.dat")
    }
    fun time(kind:String)=path(kind).lastModified()
    fun save(kind:String,f:Frame) {
        val dst=path(kind)
        val tmp=File.createTempFile("master-", ".tmp",dir)
        try {
            DataOutputStream(tmp.outputStream().buffered()).use { stream ->
                f.data.forEach { stream.writeFloat(it) }
            }
            check(tmp.renameTo(dst))
        } finally { tmp.delete() }
    }
    fun read(kind:String):Frame {
        val src=path(kind)
        require(src.length() in 20..4194320)
        return DataInputStream(src.inputStream().buffered()).use { stream ->
            Frame(FloatArray((src.length()/4).toInt()) { stream.readFloat() })
        }
    }
}
