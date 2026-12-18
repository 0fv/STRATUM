package sky.stratum

import kotlin.math.*

// Fit a sinusoid to pulse-corrected RA velocity. Keep this independent
// from the control loop. No automatic changes to pulse or mount settings.
internal data class PeriodHint(val seconds:Double,val explained:Double)
internal class GuideAdvisor {
    private val trace=ArrayDeque<Pair<Double,Double>>()
    private var last=0L
    private var previous=0.0
    private var start=0L
    @Volatile var generation=0L
        private set
    fun clear(){last=0L;trace.clear();generation++}
    fun snapshot()=GuideAdvisor().also {it.trace.addAll(trace);it.generation=generation}
    fun add(now:Long,error:Double,pulse:Int){
        val dt=now-last
        val residual=error-previous-pulse
        if(last==0L||dt !in 100..10000||!error.isFinite()||abs(residual)>.6*dt){
            clear();start=now
        }else{
            trace.addLast((now-start-.5*dt)/1000.0 to residual/dt)
            while(trace.size>7200 || trace.last().first-trace.first().first>5700.0)trace.removeFirst()
        }
        last=now;previous=error
    }
    fun estimate():PeriodHint?{
        if(trace.size<80)return null
        val span=trace.last().first-trace.first().first
        if(span<180)return null
        val stride=max(1,trace.size/900)
        val sample=trace.filterIndexed {i,_->i%stride==0}
        val count=sample.size.toDouble()
        val mean=sample.sumOf {it.second}/count
        val power=sample.sumOf {(it.second-mean).pow(2)}
        if(power<1e-8)return null
        var best=PeriodHint(0.0,0.0)
        fun fit(seconds:Double){
            if(seconds !in 60.0..1800.0)return
            var sy=0.0;var cy=0.0;var s=0.0;var c=0.0
            var ss=0.0;var cc=0.0;var sc=0.0
            val omega=2*PI/seconds
            for((t,y) in sample){
                val a=sin(omega*t);val b=cos(omega*t)
                sy+=(y-mean)*a;cy+=(y-mean)*b
                ss+=a*a;cc+=b*b;sc+=a*b;s+=a;c+=b
            }
            ss-=s*s/count;cc-=c*c/count;sc-=s*c/count
            val det=ss*cc-sc*sc
            if(det<=1e-8)return
            val score=(cc*sy*sy+ss*cy*cy-2*sc*sy*cy)/(det*power)
            if(score>best.explained)best=PeriodHint(seconds,min(1.0,score))
        }
        for(index in 36..ceil(span/5).toInt())fit(12*span/index)
        if(best.seconds>0){
            val peak=span/best.seconds
            for(i in -12..12)fit(span/(peak+i/144.0))
        }
        return best.takeIf {it.explained>=.4}
    }
}
