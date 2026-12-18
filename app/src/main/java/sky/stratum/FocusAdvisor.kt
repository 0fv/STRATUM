package sky.stratum

import kotlin.math.*

internal data class FocusAdvice(val fit:FocusFit?,val best:Double,val contrast:Double,val suggested:Int) {
    fun verified(hfr:Double)=fit!=null && hfr.isFinite() && hfr>0 && hfr<=best*1.20+.1
}

internal fun adviseFocus(points:List<Pair<Int,Double>>,step:Int):FocusAdvice {
    require(points.size>=5 && points.all {it.second>0 && it.second.isFinite()})
    val sorted=points.sortedBy {it.first}
    val best=sorted.minOf {it.second}
    val contrast=min(sorted.first().second,sorted.last().second)/best
    val fit=runCatching {focusFit(sorted)}.getOrNull()?.takeIf { it.r2>=.65 && contrast>=1.08 }
    val scale=when {contrast<1.15->1.4;contrast>3->.75;else->1.0}
    return FocusAdvice(fit,best,contrast,(step*scale).roundToInt().coerceAtLeast(1))
}

// A temperature prediction is a scan centre only, never accepted as a measurement.
internal fun predictedFocus(start:Int,step:Int,previous:Int?,then:Double?,now:Double?,slope:Double?):Int {
    if(previous==null || then==null || now==null || slope==null || abs(previous.toLong()-start)>3L*step)return start
    val estimate=previous+slope*(now-then)
    return if(estimate.isFinite())estimate.coerceIn(start-2.0*step,start+2.0*step).roundToInt() else start
}

internal fun Frame.focusStars():List<Star>{
    val candidates=stars.filter {it.hfr.isFinite()&&it.hfr>0 && it.flux.isFinite() && it.flux>0}
    val isolated=candidates.filter {a->candidates.none {b->a!==b && (a-b).len<max(6.0,2*a.hfr/bin)}}
    return (if(isolated.size>=3)isolated else candidates).take(30)
}
