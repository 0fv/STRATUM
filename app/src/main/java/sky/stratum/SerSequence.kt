package sky.stratum

import java.io.*
import java.nio.*
import kotlin.math.*

internal class SerSequence(private val input:InputStream) {
    private val header=ByteArray(178).also { DataInputStream(input).readFully(it) }
    private val data=ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
    val color=data.getInt(18)
    val big=data.getInt(22)
    val width=data.getInt(26)
    val height=data.getInt(30)
    val bits=data.getInt(34)
    val count=data.getInt(38)
    val bands=if(color in 100..101)3 else 1
    val bytes=if(bits>8)2 else 1
    val size=width.toLong()*height*bands*bytes
    val pattern=mapOf(8 to "RGGB",9 to "GRBG",10 to "GBRG",11 to "BGGR")[color]
    init {
        require(String(header,0,14,Charsets.US_ASCII)=="LUCAM-RECORDER"){"SER · LUCAM-RECORDER"}
        require(color==0||bands==3||pattern!=null){"SER · ColorID $color"}
        require(width in 8..65536 && height in 8..65536 && count>0 && big in 0..1 && bits in 1..16 && size in 1..33554432){"SER ≤ 32 MiB / frame"}
    }
    // input is interleaved. FITS is planar, big-endian signed plus BZERO.
    private fun value(p:ByteArray,i:Int):Int{
        if(bytes==1)return p[i].toInt() and 255
        val hi=p[2*i+1-big].toInt() and 255
        val lo=p[2*i+big].toInt() and 255
        return hi*256+lo
    }
    private fun write(p:ByteArray,out:OutputStream,number:Int){
        val buffer=ByteArrayOutputStream()
        fun field(key:String,v:String)=buffer.write((key.padEnd(8)+"= "+(if(v.startsWith("'"))v else v.padStart(20))).padEnd(80).toByteArray(Charsets.US_ASCII))
        field("SIMPLE","T");field("BITPIX",(bytes*8).toString());field("NAXIS",if(bands==1)"2" else "3")
        field("NAXIS1","$width");field("NAXIS2","$height")
        if(bands==3)field("NAXIS3","3")
        if(bytes==2){field("BZERO","32768");field("BSCALE","1")}
        if(pattern!=null)field("BAYERPAT","'$pattern'")
        field("ROWORDER","'TOP-DOWN'");field("SERFRAME","$number");field("SERBITS","$bits")
        field("IMAGETYP","'LIGHT'")
        buffer.write("END".padEnd(80).toByteArray())
        out.write(buffer.toByteArray());out.write(ByteArray(2880-buffer.size()){32})
        for(band in 0 until bands){
            val k=if(color==101)2-band else band
            for(i in 0 until width*height){
                val v=value(p,i*bands+k)
                if(bytes==2)out.write((v ushr 8) xor 128)
                out.write(v)
            }
        }
        out.write(ByteArray(((2880-size%2880)%2880).toInt()))
    }
    // Compare two-pixel neighbours to avoid treating Bayer colors as texture.
    private fun sharpness(p:ByteArray):Double {
        var score=0.0;var total=0.0
        val step=max(1,min(width,height)/192)
        fun luma(i:Int)=if(bands==1)value(p,i) else (value(p,i)+2*value(p,i+1)+value(p,i+2))/4
        for(y in 2 until height step step)for(x in 2 until width step step){
            val i=(y*width+x)*bands
            val v=luma(i)
            val dx=v-luma(i-2*bands);val dy=v-luma(i-2*width*bands)
            score+=dx.toDouble()*dx+dy.toDouble()*dy;total+=v.toDouble()*v
        }
        return score/max(1.0,total)
    }
    fun extract(dir:File,limit:Int,keep:Int,progress:(Int,Int)->Unit):List<File>{
        require(limit in 1..9999&&keep in 1..limit)
        val n=min(count,limit)
        val output=mutableMapOf<Int,Pair<File,Double>>()
        val packet=ByteArray(size.toInt())
        val stream=DataInputStream(input)
        try{
            for(i in 1..n){
                progress(i,n)
                stream.readFully(packet)
                val score=sharpness(packet)
                if(output.size>=keep){
                    val worst=output.minBy { it.value.second }
                    if(score<=worst.value.second)continue
                    check(worst.value.first.delete());output.remove(worst.key)
                }
                require(dir.usableSpace>size+134217728){"SER · storage"}
                val f=File(dir,"SER_"+i.toString().padStart(6,'0')+".fits")
                check(f.createNewFile())
                output[i]=f to score
                f.outputStream().buffered(131072).use {write(packet,it,i)}
            }
            return output.toSortedMap().values.map {it.first}
        }catch(t:Throwable){output.values.forEach {it.first.delete()};throw t}
    }
}
