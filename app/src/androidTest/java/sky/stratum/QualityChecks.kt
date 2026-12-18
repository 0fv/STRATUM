package sky.stratum

import android.content.Context
import java.io.File
import kotlinx.coroutines.*
import kotlin.system.measureTimeMillis

internal suspend fun qualityChecks(r:Rig,context:Context,report:(String)->Unit){
    check(!r.online)
    r.cfg["lang"]="zh";r.cfg["night"]="0"
    val p=r.deep
    suspend fun waitDone(){
        val start=System.currentTimeMillis()
        withTimeout(180000){while(p.running)delay(50)}
        report(p.status+" · "+p.linearInfo+"  "+(System.currentTimeMillis()-start)+" ms")
        check(!p.status.startsWith("!")&&!r.busy)
    }
    fun File.photo()=Photo(name,lastModified(),length())
    fun File.card(name:String)=inputStream().use {
        val b=ByteArray(2880)
        check(it.read(b)==b.size)
        String(b,Charsets.US_ASCII).chunked(80).first{it.startsWith(name.padEnd(8)+"=")}
            .substringAfter('=').substringBefore('/').trim().toDouble()
    }
    r.refresh()
    val real=r.files.filter {it.name.startsWith("Light00")&&it.name.endsWith(".fits")}
    check(real.size>=5)
    p.begin(real.take(5).map {it.photo()});waitDone()
    p.weighting=4
    p.integrate();waitDone()
    check(p.current!!.color)
    val base=requireNotNull(p.output)
    val folder=File(p.root,p.id)
    report(p.report)
    val g=Grade().set(0,-1.0).set(1,.01).set(2,.82).set(5,5.0).set(16,.15).set(23,.53)
    val edit=Edit(order=4,grade=g).set(4,2.0)
    val sky=SkySamples(p.current!!)
    for(edge in listOf(1024,2048)){
        val elapsed=List(4){i->measureTimeMillis {
            val a=sky.options(edit.set(8,1.0+i*.01))
            a[53]=edge.toDouble()
            val image=requireNotNull(Native.develop(emptyArray(),sky.frame.data,a){true})
            check(image.size==image[0]*image[1]+2)
        }}
        report("M51 RBF+GHS+curves+CLAHE+5 levels cap "+edge+" ms "+elapsed)
    }
    p.settings(LinearSettings(tool=2,psf=3,steps=3,regularize=.2))
    p.runLinear(true);waitDone()
    check(p.output==base)
    p.settings(LinearSettings(tool=4))
    p.runLinear(false);waitDone()
    val other=requireNotNull(p.starLayer)
    p.showLayer(other);waitDone()
    p.open(folder);waitDone()
    check(p.starLayer==other&&p.weighting==4)
    p.settings(LinearSettings(tool=4,starMode=4))
    p.runLinear(false);waitDone()
    val a=Frame.load(base).data
    val b=p.current!!.data
    val delta=a.indices.maxOf {k->kotlin.math.abs(a[k]-b[k])}
    report("Recombination max delta (preview) "+delta)
    check(delta<.05)
    p.settings(LinearSettings(tool=5,axis=2))
    p.runLinear(false);waitDone()
    p.settings(LinearSettings(tool=6))
    p.runLinear(false);waitDone()
    check(!p.current!!.color&&p.lastLayer!!.isFile)
    p.startHoo();waitDone()
    check(p.linear.palette==2&&!p.linear.align)
    p.runLinear(false);waitDone()
    check(p.current!!.color)
    for(key in listOf("NCOMBINE","EXPTIME")){
        val value=p.output!!.card(key)
        report("HOO "+key+" "+value)
        check(value>0&&value==base.card(key))
    }
    p.open(folder);waitDone()
    repeat(4){p.undoLinear();waitDone()}
    check(p.output==base)
    p.change(edit)
    delay(1000)
    p.open(folder);waitDone()
    check(p.edit==edit)
    report("PSS "+android.os.Debug.getPss()+" KiB")
    report("QUALITY OK")
}
