package sky.stratum

import java.io.File
import java.time.LocalDate
import org.json.JSONObject
import kotlin.math.abs

internal enum class FlatMode { AUTO, DARK_FLAT, BIAS, NONE }
internal const val DEFAULT_GAP = 0.5

// Measurements at a decimal boundary can subtract to just over the limit.
// Zero is the user's explicit exact-match mode.
internal fun withinTemperatureGap(delta: Double, limit: Double): Boolean =
    delta.isFinite() && delta >= 0.0 && (delta <= limit || (limit > 0.0 && delta - limit <= 1e-9))

private fun temperatureNote(delta: Double): String {
    val value = when {
        delta > 0 && delta < 0.001 -> "<0.001"
        else -> delta.f(3).trimEnd('0').trimEnd('.')
    }
    return "ΔT ${value}°C"
}

// Limit the entire spread, not just each adjacent pair. A broad matching
// tolerance never permits mixing a whole cooldown ramp into a single master.
internal fun List<Entry31>.calibrationBatches(gap:Double=DEFAULT_GAP):List<List<Entry31>> =
    groupBy{it.series()}.values.flatMap { rows ->
        if(rows.first().kind !in listOf(1,4) || rows.first().temp==null)listOf(rows)
        else {
            val batches=mutableListOf<MutableList<Entry31>>()
            for(row in rows.sortedBy{it.temp}){
                if(batches.isEmpty() || !withinTemperatureGap(row.temp!!-batches.last().first().temp!!, minOf(gap,DEFAULT_GAP)))
                    batches.add(mutableListOf())
                batches.last().add(row)
            }
            batches
        }
    }

internal data class Life(val bias:Int=12,val dark:Int=6,val gap:Double=DEFAULT_GAP,val strict:Boolean=false)
internal data class Master31(val file:File,val source:Entry31,val count:Int,val correction:String,val inputs:List<String>,val deps:List<String>,val method:Int,val problem:String?=null,
    val minTemp:Double?=source.temp,val maxTemp:Double?=source.temp)
internal data class Choice(val rows:List<Entry31>,val origin:String,val master:Master31?=null,val warnings:List<String> = emptyList(),val distance:Double=0.0){
    val first get()=rows.first()
    val key get()=master?.file?.name?:rows.first().id
}
internal data class CalPlan(val base:Entry31,val mode:FlatMode,val picks:Map<Int,Choice>,val options:Map<Int,List<Choice>>,
    val reasons:Map<Int,List<String>>,val blocked:Set<Int>,val enabled:Set<Int>,val checks:Map<File,Suitability>,val unavailable:Set<Int> = emptySet(),val allowLightBias:Boolean=true){
    val flat get()=picks[3]
    val makingFlat get()=base.kind==3||flat!=null&&flat?.master==null
    val flatUse get()=if(!makingFlat)flat?.master?.correction.orEmpty() else when(mode){
        FlatMode.NONE->"NONE"
        FlatMode.DARK_FLAT->"DARKFLAT"
        FlatMode.BIAS->"BIAS"
        FlatMode.AUTO->if(4 in picks)"DARKFLAT" else if(2 in picks)"BIAS" else "NONE"
    }
    val missing get()=when {
        !makingFlat -> emptySet()
        flatUse=="DARKFLAT" && 4 !in picks -> setOf(4)
        flatUse=="BIAS" && 2 !in picks -> setOf(2)
        else->emptySet()
    }
    val uncorrected get()=makingFlat&&mode==FlatMode.AUTO&&flatUse=="NONE"
    fun needs(k:Int)=k in enabled && when(k){
        1,3 -> base.kind==0
        2 -> base.kind==0&&allowLightBias&&1 !in picks || makingFlat&&(flatUse=="BIAS"||uncorrected)
        4 -> makingFlat&&(flatUse=="DARKFLAT"||uncorrected)
        else -> false
    }
}
internal fun String.numberKey()=toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString()?:trim()
internal fun ageWarning(e:Entry31,life:Life,today:LocalDate=LocalDate.now()):String?{
    if(e.taken<=0)return "DATE?"
    val start=LocalDate.parse(e.night)
    return when {
        e.kind==2&&!today.isBefore(start.plusMonths(life.bias.toLong()))->"RENEW"
        e.kind==2&&!today.isBefore(start.plusMonths((life.bias/2).coerceAtLeast(1).toLong()))->"REVIEW"
        e.kind==1&&e.cooling=="C"&&!today.isBefore(start.plusMonths(life.dark.toLong()))->"RENEW"
        e.kind==1&&e.cooling!="C"&&e.night!=observationNight(System.currentTimeMillis())->"NIGHT"
        else->null
    }
}
internal data class Suitability(val errors:List<String>,val warnings:List<String>)
internal fun suitability(e:Entry31,b:Entry31,life:Life):Suitability{
    val bad=mutableListOf<String>()
    val notes=mutableListOf<String>()
    fun same(key:String,x:String,y:String,required:Boolean=true){
        if(x.isBlank()||y.isBlank()){if(required)notes+="$key?"}
        else if(x!=y)bad+="$key $x ≠ $y"
    }
    same("ID",e.device,b.device)
    same("CAM",e.camera,b.camera)
    same("FORMAT",e.sensorFormat.trim().uppercase(),b.sensorFormat.trim().uppercase(),
        e.sensorFormat.isNotBlank()||b.sensorFormat.isNotBlank())
    same("SIZE",e.shape,b.shape)
    same("BIN",e.bin,b.bin)
    same("ROI",e.roi,b.roi)
    same("CFA",e.cfa,b.cfa)
    if(e.iso!=b.iso&&e.gain.isNotBlank()&&b.gain.isNotBlank())bad+="ISO/Gain"
    same(if(e.iso)"ISO" else "Gain",e.gain.numberKey(),b.gain.numberKey())
    same("Offset",e.offset.numberKey(),b.offset.numberKey())
    if(e.kind in listOf(1,4)){
        if(e.exposure<=0||b.exposure<=0)notes+="EXP?" else if(e.exposure!=b.exposure)bad+="EXP ${e.exposure} ≠ ${b.exposure}"
        same("COOL",e.cooling,b.cooling)
        if(e.cooling!="C"||b.cooling!="C"){
            if(e.night!=b.night||e.taken<=0||b.taken<=0)bad+="NIGHT"
            notes+="TEMP!"
        }
        if(e.temp==null||b.temp==null)notes+="TEMP?"
        else if(e.temp!=b.temp){
            val delta=abs(e.temp-b.temp)
            if(withinTemperatureGap(delta,life.gap))notes+=temperatureNote(delta) else bad+=temperatureNote(delta)
        }
        if(life.strict&&notes.any{it=="TEMP?"||it=="Offset?"})bad+="TEMP / Offset"
    }
    if(e.kind==3){
        same("FILTER",e.filter,b.filter)
        same("OPTICS",e.optical,b.optical)
        if(e.angle==null||b.angle==null)notes+="PA?" else if(e.angle!=b.angle)bad+="PA ${e.angle} ≠ ${b.angle}"
        if(e.night!=b.night)notes+="NIGHT"
        notes+="DUST"
    }
    ageWarning(e,life)?.let{notes+=it}
    return Suitability(bad,notes)
}

internal fun resolve31(base:Entry31,mode:FlatMode,selected:List<Entry31>,archive:List<Entry31>,
    masters:List<Master31>,life:Life=Life(),disabled:Set<Int> = emptySet(),overrides:Map<Int,String> = emptyMap(),lightTemps:List<Double?> = emptyList(),flatTemps:List<Double?> = emptyList(),allowLightBias:Boolean=true):CalPlan{
    val unavailable=mutableSetOf<Int>()
    val checks=mutableMapOf<File,Suitability>()
    val options=mutableMapOf<Int,List<Choice>>()
    val failures=mutableMapOf<Int,List<String>>()
    val used=mutableMapOf<Int,Choice>()
    val ids=selected.map{it.id}.toSet()
    fun find(k:Int,target:Entry31){
        if(k in disabled)return
        val reasons=linkedSetOf<String>()
        val fits=mutableListOf<Choice>()
        val temps=when(k){
            1 -> lightTemps.ifEmpty { listOf(target.temp) }
            4 -> if(base.kind==3)flatTemps.ifEmpty{listOf(target.temp)}
                 else used[3]?.rows?.map{it.temp}?:listOf(target.temp)
            else -> emptyList()
        }
        val known=temps.filterNotNull()
        val bounds=listOfNotNull(known.minOrNull(),known.maxOrNull()).distinct()
        fun deviation(t:Double)=bounds.maxOfOrNull{abs(t-it)}?:0.0
        fun candidate(group:List<Entry31>,origin:String,m:Master31?=null){
            val errors=linkedSetOf<String>()
            val notes=linkedSetOf<String>()
            for(row in group){
                val check=suitability(row,target,life)
                errors+=check.errors
                notes+=check.warnings
            }
            var distance=0.0
            if(k==1 || k==4){
                val readings=if(m==null)group.mapNotNull{it.temp} else listOfNotNull(m.minTemp,m.maxTemp)
                if(m!=null && readings.size==2){
                    val span=readings.last()-readings.first()
                    if(!withinTemperatureGap(span,minOf(DEFAULT_GAP,life.gap)) || m.source.temp?.let{it !in readings.first()..readings.last()}==true)
                        errors+=temperatureNote(span)
                }
                if(known.size!=temps.size || readings.isEmpty()){
                    notes+="TEMP?"
                    if(life.strict)errors+="TEMP / Offset"
                }
                distance=readings.maxOfOrNull(::deviation)?:Double.POSITIVE_INFINITY
                if(distance.isFinite() && distance>0){
                    if(withinTemperatureGap(distance,life.gap))notes+=temperatureNote(distance) else errors+=temperatureNote(distance)
                }
            }
            if(m!=null){
                m.problem?.let { errors+=it }
                if(m.inputs.isEmpty())notes+="LEGACY?"
                if(k==3){
                    val expected=when(mode){FlatMode.AUTO->null;FlatMode.BIAS->"BIAS";FlatMode.NONE->"NONE";FlatMode.DARK_FLAT->"DARKFLAT"}
                    if(expected!=null&&m.correction!=expected)errors+="FLAT · "+m.correction+" ≠ "+expected
                    if(m.correction in listOf("NONE","?"))notes+="FLAT?"
                }
                checks[m.file]=Suitability(errors.toList(),notes.toList())
            }
            if(errors.isNotEmpty()){reasons.addAll(errors);return}
            fits+=Choice(group,origin,m,notes.toList(),distance)
        }
        fun batches(rows:List<Entry31>,origin:String){
            rows.filter{it.kind==k&&it.mark>=0&&!it.review}.filter { row ->
                val delta=row.temp?.let(::deviation)?:0.0
                val accepted=withinTemperatureGap(delta,life.gap)
                if(!accepted)reasons+=temperatureNote(delta)
                accepted
            }.calibrationBatches(life.gap)
                .forEach{candidate(it.sortedBy{r->r.taken},origin)}
        }
        batches(selected,"SELECT")
        masters.filter{it.source.kind==k}.forEach{candidate(listOf(it.source),"MASTER",it)}
        batches(archive.filterNot{it.id in ids||it.product()},"LIB")
        val sorted=fits.sortedWith(compareBy<Choice>{when(it.origin){"SELECT"->0;"MASTER"->1;else->2}}
            .thenBy{it.distance}
            .thenBy{it.warnings.size}.thenBy{if(it.first.night==target.night)0 else 1}.thenByDescending{it.master?.file?.lastModified()?:it.first.taken}.thenByDescending{it.rows.size})
        options[k]=sorted
        failures[k]=reasons.take(4)
        val pinned=overrides[k]
        val best=if(pinned==null)sorted.firstOrNull() else sorted.find{it.key==pinned}
        if(pinned!=null && best==null)unavailable+=k
        if(best!=null)used[k]=best
    }
    if(base.kind==0){find(1,base);find(3,base)}
    val flat=if(base.kind==3)base else used[3]?.takeIf{it.master==null}?.first
    if(flat!=null&&mode in listOf(FlatMode.AUTO,FlatMode.DARK_FLAT))find(4,flat)
    if(base.kind==0&&allowLightBias&&1 !in used || flat!=null&&(mode==FlatMode.BIAS||mode==FlatMode.AUTO&&4 !in used))find(2,flat?:base)
    return CalPlan(base,mode,used,options,failures,disabled,(1..4).toSet()-disabled,checks,unavailable,allowLightBias)
}

internal fun Shot.entry(index:Map<String,Entry31>,snap:JSONObject?=null):Entry31{
    val e=index[id]
    val a=snap?:if(context31.isNotBlank()) JSONObject(context31) else JSONObject()
    val time=a.optLong("taken",e?.taken?:photo.time)
    return Entry31(id,photo.name,photo.time,photo.bytes,photo.uri?.toString().orEmpty(),time,observationNight(time),target,kind,seconds,
        meta[10].ifBlank{a.optString("filter",e?.filter.orEmpty())},camera,a.optString("device",e?.device.orEmpty()),
        a.optString("cooling",e?.cooling.orEmpty()),meta[8].ifBlank{a.optString("gain",e?.gain.orEmpty())},
        offset.ifBlank{a.optString("offset",e?.offset.orEmpty())},degrees?:a.optString("temp").toDoubleOrNull()?:e?.temp,
        a.optString("setpoint",e?.setpoint.orEmpty()),meta.take(3).joinToString("×"),meta[11],meta[12],
        if(cfa.isEmpty())"MONO" else cfa,a.optString("optical",e?.optical.orEmpty()),
        a.optString("angle").toDoubleOrNull()?:e?.angle,e?.mark?:0,a.optBoolean("iso",e?.iso?:false),needsReview(guide),a.optString("sensorFormat").ifBlank{e?.sensorFormat.orEmpty()})
}


internal fun Archive.life():Life {
    revision
    return Life(setting("biasMonths").toIntOrNull()?:12,setting("darkMonths").toIntOrNull()?:6)
}
internal fun Archive.mode(e:Entry31):FlatMode{
    revision
    return FlatMode.entries.find {it.name==setting("mode."+e.device.ifBlank{e.camera})}?:FlatMode.AUTO
}
internal fun DeepProject.plan31(s:Shot,forced:FlatMode?=null,script:ProcessingRecipe?=null):CalPlan {
    val index=rig.archive.entries
    val base=s.entry(index)
    val allIds=all.map{it.id}.toSet()
    return resolve31(base,script?.requiredMode?:forced?:flatOverride?:rig.archive.mode(base),all.filter{it.selected&&it.kind!=0}.map{it.entry(index)},
        index.values.filterNot{it.id in allIds},catalog.filterNot{rig.cfg.yes("skipMaster."+it.file.name)},
        rig.archive.life().copy(gap=temperatureLimit,strict=requireThermal),disabled+script?.excluded.orEmpty(),preferences31,
        if(s.kind==0)chosen.map{it.degrees} else emptyList(),
        if(s.kind==3)chosen.map{it.degrees} else emptyList(),
        allowLightBias=script?.scriptedLights!=true||script.biasForLight)
}
