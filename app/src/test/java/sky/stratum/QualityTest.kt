package sky.stratum

import java.io.File
import kotlin.math.*
import org.junit.*
import org.junit.Assert.*

class QualityTest {
    val d=DeepTest()
    private fun file(name:String)=File(d.dir,name+".fits")
    @After fun finish(){d.finish()}
    private fun layers(src:File,label:String,s:LinearSettings,aux:String="aux",crop:Boolean=false):DoubleArray{
        val files=arrayOf(file(label).path,src.path,file(aux).path)
        return requireNotNull(Native.layers(files,s.layerOptions(crop)){true})
    }
    private val centers=listOf(768 to 512,450 to 200,120 to 70,610 to 506,532 to 350)
    private fun field()=d.image("source",820,568){x,y->
        (120+.03*x+.01*y+centers.sumOf {(a,b)->300*exp(-((x-a).toDouble().pow(2)+(y-b).toDouble().pow(2))/4)}).toFloat()
    }
    @Test fun splitAndRecombine(){
        val original=field()
        val s=LinearSettings(tool=4)
        val stats=layers(original,"sky",s,"stars")
        val without=Frame.load(file("sky"))
        val peak=4+512*820+768
        println("STAR count="+stats[5]+" sky="+without.data[peak])
        assertEquals(5.0,stats[5],0.0)
        assertEquals(148.16f,without.data[peak],.15f)
        layers(file("sky"),"joined",s.copy(starMode=4),"stars")
        assertArrayEquals(Frame.load(original).data,Frame.load(file("joined")).data,.0001f)
        layers(original,"mask",s.copy(starMode=3))
        assertEquals(1f,Frame.load(file("mask")).data[peak],1e-5f)
        layers(original,"small",s.copy(starMode=1,shrink=.55))
        val shrink=Frame.load(file("small"))
        assertEquals(Frame.load(original).data[peak],shrink.data[peak],1f)
        assertTrue(shrink.data[peak+2]<Frame.load(original).data[peak+2]-40)
        assertTrue(shrink.data[peak-2]<Frame.load(original).data[peak-2]-40)
        layers(original,"layer",s.copy(starMode=2))
        assertArrayEquals(Frame.load(file("stars")).data,Frame.load(file("layer")).data,.00001f)
        assertNull(Native.layers(arrayOf(file("cancel").path,original.path,file("pair").path),s.layerOptions(false)){false})
    }
    @Test fun deband(){
        val f=d.image("band",850,590){x,y->(100+x*.01+y*.02+(if(y%11==0)15 else 0)-(if(x%23==0)8 else 0)).toFloat()}
        val v=LinearSettings(tool=5,axis=2)
        layers(f,"clean",v)
        val out=Frame.load(file("clean"))
        var peak=0.0
        for(i in 4 until out.data.size){
            val x=(i-4)%850;val y=(i-4)/850
            if(x in 30..800&&y in 30..550)peak=max(peak,abs(out.data[i]-100-x*.01-y*.02))
        }
        println("BAND residual $peak")
        assertTrue(peak<.25)
        layers(f,"crop",v,crop=true)
        val crop=Frame.load(file("crop"))
        assertEquals(out.data[4+320*850+421],crop.data[4+320*640+316],.00001f)
    }
    @Test fun dualBand(){
        val f=field()
        val color=file("color")
        val args=LinearSettings(tool=3).options(0.0).apply {this[4]=1.0}+pixelPrograms("2*R;G;B/2")
        requireNotNull(Native.process(arrayOf(color.path,f.path),args){true})
        layers(color,"ha",LinearSettings(tool=6),"oxy")
        val ha=Frame.load(file("ha"));val oxy=Frame.load(file("oxy"));val src=Frame.load(f)
        assertFalse(ha.color||oxy.color)
        for(i in 4 until src.data.size){
            assertEquals(src.data[i]*2,ha.data[i],.001f)
            assertEquals(src.data[i],oxy.data[i],.001f)
        }
        assertNull(Native.layers(arrayOf(file("a").path,f.path,file("b").path),LinearSettings(tool=6).layerOptions(false)){true})
    }
    @Test fun psf(){
        val f=field()
        val sharp=4+512*820+768
        for(m in 0..3){
            var opts=LinearSettings(tool=2,sigma=1.2,steps=3).options(.2)
            opts[8]=m.toDouble();opts[9]=3.5;opts[10]=.25
            if(m==3)opts+=centers.flatMap {listOf(it.first.toDouble(),it.second.toDouble())}
            val out=file("rl$m")
            val stats=Native.process(arrayOf(out.path,f.path),opts){true}!!
            val image=Frame.load(out)
            println("PSF $m peak "+image.data[sharp]+" stars="+stats[5])
            assertTrue(image.data[sharp]>460)
            assertTrue(abs(image.data[sharp+2]-image.data[sharp-2])<2)
            if(m==3)assertEquals(5.0,stats[5],0.0)
        }
    }
    private fun reduce(files:List<File>,name:String,w:List<Double>,cfa:String="",af:Boolean=false,zoom:Double=0.0):DoubleArray{
        val p=doubleArrayOf(0.0,2.0,3.0,3.0,45.0,3.0,0.0)+files.flatMap {listOf(1.0,.0,.0,.0,1.0,.0)}+
            listOf(zoom,.9,0.0,1.0,if(af)1.0 else 0.0)+w
        return Native.reduce(arrayOf(file(name).path,"","","",cfa,*files.map {it.path}.toTypedArray()),p){true}!!
    }
    @Test fun weightedAndClipped(){
        val a=d.image("a"){_,_->100f};val b=d.image("b"){_,_->120f};val c=d.image("c"){_,_->9999f}
        val weights=reliability(listOf(Triple(1.0,1.0,20),Triple(2.0,1.0,20)),1)
        assertEquals(4.0,weights[0]/weights[1],1e-6)
        for(scale in listOf(0.0,1.5)){
            val files=List(6){a}+List(6){b}+c
            val stats=reduce(files,"weighted$scale",List(6){weights[0]}+List(6){weights[1]}+9.0,zoom=scale)
            assertTrue(stats[0]>0)
            assertEquals(104f,Frame.load(file("weighted$scale")).data[100],.0001f)
        }
    }
    @Test fun fuji(){
        val pattern="121101010212121101101121212010101121"
        val f=d.image("fuji",540,360){x,y->
            val k=pattern[y%6*6+x%6]-'0'
            (80+10*k+if(x%12==0&&y%12==0)12 else 0).toFloat()
        }
        val stats=reduce(listOf(f),"fixed",listOf(1.0),pattern,true)
        val out=Frame.load(file("fixed"))
        assertEquals(1.0,stats[6],0.0)
        for(i in 4+out.w*out.h until out.data.size)assertEquals((80+10*((i-4)%3)).toFloat(),out.data[i],.001f)
    }
    @Test fun rbfAndRender(){
        val rows=List(25){i->
            val x=i%5/2.0-1;val y=i/5/2.0-1
            DoubleArray(13){k->when(k){0->1.0;1->x;2->y;else->100+k+2*x-4*y}}
        }
        val z=thinPlate(rows,.65,true,100.0)
        assertEquals(10.0,z.last(),1e-7)
        assertEquals(12.0,z[0],1e-7)
        assertTrue(runCatching {thinPlate(rows.take(5),.4,true,100.0)}.isFailure)
        val src=field();val f=Frame.load(src)
        val samples=SkySamples(f)
        val grade=Grade().set(5,5.0).set(16,.4).set(0,-2.1).set(1,.05).set(2,.75)
        val e=Edit(order=4,grade=grade).set(4,2.0)
        val a=samples.options(e)
        for(degree in 1..4){
            val model=samples.options(e.copy(order=degree),true)
            val pixels=Native.develop(emptyArray(),f.data,model){true}!!
            assertTrue((pixels.last() and 255)-(pixels[2] and 255)>120)
        }
        assertArrayEquals(a,samples.options(e),0.0)
        val px=Native.develop(emptyArray(),f.data,a){true}!!
        assertArrayEquals(px,Native.develop(arrayOf(src.path),null,a){true}!!)
        val plain=Native.develop(emptyArray(),f.data,samples.options(e.copy(grade=grade.set(16,0.0)))){true}!!
        assertFalse(px.contentEquals(plain))
        a[52]=1.0
        requireNotNull(Native.develop(arrayOf(src.path,file("tiff").path),null,a){true})
        assertTrue(file("tiff").length()>=f.w*f.h*6)
    }
    @Test fun ghsAndCurves(){
        val n=1024*8
        val data=FloatArray(n+4){i->((i-4)%1024)/1023f}
        data[0]=1024f;data[1]=8f;data[2]=1f;data[3]=0f
        val sample=SkySamples(Frame(data))
        val recipe=Edit(neutral=false).set(4,2.0).set(5,.3).set(2,.5).set(11,0.0)
        for(shape in listOf(-5.0,-1.0,-.2,0.0,1.0,6.0,15.0))for(invert in 0..1){
            val grade=Grade().set(0,shape).set(1,.05).set(2,.85).set(3,invert.toDouble())
            val opts=sample.options(recipe.copy(grade=grade))
            opts[0]=0.0;opts[1]=1.0
            val p=Native.develop(emptyArray(),data,opts){true}!!
            assertEquals(0,p[2] and 255);assertEquals(255,p[1025] and 255)
            for(i in 3..1025)assertTrue((p[i] and 255)>=(p[i-1] and 255))
        }
        val grade=Grade().set(19+9+4,.9)
        val opts=sample.options(recipe.set(4,0.0).copy(grade=grade))
        opts[0]=0.0;opts[1]=1.0
        val p=Native.develop(emptyArray(),data,opts){true}!!
        val color=p[514]
        assertTrue((color shr 16 and 255)>220)
        assertEquals(128,color and 255)
        assertEquals(.9,interpolateCurve(grade.curve(1),.5),.00001)
    }
}
