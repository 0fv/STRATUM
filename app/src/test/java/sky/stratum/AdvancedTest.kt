package sky.stratum

import java.io.File
import kotlin.math.*
import org.junit.*
import org.junit.Assert.*

class AdvancedTest {
    val d=DeepTest()
    @After fun clean(){d.finish()}
    private fun process(name:String,files:List<File>,opts:DoubleArray):Frame{
        val f=File(d.dir,name)
        val stats=Native.process(arrayOf(f.path,*files.map {it.path}.toTypedArray()),opts){true}
        assertNotNull(stats)
        return Frame.load(f)
    }
    @Test fun formulasAndChannels(){
        val inputs=(1..4).map {k->d.image(k.toString(),48,36){_,_->k.toFloat()}}
        val cfg=LinearSettings(mix=1.0)
        val rgb=process("rgb",inputs.take(3),cfg.options(0.0)+List(3){Registration().native(1.0).toList()}.flatten())
        fun first(f:Frame)=f.data.copyOfRange(4+48*36,7+48*36)
        assertArrayEquals(floatArrayOf(1f,2f,3f),first(rgb),.0001f)
        val l=process("lum",inputs,cfg.options(0.0)+List(4){Registration().native(1.0).toList()}.flatten())
        assertEquals(4.0,first(l).let {.2126*it[0]+.7152*it[1]+.0722*it[2]},1e-5)
        val args=cfg.copy(tool=3).options(0.0)
        val tint=args.copyOf().apply {this[4]=1.0}+pixelPrograms("R;2*G;3*B")
        assertArrayEquals(floatArrayOf(1f,2f,3f),first(process("tint",inputs.take(1),tint)),.0001f)
        fun math(s:String,out:String)=first(process(out,listOf(rgb.source!!),args+pixelPrograms(s)))
        assertArrayEquals(floatArrayOf(3f,4f,1f),math("B;G^2;R","swap"),.00001f)
        assertArrayEquals(floatArrayOf(-4f,2f,4f),math("-2^2;clamp(5,1,2);iif(R<G,4,0)","ops"),1e-5f)
        assertArrayEquals(floatArrayOf(2f,4f,6f),math("2*\$T","mul"),.0001f)
        assertArrayEquals(FloatArray(3),math("1/0","div"),0f)
        for(s in listOf("","1;2","G+","sqrt(4","call(3)","(".repeat(50)+"1"+")".repeat(50)))
            assertTrue(runCatching {pixelPrograms(s)}.isFailure)
        assertNull(Native.process(arrayOf(File(d.dir,"bad").path,rgb.source!!.path),args+doubleArrayOf(15.0,0.0,-1.0,0.0)){true})
        assertNull(Native.process(arrayOf(File(d.dir,"stop").path,rgb.source!!.path),args+pixelPrograms("L")){false})
    }
    @Test fun rlSeams(){
        val s=d.image("psf",811,560){x,y->
            val dist=(x-768.0).pow(2)+(y-512.0).pow(2)
            (30+100*exp(-dist/8)).toFloat()
        }
        val opts=LinearSettings(tool=2,sigma=1.5).options(.2)
        val f=process("sharp",listOf(s),opts)
        fun at(x:Int,y:Int)=f.data[4+x+y*f.w]
        assertTrue(at(768,512)>150)
        assertEquals(30f,at(767,40),.001f)
        for(i in 1..12){
            assertEquals(at(768+i,512),at(768-i,512),.001f)
            assertEquals(at(768,512+i),at(768,512-i),.001f)
        }
        println("RL peak 130 -> "+at(768,512))
    }
    @Test fun squareDrops(){
        val base=d.image("flat",274,180){_,_->17f}
        fun drop(src:File,name:String,pattern:String,models:List<Registration>,zoom:Double,frac:Double):Frame{
            val opts=doubleArrayOf(0.0,2.0,3.0,3.0,200.0,2.0,0.0)+
                models.flatMap {it.native(1.0).toList()+listOf(1.0,0.0)}+listOf(zoom,frac,1.0)
            val out=File(d.dir,name)
            val stats=Native.reduce(arrayOf(out.path,"","","",pattern,*List(models.size){src.path}.toTypedArray()),opts){true}!!
            println("DRIZZLE "+name+" coverage "+stats[2])
            return Frame.load(out)
        }
        val f=drop(base,"square","",listOf(Registration(),Registration(cos(.03),sin(.03),.43,-1.3)),2.0,.7)
        assertEquals(548,f.w);assertEquals(360,f.h)
        assertTrue(f.data.drop(4).all {abs(it-17)<.001})
        val m=d.image("bayer",274,180){x,y->1f+(x%2+y%2)}
        val offsets=List(4){Registration(x=it%2.toDouble(),y=(it/2).toDouble())}
        val c=drop(m,"cfa","0112",offsets,1.5,1.0)
        assertEquals(411,c.w)
        for(i in 0..2)assertEquals(i+1f,c.data[4+c.w*c.h+3*(168*c.w+35)+i],.001f)
        val point=d.image("delta",32,32){x,y->if(x==15&&y==16)10f else 0f}
        val shifted=drop(point,"shift","",listOf(Registration(x=.5)),2.0,1.0)
        assertEquals(10f,shifted.data[4+32*64+29],.00001f)
        assertEquals(0f,shifted.data[4+32*64+31],.00001f)
    }
    private val w=512
    private val h=384
    private val xy=List(20){i->Star(41.0+i%5*94+i%3*8,48.0+i/5*92+i%4*4)}
    private val plate=Plate(.001,0.0,0.0,.001)
    private val solution=Solution(Target("test",0.0,0.0),0.0,0.0,emptyList(),plate)
    private val rows=xy.flatMapIndexed {i,s->
        val ray=plate.ray(Star(s.x-w*.5,s.y-h*.5),Ray(1.0,0.0,0.0),Ray(0.0,1.0,0.0))
        listOf(atan2(ray.y,ray.x)/rad,asin(ray.z)/rad,8+i*.06,8.0)
    }.toDoubleArray()
    private fun stars(offset:Double=0.0,trail:Boolean=false):Frame{
        val n=w*h;val a=FloatArray(4+4*n){100f}
        a[0]=w.toFloat();a[1]=h.toFloat();a[2]=1f;a[3]=0f
        for(i in 0 until n){
            val z=if(trail&&i%w==280)1000f else (i%5)*.1f
            a[4+i]+=z
            for(k in 0..2)a[4+n+i*3+k]+=z
        }
        xy.forEachIndexed {i,s->
            val ref=starColor(.85*(rows[4*i+2]-8))
            for(y in -9..9)for(x in -9..9){
                val j=(s.y.toInt()+y)*w+s.x.toInt()+x
                val flux=(550-i*12)*exp(-((x-offset).pow(2)+y*y)/4)
                a[4+j]+=flux.toFloat()
                for(k in 0..2)a[4+n+3*j+k]+=(flux*ref[k]/listOf(1.4,1.0,.82)[k]).toFloat()
            }
        }
        return Frame(a)
    }
    @Test fun pcc(){
        val f=stars()
        val m=photometry(f,solution,rows)
        println("PCC $m")
        assertEquals(1.4,m.gain[0],.01);assertEquals(.82,m.gain[2],.01)
        assertTrue(runCatching {photometry(f,solution,rows.take(16).toDoubleArray())}.isFailure)
    }
    @Test fun balancedLiveDisplay(){
        val w=96;val n=w*w
        val a=FloatArray(4+4*n)
        a[0]=w.toFloat();a[1]=a[0];a[2]=1f
        for(i in 0 until n){
            val v=100f+i%5
            a[4+i]=v
            for(k in 0..2)a[4+n+3*i+k]=v+(k-1)*30
        }
        val original=a.copyOf()
        val pixels=IntArray(n)
        ToneMap(Frame(a),false,1f,neutral=true).fill(a,4,pixels,n)
        for(c in pixels){
            assertEquals((c shr 16) and 255,c and 255)
            assertEquals((c shr 8) and 255,c and 255)
            assertTrue((c and 255)<60)
        }
        assertArrayEquals(original,a,0f)
    }
    @Test fun live(){
        val stack=ColorAverage()
        repeat(5){stack.push(stars(it*.12),10.0)}
        val s=stack.push(stars(.41,true),10.0)
        println("LIVE RGB "+s.rejected+" RMS "+s.rms)
        assertTrue(s.rms<.3&&s.rejected>=h-5)
        assertEquals(6,s.count)
        val file=File(d.dir,"live.fits")
        assertTrue(Native.snapshot(file.path,s.frame.data,s.count,s.seconds))
        val rgb=Frame.load(file)
        assertTrue(rgb.color)
        for(i in 4+w*h until rgb.data.size)assertEquals(s.frame.data[i],rgb.data[i],.00001f)
    }
    @Test fun localIndex(){
        val root=File(System.getenv("STRATUM_INDEX")?:"fixtures")
        val idx=File(root,"index-4107.fits")
        Assume.assumeTrue(idx.isFile)
        val stars=Native.tycho(idx.path,202.43,47.18,1.0)!!
        println("Tycho "+stars.size/4+" "+stars.take(8))
        assertTrue(stars.size>=20)
        val input=File(root,"sky9/Light0005.fits")
        if(!input.exists())return
        val f=Frame.load(input)
        val hit=Native.blind(idx.path,f.stars.flatMap {listOf(it.x,it.y)}.toDoubleArray(),f.w,f.h,5)
        val sol=decodeBlind(requireNotNull(hit),4107,f.bin).solution()
        val result=photometry(f,sol,stars)
        assertTrue(result.n>=5)
        println("M51 "+sol.center+"  "+result)
    }
}
