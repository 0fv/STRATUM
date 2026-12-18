package sky.stratum

import java.io.*
import java.nio.ByteBuffer
import kotlin.math.*

// Uncompressed primary HDU. Retain a small row cache, never a full camera image.
internal class ScienceFits(file:File):Closeable {
    val header=file.inputStream().use(::fitsHeader)
    val w=header.getValue("NAXIS1").toInt()
    val h=header.getValue("NAXIS2").toInt()
    val planes=header["NAXIS3"]?.toInt()?:1
    private val bits=header.getValue("BITPIX").toInt()
    private val bytes=abs(bits)/8
    private fun scalar(s:String,default:Double)=header[s]?.replace('D','E')?.toDouble()?:default
    private val zero=scalar("BZERO",0.0)
    private val scale=scalar("BSCALE",1.0)
    private val blank=header["BLANK"]?.toDoubleOrNull()
    private val start:Long
    private val source:RandomAccessFile
    private val rows=LinkedHashMap<Int,FloatArray>(8,.75f,true)
    private val buffer:ByteBuffer
    init{
        require(header["SIMPLE"]=="T" && header["NAXIS"] in listOf("2","3") && w in 1..65536 && h in 1..65536 &&
            w.toLong()*h<=256000000 && planes in listOf(1,3) && bits in listOf(8,16,32,-32,-64)){"FITS · primary HDU"}
        start=DataInputStream(file.inputStream().buffered()).use{stream->
            val card=ByteArray(80)
            val end=(1..1440).first{stream.readFully(card);String(card,0,8,Charsets.US_ASCII).trim()=="END"}
            (end+35)/36*2880L
        }
        require(file.length()>=start+w.toLong()*h*bytes*planes){"FITS · truncated"}
        buffer=ByteBuffer.allocate(w*bytes)
        source=RandomAccessFile(file,"r")
    }
    fun row(y:Int,k:Int=0):FloatArray{
        require(k in 0 until planes&&y in 0 until h)
        val id=k*h+y
        rows[id]?.let{return it}
        source.seek(start+id.toLong()*w*bytes)
        source.readFully(buffer.array());buffer.rewind()
        val a=if(rows.size>=8)rows.remove(rows.keys.first())!! else FloatArray(w)
        for(x in a.indices){
            val value=when(bits){
                8->(buffer.get().toInt() and 255).toDouble()
                16->buffer.short.toDouble()
                32->buffer.int.toDouble()
                -32->buffer.float.toDouble()
                else->buffer.double
            }
            a[x]=if(bits>0&&value==blank)Float.NaN else (value*scale+zero).toFloat()
        }
        rows[id]=a
        return a
    }
    override fun close()=source.close()
    fun tags()=header.filterKeys{it in listOf("OBJECT","FILTER","INSTRUME","IMAGETYP","EXPTIME","NCOMBINE","DATE-OBS") }
}

internal fun writeScience(file:File,w:Int,h:Int,planes:Int,tags:Map<String,String>,row:(Int,Int,FloatArray)->Unit){
    require(w in 1..65536&&h in 1..65536&&planes in listOf(1,3)&&w.toLong()*h<=256000000)
    val parent=file.absoluteFile.parentFile!!
    require(parent.usableSpace>4L*w*h*planes+8388608){"FITS · space"}
    val tmp=File.createTempFile("science-",".part",parent)
    try{
        DataOutputStream(tmp.outputStream().buffered(262144)).use{out->
            val cards=buildString{
                fun card(key:String,v:String){
                    val s=if(v.toDoubleOrNull()!=null||key=="SIMPLE")v.padStart(20) else "'"+v.replace("'","''").take(64)+"'"
                    append((key.padEnd(8)+"= "+s).padEnd(80))
                }
                card("SIMPLE","T");card("BITPIX","-32");card("NAXIS",if(planes==1)"2" else "3")
                card("NAXIS1","$w");card("NAXIS2","$h")
                if(planes==3)card("NAXIS3","3")
                tags.forEach{(k,v)->card(k,v)}
                append("END".padEnd(80))
            }
            out.write(cards.padEnd((cards.length+2879)/2880*2880).toByteArray(Charsets.US_ASCII))
            val line=FloatArray(w)
            val buf=ByteBuffer.allocate(w*4)
            for(k in 0 until planes)for(y in 0 until h){
                row(k,y,line)
                buf.asFloatBuffer().put(line)
                out.write(buf.array())
            }
            out.write(ByteArray(((2880-4L*w*h*planes%2880)%2880).toInt()))
        }
        check(!file.exists()&&tmp.renameTo(file))
    }finally{tmp.delete()}
}

private data class Distribution(val median:Double,val mad:Double,val mean:Double,val std:Double)
private fun ScienceFits.distribution(k:Int,tick:()->Unit):Distribution{
    val step=ceil(sqrt(w.toDouble()*h/1000000)).toInt().coerceAtLeast(1)
    val values=DoubleArray(((w+step-1)/step)*((h+step-1)/step))
    var n=0;var mean=0.0;var ss=0.0
    for(y in 0 until h step step){
        tick()
        val a=row(y,k)
        for(i in a.indices step step){
            val v=a[i].toDouble()
            if(!v.isFinite())continue
            values[n++]=v
            val d=v-mean;mean+=d/n;ss+=d*(v-mean)
        }
    }
    require(n>0){"FITS · NaN"}
    fun median():Double{
        values.sort(0,n)
        return (values[(n-1)/2]+values[n/2])*.5
    }
    val m=median()
    for(i in 0 until n)values[i]=abs(values[i]-m)
    return Distribution(m,median(),mean,sqrt(ss/n))
}

internal fun matchOxygen(ha:File,raw:File,out:File,tick:()->Unit){
    val a=ScienceFits(ha).use{it.distribution(0,tick)}
    ScienceFits(raw).use{src->
        val b=src.distribution(0,tick)
        val gain=if(a.mad>0&&b.mad>0)a.mad/b.mad else 1.0
        writeScience(out,src.w,src.h,1,src.tags()+("MADGAIN" to gain.toString())){_,y,v->
            tick();val row=src.row(y)
            for(x in v.indices)v[x]=((row[x]-b.median)*gain+a.median).toFloat()
        }
    }
}

internal fun statPrograms(formula:String,paths:List<String>,tick:()->Unit):DoubleArray{
    val pattern=Regex("""(?i)\b(mad|median|mean|stddev)\(\s*(\${'$'}T|[RGBXYZ])\s*\)""")
    if(!pattern.containsMatchIn(formula))return pixelPrograms(formula)
    val cache=mutableMapOf<Pair<Int,Int>,Distribution>()
    val parts=formula.split(';')
    require(parts.size in listOf(1,3)&&parts.all{it.length<=512})
    return List(3){k->
        val expanded=pattern.replace(parts[k%parts.size]){m->
            val arg=m.groupValues[2].uppercase()
            val index="XYZ".indexOf(arg)+1
            val band="RGB".indexOf(arg).let{if(it<0)k else it}
            val d=cache.getOrPut(index to band){
                ScienceFits(File(paths[index])).use{it.distribution(if(it.planes==1)0 else band,tick)}
            }
            val v=when(m.groupValues[1].lowercase()){
                "mad"->d.mad;"mean"->d.mean;"median"->d.median;else->d.std
            }
            "($v)"
        }
        PixelFormula(expanded).compile()
    }.flatten().toDoubleArray()
}

// Largest common all-valid rectangle by a running histogram of valid columns.
internal fun trimOverlap(file:File,fits:List<Fit>,tick:()->Unit){
    val temp=File(file.path+".crop")
    try{
        ScienceFits(file).use{src->
            val w=src.w;val h=src.h
            val heights=IntArray(w+1)
            val stack=IntArray(w+1)
            var left=0;var top=0;var width=0;var height=0
            val ms=fits.map{it.matrix().toDoubleArray()}
            for(y in 0 until h){
                tick();var size=0
                for(x in 0..w){
                    if(x<w)heights[x]=if(ms.all{m->
                        val d=m[6]*x+m[7]*y+1
                        val u=(m[0]*x+m[1]*y+m[2])/d;val v=(m[3]*x+m[4]*y+m[5])/d
                        u>=0&&u<=w-1&&v>=0&&v<=h-1
                    })heights[x]+1 else 0
                    while(size>0&&heights[stack[size-1]]>heights[x]){
                        val n=heights[stack[--size]]
                        val start=if(size==0)0 else stack[size-1]+1
                        if(n*(x-start)>width*height){left=start;top=y-n+1;width=x-start;height=n}
                    }
                    stack[size++]=x
                }
            }
            require(width>0&&height>0){"RGB · overlap"}
            if(width==w&&height==h)return
            writeScience(temp,width,height,3,src.tags()){k,y,line->tick();src.row(y+top,k).copyInto(line,0,left,left+width)}
        }
        check(temp.renameTo(file))
    }finally{temp.delete()}
}
