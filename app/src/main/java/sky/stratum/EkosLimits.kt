package sky.stratum

// ESQ distances are arcseconds, while both guide engines report pixels.
internal class GuideLimits(private val start:Double?,private val during:Double?) {
    @Volatile var exceeded=false
        private set
    @Volatile private var settled=0
    val startReady get()=start==null || settled>=3
    fun reset(){exceeded=false}
    fun sample(pixels:Double,scale:Double):Boolean {
        if(!scale.isFinite() || scale<=0 || !pixels.isFinite()){
            settled=0
            exceeded=true
            return false
        }
        val arcsec=pixels*scale
        // A start-only threshold must not reject a frame already in progress.
        settled=if(start!=null && arcsec<=start)(settled+1).coerceAtMost(3) else 0
        if(during==null || arcsec<=during)return true
        exceeded=true
        return false
    }
}
// An explicit ESL pipeline is an authorization boundary. Never add device actions.
internal fun Recipe.conflictingLimits():Set<String> = values.keys.filterTo(mutableSetOf()){ key->
    key in ekosLimitFields && !requested(if(key.startsWith("Guide"))"autoGuide" else "autoFocus")
}
internal fun Step.withoutConflictingLimits():Step {
    val r=recipe()
    return copy(settings=Recipe(r.values-r.conflictingLimits()).pack())
}
internal fun Recipe.guideLimits():GuideLimits? {
    val start=number("GuideStartDeviation")
    val during=number("GuideDeviation")
    return if(start==null&&during==null)null else GuideLimits(start,during)
}

internal fun Recipe.focusPolicy(c:Settings)=FocusPolicy(
    number("RefocusEveryN")?:c.optional("focusMinutes"),
    number("RefocusOnTemperatureDelta")?:c.optional("focusTemp"),c.optional("focusHfr"))

internal class EkosHfr(private val r:Recipe){
    private val verified=mutableListOf<Double>()
    private var frames=0
    fun focused(hfr:Double){
        verified+=hfr
        frames=0
    }
    fun due(hfr:Double?):Boolean{
        if(++frames<r["HFRCheckFrames"].toInt())return false
        frames=0
        if(hfr==null || !hfr.isFinite() || hfr<=0)return true
        if(r["HFRCheckAlgorithm"]=="1")return hfr>r.number("HFRDeviation")!!
        val base=if(r["HFRCheckAlgorithm"]=="0")verified.last() else {
            val sorted=verified.sorted()
            (sorted[(sorted.size-1)/2]+sorted[sorted.size/2])/2
        }
        return hfr>base*(1+r.number("HFRCheckThreshold")!!/100)
    }
}
