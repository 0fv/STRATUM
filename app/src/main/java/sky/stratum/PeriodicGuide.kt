package sky.stratum

import kotlin.math.*

// Fixed worm period. Integrate pulse-corrected differences by phase, then fit
// just the fundamental drift rate. No estimate transfers between guide runs.
class PeriodicGuide(seconds:Double) {
    private val period=(seconds.also { require(it in 60.0..1800.0) }*1000).roundToLong()
    private val bins=16
    private val rate=DoubleArray(bins)
    private val time=DoubleArray(bins)
    private var previous:Pair<Double,Double>?=null
    private var model:Pair<Double,Double>?=null
    private var first=-1L
    private var last=-1L
    private var cycle=0L
    private var error=0.0
    val ready get()=model!=null
    fun reset() {
        first=-1;last=-1;cycle=0;previous=null;model=null
        rate.fill(0.0);time.fill(0.0)
    }
    private fun fit():Pair<Double,Double>? {
        if(time.any { it < period*.45/bins })return null
        val samples=DoubleArray(bins) { rate[it]/time[it] }
        val dc=samples.average()
        var x=0.0;var y=0.0;var power=0.0
        for(i in samples.indices) {
            val v=samples[i]-dc
            val phase=2*PI*(i+.5)/bins
            x+=v*cos(phase);y+=v*sin(phase);power+=v*v
        }
        x*=2.0/bins;y*=2.0/bins
        val amplitude=hypot(x,y)
        if(amplitude !in .001..0.4 || amplitude*amplitude*bins < 1.3*power)return null
        return x to y
    }
    fun estimate(now:Long,value:Double,priorPulse:Int):Double {
        val interval=now-last
        val drift=value-error-priorPulse
        if(last<0 || interval !in 100..minOf(10000,period/24) || abs(drift)>.6*interval) {
            reset();first=now;last=now;error=value
            return value
        }
        error=value;last=now
        val t=now-first-interval/2
        if(t/period!=cycle) {
            val old=previous
            val new=fit()
            model=if(old!=null && new!=null &&
                hypot(old.first-new.first,old.second-new.second)<.35*hypot(old.first,old.second))
                (old.first+new.first)/2 to (old.second+new.second)/2 else null
            previous=new;cycle=t/period
            rate.fill(0.0);time.fill(0.0)
        }
        val bin=((t%period)*bins/period).toInt()
        rate[bin]+=drift;time[bin]+=interval.toDouble()
        val (x,y)=model?:return value
        if(abs(value)<25)return value
        val next=2*PI*((now-first+interval/2)%period)/period
        val bound=minOf(80.0,.2*abs(value))
        return value+(.5*interval*(x*cos(next)+y*sin(next))).coerceIn(-bound,bound)
    }
}
