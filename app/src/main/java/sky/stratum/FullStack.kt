package sky.stratum

import java.io.*
import kotlinx.coroutines.*
import kotlin.math.*

data class Registration(val a:Double=1.0,val b:Double=0.0,val x:Double=0.0,val y:Double=0.0) {
    fun map(p:Star)=Star(a*p.x-b*p.y+x,b*p.x+a*p.y+y)
    fun native(bin:Double):DoubleArray {
        val shift=(bin-1)/2
        return doubleArrayOf(a,b,x*bin+shift*(1-a+b),y*bin+shift*(1-a-b))
    }
}

// Rigid transformation without changing the pixel scale. Vote with long
// baselines, refine matched centroids, never count a detected star twice.
fun rigidRegistration(base:List<Star>,other:List<Star>):Registration {
    require(min(base.size,other.size)>=5) { "★ < 5" }
    val reference=base.take(80)
    val target=other.take(100)
    fun pairs(model:Registration,limit:Double,n:Int):List<Pair<Star,Star>> {
        val used=BooleanArray(target.size)
        val result=ArrayList<Pair<Star,Star>>()
        for(i in 0 until min(n,reference.size)) {
            val p=reference[i]
            val s=model.map(p)
            var closest=limit*limit
            var k=-1
            for(j in target.indices)if(!used[j]) {
                val dx=s.x-target[j].x; val dy=s.y-target[j].y
                val d=dx*dx+dy*dy
                if(d<closest) { closest=d;k=j }
            }
            if(k>=0) { used[k]=true;result.add(p to target[k]) }
        }
        return result
    }
    val need=max(5,minOf(15,min(reference.size,target.size)/4))
    var best=Registration()
    var hits=pairs(best,2.0,reference.size).size
    if(hits<reference.size) search@ for(i in 0 until min(14,reference.size))for(j in i+1 until min(18,reference.size)) {
        val p=reference[i]
        val v=reference[j]-p
        val length=v.len
        if(length<24)continue
        for(q in target.take(28))for(otherStar in target.take(32)) {
            val w=otherStar-q
            if(abs(w.len-length)>1.6)continue
            val norm=length*w.len
            val a=(v.x*w.x+v.y*w.y)/norm
            val b=(v.x*w.y-v.y*w.x)/norm
            val transform=Registration(a,b,q.x-a*p.x+b*p.y,q.y-b*p.x-a*p.y)
            val score=pairs(transform,2.0,reference.size).size
            if(score>hits || (hits==score && transform.a>best.a)) { best=transform;hits=score }
            if(hits==reference.size && best.a>.9999)break@search
        }
    }
    for(limit in listOf(2.2,1.5,1.0)) {
        val matches=pairs(best,limit,reference.size)
        require(matches.size>=need) { "Registration · "+matches.size+" / "+need }
        val x=matches.map { it.first.x }.average();val y=matches.map { it.first.y }.average()
        val u=matches.map { it.second.x }.average();val v=matches.map { it.second.y }.average()
        val dot=matches.sumOf { (p,q)->(p.x-x)*(q.x-u)+(p.y-y)*(q.y-v) }
        val cross=matches.sumOf { (p,q)->(p.x-x)*(q.y-v)-(p.y-y)*(q.x-u) }
        val norm=hypot(dot,cross)
        require(norm>1)
        val a=dot/norm;val b=cross/norm
        best=Registration(a,b,u-a*x+b*y,v-b*x-a*y)
    }
    return best
}

internal class FullStack(val base:File) {
    fun master(kind:String)=File(base,"full-$kind.fits").also { require(kind in types.drop(1)) }
    suspend fun integrate(count:Int,kind:String,use:Set<String>,output:File,
        select:(Int)->Pair<File,Boolean>,progress:(Int,Int)->Unit):IntArray {
        require(count>0 && kind in types && !output.exists())
        val job=currentCoroutineContext()
        val scratch=File.createTempFile("mean-",".tmp",base)
        var shape=IntArray(3)
        val lights=kind=="LIGHT"
        val masters=listOf("DARK","BIAS","FLAT").map { k ->
            if(lights && k in use)master(k).absolutePath else ""
        }
        var reference:List<Star>?=null
        var bin=0.0
        var raw=false
        var success=false
        val temp=File.createTempFile("building-",".part",output.parentFile!!)
        check(temp.delete())
        try {
            for(i in 0 until count) {
                job.ensureActive()
                progress(i,0)
                val (f,delete)=select(i)
                try {
                    if(i==0)raw=f.isRaw()
                    require(raw==f.isRaw()) { "Mixed FITS / RAW" }
                    val transform=if(lights && count>1) {
                        val frame=Frame.load(f)
                        if(i==0) { reference=frame.stars;bin=frame.bin;Registration().native(bin) }
                        else {
                            require(frame.bin==bin)
                            rigidRegistration(requireNotNull(reference),frame.stars).native(bin)
                        }
                    } else Registration().native(1.0)
                    job.ensureActive()
                    val files=arrayOf(f.absolutePath,scratch.absolutePath,temp.absolutePath,*masters.toTypedArray())
                    var last=-1
                    val result=Native.integrate(files,raw,shape,i,count,transform) { percent ->
                        if(percent/10!=last) { last=percent/10;progress(i,percent) }
                        job.isActive
                    }
                    job.ensureActive()
                    shape=requireNotNull(result) { "FITS / RAW · size, calibration, disk · "+f.name }
                } finally { if(delete)f.delete() }
            }
            check(temp.renameTo(output)) { "FITS · write" }
            success=true
            return shape
        } finally {
            scratch.delete()
            if(!success)temp.delete()
        }
    }
}

internal suspend fun Rig.fullResolution(files:List<Photo>,kind:String) {
    val library=reduction.full
    val light=kind=="LIGHT"
    val destination=if(light)File(dir,"Integrated-"+System.currentTimeMillis()+".fits")
        else File(app.filesDir,"new-$kind-"+System.nanoTime()+".fits")
    val shape=library.integrate(files.size,kind,types.drop(1).filter { cfg.yes("full$it") }.toSet(),
        destination,{ i->photos.open(files[i]) to (files[i].uri!=null) }) { i,pct ->
        val msg="FITS   "+(i+1)+" / "+files.size+"   ·   "+pct+"%"
        if(pct==0)log(msg)else note=msg
    }
    if(light) {
        refresh()
        show(destination)
    } else {
        if(!destination.renameTo(library.master(kind))) {
            destination.delete()
            error("Master FITS")
        }
        reduction.revision++
    }
    log("✓ "+kind+" × "+files.size+"   "+shape.joinToString(" × ")+"   FITS")
}
