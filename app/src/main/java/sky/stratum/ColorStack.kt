package sky.stratum

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import java.io.File
import androidx.compose.ui.Modifier
import kotlinx.coroutines.*
import kotlin.math.*

internal data class LiveRGB(val frame:Frame,val count:Int,val seconds:Double,val rejected:Long,val rms:Double)

// One fixed reference and four bounded statistics planes, independent of sequence length.
internal class ColorAverage {
    private var base:Frame?=null
    private lateinit var mean:FloatArray
    private lateinit var weight:IntArray
    private lateinit var variance:FloatArray
    private var accepted=0
    private var seconds=0.0
    private var rejected=0L
    private fun proxy(f:Frame):Frame{
        require(f.color){"RGB · "+f.sensor}
        val step=ceil(max(f.w,f.h)/1024.0).toInt()
        if(step==1)return f
        val w=f.w/step;val h=f.h/step;val n=w*h
        val a=FloatArray(4+4*n)
        a[0]=w.toFloat();a[1]=h.toFloat();a[2]=(step*f.bin).toFloat()
        for(y in 0 until h)for(x in 0 until w){
            val p=y*w+x
            for(j in 0 until step)for(i in 0 until step){
                val q=(y*step+j)*f.w+x*step+i
                a[4+p]+=f.data[4+q]
                for(c in 0..2)a[4+n+3*p+c]+=f.data[4+f.w*f.h+3*q+c]
            }
        }
        for(i in 4 until a.size)a[i]/=(step*step).toFloat()
        return Frame(a)
    }
    fun push(source:Frame,exposure:Double,clip:Double=3.5):LiveRGB {
        val f=proxy(source)
        val w=f.w;val h=f.h;val n=w*h
        require(f.stars.size>=5){"★ < 5"}
        val origin=base
        var rms=0.0
        if(origin==null){
            base=f;mean=f.data.copyOf();weight=IntArray(n){1};variance=FloatArray(n)
        }else{
            require(origin.w==w&&origin.h==h&&origin.bin==f.bin){"RGB · W × H"}
            require(f.hfr<origin.hfr*1.8&&f.stars.size>=origin.stars.size/3){"HFR / ★"}
            val fit=alignDeep(origin.stars,f.stars,origin.stars,f.stars,1.0)
            rms=fit.rms
            val m=fit.model
            val scale=(origin.sigma/f.sigma).coerceIn(.5,2.0).toFloat()
            val add=FloatArray(3){k->
                fun sky(frame:Frame)=(0 until n step max(1,n/4096)).map {frame.data[4+n+3*it+k].toDouble()}.median()
                (sky(origin)-sky(f)*scale).toFloat()
            }
            for(y in 0 until h)for(x in 0 until w){
                val u=m.a*x-m.b*y+m.x;val v=m.b*x+m.a*y+m.y
                if(u<0||v<0||u>w-1||v>h-1)continue
                val ix=u.toInt();val iy=v.toInt()
                val dx=if(ix==w-1)0 else 1;val dy=if(iy==h-1)0 else w
                val a=(u-ix).toFloat();val b=(v-iy).toFloat()
                val q=iy*w+ix;val p=y*w+x
                fun get(index:Int,d:Int):Float {
                    val z=f.data
                    return ((1-b)*((1-a)*z[index]+a*z[index+dx*d])+b*((1-a)*z[index+dy*d]+a*z[index+(dx+dy)*d]))*scale
                }
                val l=get(4+q,1)+(origin.bg-f.bg*scale).toFloat()
                val delta=l-mean[4+p]
                val k=weight[p]
                if(k>=4&&abs(delta)>clip*sqrt(variance[p]/(k-1)+origin.sigma*origin.sigma)){
                    rejected++;continue
                }
                val inv=1f/++weight[p]
                mean[4+p]+=delta*inv
                variance[p]+=delta*(l-mean[4+p])
                for(c in 0..2){
                    val i=4+n+3*p+c
                    mean[i]+=(get(4+n+3*q+c,3)+add[c]-mean[i])*inv
                }
            }
        }
        seconds+=exposure
        return LiveRGB(Frame(mean.copyOf()),++accepted,seconds,rejected,rms)
    }
}

// Only a single pending exposure is retained. Never delay the guide loop,
// replace the camera's raw frame, or submit a device command from this worker.
internal class ColorSession(private val rig:Rig){
    var shown by mutableStateOf<LiveRGB?>(null)
    var paused by mutableStateOf(false)
    var skipped by mutableIntStateOf(0)
    var message by mutableStateOf("")
    var saving by mutableStateOf(false)
    var monitor by mutableStateOf(true)
    var neutral by mutableStateOf(true)
    var clip by mutableDoubleStateOf(3.5)
    private var epoch=0L
    private var worker=false
    private var next:Pair<Frame,Double>?=null
    private var stack=ColorAverage()
    @Synchronized fun reset(){
        epoch++;next=null;stack=ColorAverage();shown=null;skipped=0;paused=false;message=""
    }
    @Synchronized fun offer(f:Frame,sec:Double,suspect:Boolean){
        if(paused||suspect){skipped++;return}
        if(next!=null)skipped++
        next=f to sec
        if(worker)return
        worker=true
        rig.scope.launch(Dispatchers.Default){
            while(isActive){
                val (id,acc,item)=synchronized(this@ColorSession){
                    val frame=next
                    if(frame==null){worker=false;return@launch}
                    next=null
                    Triple(epoch,stack,frame)
                }
                val result=runCatching {acc.push(item.first,item.second,clip)}
                synchronized(this@ColorSession){
                    if(epoch==id)result.onSuccess {shown=it;message=""}
                        .onFailure {skipped++;message="! RGB · "+it.message}
                }
            }
        }
    }
    fun save(){
        val s=shown?:return
        if(saving)return
        saving=true
        rig.scope.launch {
            val file=File(rig.dir,"LiveRGB-"+System.currentTimeMillis()+".fits")
            val tmp=File(file.path+".part")
            try{
                check(Native.snapshot(tmp.path,s.frame.data,s.count,s.seconds)&&!file.exists()&&tmp.renameTo(file))
                rig.refresh();message=file.name
            }catch(e:Exception){message="! FITS"}finally{tmp.delete();saving=false}
        }
    }
}
@Composable internal fun Rig.ColorControls(){
    val session=reduction.rgb
    if(!cfg.yes("liveColor")&&session.shown==null)return
    val snap=session.shown
    Section(tr("实时彩色  /  预览分辨率","LIVE RGB  /  PROXY"))
    if(snap!=null)Label("RGB × "+snap.count+"   "+snap.seconds.f(1)+" s   RMS "+snap.rms.f(2)+" px")
    Label(tr("跳过 ","Skipped ")+session.skipped+tr(" 张   剔除 ","   Clipped ")+(snap?.rejected?:0)+" px",dim)
    if(session.message.isNotEmpty())Label(session.message,accent,lines=3)
    Line {
        Key(tr("查看叠加","Show stack"),Modifier.weight(1f),session.monitor){session.monitor=!session.monitor}
        Key(tr("中和背景","Neutral sky"),Modifier.weight(1f),session.neutral){session.neutral=!session.neutral}
    }
    Line {
        Key(if(session.paused)tr("继续","Resume")else tr("暂停","Pause"),Modifier.weight(1f)){session.paused=!session.paused}
        Key(tr("重置","Reset"),Modifier.weight(1f)){session.reset()}
        Key("FITS",Modifier.weight(1f),enabled=snap!=null&&!session.saving){session.save()}
    }
    Line {
        for(s in listOf(2.5,3.5,5.0))Key("$s σ",Modifier.weight(1f),session.clip==s){session.clip=s}
    }
    Label(tr("计划页切换到照片查看。跳过的原片仍可在「处理本组」使用。","Open Image on Plan. Skipped originals remain available to Process sequence."),dim,lines=3)
}
