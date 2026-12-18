package sky.stratum
import org.junit.*
import org.junit.Assert.*
import java.io.*
import kotlin.math.*
import kotlin.system.measureTimeMillis


class DeepTest {
    val dir=kotlin.io.path.createTempDirectory("deep").toFile()
    @After fun finish(){dir.deleteRecursively()}
    fun image(name:String,w:Int=529,h:Int=260,f:(Int,Int)->Float):File {
        val a=FloatArray(4+w*h);a[0]=w.toFloat();a[1]=h.toFloat();a[2]=1f
        for(i in 0 until w*h)a[i+4]=f(i%w,i/w)
        return File(dir,name).apply { outputStream().use {writePlane(Frame(a),it)} }
    }
    fun stack(files:List<File>,name:String,mode:Int=2,kind:Int=0,dark:String="",bias:String="",flat:String="",pattern:String="",start:Int=0,stop:Int=-100000):DoubleArray?{
        val opts=doubleArrayOf(kind.toDouble(),mode.toDouble(),3.0,3.0,60.0,3.0,start.toDouble())+files.flatMap { listOf(1.0,0.0,0.0,0.0,1.0,0.0) }
        return Native.reduce(arrayOf(File(dir,name).path,dark,bias,flat,pattern,*files.map {it.path}.toTypedArray()),opts){it!=stop}
    }
    @Test fun rejectAndRestart(){
        val f=image("a"){x,y->100f+(x+y)%7}
        val bad=image("bad"){x,y->if(x==y||x==5)3000f else 100f+(x+y)%7}
        val files=List(11){f}+bad
        assertNull(stack(files,"part",stop=-1))
        val s=stack(files,"part",start=1)!!
        assertEquals(519.0,s[0],0.0)
        val out=Frame.load(File(dir,"part"))
        assertArrayEquals(Frame.load(f).data,out.data,.0001f)
        assertEquals(0.0,stack(files.takeLast(4),"small")!![0],0.0)
        assertTrue(stack(files,"sigma",1)!![0]>0)
        val map=stack(files,"diagnostic.part")!!
        assertEquals(519.0,map.drop(8).sum(),0.0)
        println("REJECT "+s.toList())
    }
    @Test fun calibration(){
        val f=image("light"){x,_->if(x%2==0)212f else 112f}
        val d=image("dark"){x,y->if(x==250&&y==120)1000f else 12f}
        val bias=image("bias"){_,_->2f}
        val flat=image("flat"){x,_->if(x%2==0)2f else 1f}
        stack(listOf(f),"out",dark=d.path,bias=bias.path,flat=flat.path,pattern="0112")!!
        val rgb=Frame.load(File(dir,"out"))
        assertTrue(rgb.color)
        assertTrue(rgb.data.drop(4).all {abs(it-100)<.001})
        stack(listOf(f),"master",3,3,bias=bias.path,pattern="0112")!!
        assertEquals(.6875f,Frame.load(File(dir,"master")).data[7],.001f)
    }
    @Test fun similarity(){
        val rng=kotlin.random.Random(17)
        val s=List(50){Star(rng.nextDouble()*900,rng.nextDouble()*700)}
        val m=Registration(-1.01,.003,925.4,703.6)
        val other=s.map(m::map).drop(4)+Star(10.0,23.0)
        val fit=alignDeep(s,other,s,other,1.0)
        assertTrue(fit.rms<.3);assertEquals(m.a,fit.model.a,1e-6)
        println("SIMILARITY "+fit)
    }
    @Test fun export(){
        val src=File("fixtures/M31.fits")
        val f=Frame.load(src);val a=SkySamples(f).options(Edit(order=2,neutral=true).preset(2))
        for(fmt in 0..2){
            a[52]=fmt.toDouble()
            val file=File(dir,"out"+fmt)
            val px=Native.develop(arrayOf(src.path,file.path),if(fmt==0)f.data else null,a){true}!!
            if(fmt==0)assertEquals(f.w*f.h+2,px.size)
            else {
                val img=Class.forName("javax.imageio.ImageIO").getMethod("read",File::class.java).invoke(null,file)
                assertEquals(f.w,img.javaClass.getMethod("getWidth").invoke(img))
                val model=img.javaClass.getMethod("getColorModel").invoke(img)
                assertEquals(if(fmt==1)16 else 8,model.javaClass.getMethod("getComponentSize",Int::class.javaPrimitiveType).invoke(model,0))
            }
        }
    }
    @Test fun inputs(){
        val root=File(System.getenv("STRATUM_INDEX")?:"fixtures")
        for(src in listOf(File("fixtures/M31.fits"),File("native/host/compressed.fits.fz"),File(root,"sky9/Light0005.fits"),File(root,"2783.RAF"),File(root,"2784.RAF"),File(root,"wide/DSCF3722.raf"))){
            if(!src.exists())continue
            val cached=File(dir,src.name+".fit")
            val ms=measureTimeMillis{
                val meta=Native.sensor(arrayOf(src.path,cached.path),src.isRaw())!!
                val f=Frame(Native.sensorPreview(arrayOf(cached.path,meta[3]),1536)!!)
                assertTrue(f.bg.isFinite())
                assertEquals(meta[3].isNotEmpty()||meta[2]=="3",f.color)
                println("DECODE "+src.name+" "+meta.toList()+" stars="+f.stars.size+" background="+f.bg)
            }
            println("CACHE_MS "+ms)
        }
    }

    @Test fun realRegistration(){
        val root=File(System.getenv("STRATUM_INDEX")?:"fixtures","sky9")
        org.junit.Assume.assumeTrue(root.isDirectory)
        fun read(id:String):Pair<Frame,List<Star>>{
            val path=File(root,"Light$id.fits").path
            val s=arrayOf(path,Native.sensor(arrayOf(path,""),false)!![3])
            val frame=Frame(Native.sensorPreview(s,1536)!!)
            val fine=Native.profiles(s,frame.stars.flatMap {listOf((it.x+.5)*frame.bin-.5,(it.y+.5)*frame.bin-.5)}.toDoubleArray())!!
                .toList().chunked(5).map {Star(it[0],it[1])}
            return frame to fine
        }
        val (a,b)=read("0015")
        for(n in listOf("0005","0008","0017","0021")){
            val (c,d)=read(n)
            val fit=alignDeep(a.stars,c.stars,b,d,a.bin)
            println("ORIGIN "+n+" "+fit)
            assertTrue(fit.hits>=10&&fit.rms<.3)
        }
    }
}
