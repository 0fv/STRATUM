package sky.stratum

import java.time.*
import kotlin.math.*

// Matrices map the reference grid to original sensor coordinates.
internal fun Fit.unmap(q:Star):Star{
    val h=matrix()
    val a=h[0]-q.x*h[6];val b=h[1]-q.x*h[7];val c=q.x-h[2]
    val d=h[3]-q.y*h[6];val e=h[4]-q.y*h[7];val f=q.y-h[5]
    val det=a*e-b*d
    require(abs(det)>1e-9){"Singular registration"}
    return Star((c*e-b*f)/det,(a*f-c*d)/det)
}
internal fun Fit.shiftReference(delta:Star):Fit {
    val offset=model.map(delta)
    val shifted=homography?.copyOf()?.apply {
        val div=1+this[6]*delta.x+this[7]*delta.y
        require(div>.1)
        this[2]+=this[0]*delta.x+this[1]*delta.y
        this[5]+=this[3]*delta.x+this[4]*delta.y
        for(i in indices)this[i]/=div
    }
    return copy(model=model.copy(x=offset.x,y=offset.y),homography=shifted)
}

internal fun cometTime(raw:String):Long=try{Instant.parse(raw).toEpochMilli()}catch(_:DateTimeException){
    try{LocalDateTime.parse(raw).toInstant(ZoneOffset.UTC).toEpochMilli()}catch(_:DateTimeException){error("DATE-OBS · $raw")}
}
internal fun cometStack(frames:List<Shot>,anchors:List<String>,base:String,time:(Shot)->Long):List<Shot>{
    val times=frames.associate {it.id to time(it)}
    fun anchor(text:String):Pair<Star,Long>{
        val a=text.split(',')
        val s=frames.singleOrNull {it.id==a.first()}?:error("☄ · A / B")
        val p=Star(a[1].toDouble(),a[2].toDouble())
        require(p.x>=0&&p.y>=0&&p.x<s.meta[0].toDouble()&&p.y<s.meta[1].toDouble()){"☄ · XY"}
        return requireNotNull(s.fit).unmap(p) to times.getValue(s.id)
    }
    val (p,start)=anchor(anchors[0])
    val (q,end)=anchor(anchors[1])
    require(start!=end && times.values.all {it in min(start,end)..max(start,end)}){"☄ · A … B"}
    val zero=times.getValue(base)
    return frames.map {s->
        val k=(times.getValue(s.id)-zero).toDouble()/(end-start)
        s.copy(fit=s.fit!!.shiftReference(Star(k*(q.x-p.x),k*(q.y-p.y))))
    }
}

// Coarse-to-fine normalized cross-correlation for the lunar surface
// and planetary disks. Reject low contrast and out-of-range shifts.
internal fun surfaceFit(a:Frame,b:Frame):Fit{
    require(a.w==b.w&&a.h==b.h&&a.bin==b.bin)
    val w=a.w;val h=a.h
    val margin=min(w,h)/6
    require(margin>=4)
    val stride=max(1,min(w,h)/72)
    fun corr(dx:Int,dy:Int):Double{
        if(abs(dx)>margin||abs(dy)>margin)return -2.0
        var x=0.0;var y=0.0;var xx=0.0;var yy=0.0;var xy=0.0;var n=0
        for(j in margin until h-margin step stride)for(i in margin until w-margin step stride){
            val z=4+j*w+i
            val u=a.data[z].toDouble()-a.bg
            val v=b.data[z+dy*w+dx].toDouble()-b.bg
            x+=u;y+=v;xx+=u*u;yy+=v*v;xy+=u*v;n++
        }
        val variance=(xx-x*x/n)*(yy-y*y/n)
        return if(variance>0)(xy-x*y/n)/sqrt(variance) else -2.0
    }
    var step=max(1,margin/9)
    var span=margin/step
    var x=0;var y=0;var best=-2.0
    while(true){
        val cx=x;val cy=y
        for(i in -span..span)for(j in -span..span){
            val u=cx+i*step;val v=cy+j*step
            val score=corr(u,v)
            if(score>best){best=score;x=u;y=v}
        }
        if(step==1)break
        step=max(1,step/2);span=2
    }
    require(best>.45 && max(abs(x),abs(y))<margin){"NCC < 0.45 / Δ"}
    fun peak(l:Double,r:Double):Double{
        val d=2*best-l-r
        return if(d>1e-8)((r-l)*.5/d).coerceIn(-.5,.5) else 0.0
    }
    val dx=x+peak(corr(x-1,y),corr(x+1,y))
    val dy=y+peak(corr(x,y-1),corr(x,y+1))
    return Fit(Registration(x=dx*a.bin,y=dy*a.bin),best.coerceAtMost(1.0),-1)
}
