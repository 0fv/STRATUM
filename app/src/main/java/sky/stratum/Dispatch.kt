package sky.stratum

// Keep explicit priority ahead of all automatic choices. Rank only light
// targets that use mount control. Never move a flat or dark out of order.
internal fun Step.slackMs(now:Long,extra:Double):Long {
    val end=recipe()["stopAt"].takeIf{it.isNotBlank()}?.let {scheduleTime(it)}?:return Long.MAX_VALUE
    return end-now-estimateMs(this,extra)
}
internal fun List<Step>.dispatch(cfg:Settings,now:Long):Step? {
    val first=firstOrNull()?:return null
    if(!cfg.yes("optimizeNight") || !first.enabled(cfg,"goto"))return first
    val candidates=takeWhile {it.priority==first.priority && it.enabled(cfg,"goto")}
    if(candidates.size<2)return first
    val site=cfg.limits()
    val moon=solarSystem(now)[3]
    val extra=cfg["readout"].toDoubleOrNull()?.takeIf {it in 0.0..600.0}?:0.0
    fun score(s:Step):Double {
        val t=s.target()
        val alt=t.date(now).alt(site.lat,site.lon,now)
        val later=t.date(now+3600000).alt(site.lat,site.lon,now+3600000)
        return alt+1.5*(alt-later)+.1*t.distance(moon)
    }
    return candidates.minWithOrNull(compareBy<Step> {it.slackMs(now,extra).coerceIn(0L,7200000L)/300000L}.thenByDescending(::score).thenBy {it.id})
}

internal fun Step.darkFlatPairs(measured:List<Double>):List<Step>{
    require(recipe().frame=="FLAT" && measured.isNotEmpty() && measured.all {it in .001..86400.0})
    val settings=recipe().values.filterKeys {it in setOf("iso","gain","offset","temp","bin","roi","transfer","encoding","sensorFormat")}+
        mapOf("frameType" to "DARK","darkFlat" to "1")
    return measured.groupingBy {it}.eachCount().flatMap {(t,n)->
        val batch=if(n>9999)mapOf("pairBatch" to java.util.UUID.randomUUID().toString()) else emptyMap()
        (0 until n step 9999).map {start->Step(name=name,ra=ra,dec=dec,seconds=t,total=minOf(9999,n-start),filter=0,settings=Recipe(settings+batch).pack())}
    }
}

internal enum class Lighting { SKY, COVERED, FLAT }
internal fun Step.lighting()=when(recipe().frame){
    "LIGHT"->Lighting.SKY
    "FLAT"->Lighting.FLAT
    else->Lighting.COVERED
}
internal fun Rig.lightInstruction(light:Lighting)=when(light){
    Lighting.SKY -> tr("亮场 · 确认镜盖已打开、平场灯已关闭","Lights · open cover and turn off flat light")
    Lighting.FLAT -> tr("平场 · 确认平场照明就绪","Flats · check illumination")
    Lighting.COVERED -> tr("暗场或偏置 · 确认已遮光、平场灯已关闭","Darks or bias · cover optics and switch off lamp")
}
internal fun Step.sameLightSeries(next:Step?)=next!=null && recipe().light && next.recipe().light &&
    target()==next.target() && (id==next.id || (recipe()["series"].isNotBlank() && recipe()["series"]==next.recipe()["series"]))
internal fun Step.passPart():Step {
    val left=minOf(passEnd(),planned()?:Int.MAX_VALUE)-done
    return copy(total=left,done=0,settings=recipe().values.filterKeys {it!="cycles"}.entries.joinToString(";"){it.key+"="+it.value})
}
