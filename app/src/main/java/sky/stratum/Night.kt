package sky.stratum

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.*

val bodies = listOf("Sun","Mercury","Venus","Moon","Mars","Jupiter","Saturn","Uranus","Neptune")
val bodiesZh = listOf("太阳","水星","金星","月球","火星","木星","土星","天王星","海王星")

fun solarSystem(ms: Long): List<Target> {
    val points = requireNotNull(Native.solar(jd(ms))) { "ERFA · date" }
    return bodies.mapIndexed { i, name -> Target(name, points[2*i], points[2*i+1], bodiesZh[i]) }
}

fun Target.direction() = Ray(cos(ra*rad)*cos(dec*rad),sin(ra*rad)*cos(dec*rad),sin(dec*rad))
fun Target.distance(other: Target) = direction().angle(other.direction())

// Gnomonic coordinates. East is left on a north-up chart.
class Chart(val center: Target) {
    internal val z = center.direction()
    internal val east = Ray(-sin(center.ra*rad),cos(center.ra*rad),0.0)
    internal val north = z cross east
    fun offset(x: Double, y: Double, name: String): Target {
        val p = (z + east*x + north*y).unit()
        return Target(name,(atan2(p.y,p.x)/rad).mod(360.0),p.alt)
    }
    fun project(t: Target): Pair<Double,Double>? {
        val p = t.direction()
        val w = z dot p
        if (w <= 1e-5) return null
        return (p dot east)/w to (p dot north)/w
    }
}

data class LayoutGrid(val cols:Int, val rows:Int, val overlap:Double, val pa:Double,
                      val width:Double, val height:Double) {
    init {
        require(cols in 1..9 && rows in 1..9 && overlap in 0.0..80.0 && pa in -360.0..360.0) { "Grid · 1–9 / 0–80%" }
        require(width in 0.001..45.0 && height in 0.001..45.0) { "FOV" }
    }
    val w = 2*tan(width*rad/2)
    val h = 2*tan(height*rad/2)
    fun rotate(x:Double,y:Double) = Pair(x*cos(pa*rad)+y*sin(pa*rad), y*cos(pa*rad)-x*sin(pa*rad))
    fun tiles(t:Target):List<Target> {
        val chart = Chart(t)
        return List(rows*cols) { i ->
            val row=i/cols
            val col=if(row%2==0) i%cols else cols-1-i%cols
            val (x,y)=rotate(((cols-1)*.5-col)*w*(1-overlap/100),((rows-1)*.5-row)*h*(1-overlap/100))
            require(hypot(x,y)<.55) { "Grid > 29°" }
            chart.offset(x,y,t.name+" R"+(row+1)+"C"+(col+1))
        }
    }
}

fun Settings.grid()=LayoutGrid(get("gridX").toInt(),get("gridY").toInt(),num("overlap"),num("gridPA"),
    num("width")*num("scale")/3600,num("height")*num("scale")/3600)

val fields = listOf("frameType","iso","gain","offset","temp","bin","roi","gap","after","before","altFloor","sunMax","moonMin","angle","flatADU","focusPos",
    "skyPA","moonMax","startAt","stopAt","cycles","ditherN","flatTol","skyFlat","darkFlat","transfer","encoding")
val importFields=listOf("pairBatch","series","pipeline","maskRequired","pair","sensorFormat")+ekosLimitFields
val types = listOf("LIGHT","DARK","BIAS","FLAT")
data class Recipe(val values:Map<String,String>) {
    operator fun get(key:String) = values[key].orEmpty()
    val frame get() = this["frameType"].ifEmpty { "LIGHT" }
    val light get() = frame=="LIGHT"
    val kind get()=if(this["darkFlat"]=="1")"DARKFLAT" else frame
    fun upload(c:Settings)=values["transfer"]?:c["upload"]
    fun format(c:Settings)=values["encoding"]?:c["captureFormat"]
    fun number(key:String) = values[key]?.toDouble()
    val roi get()=values["roi"]?.split(",")?.map { it.toInt() }
    fun pack() = (fields+importFields).filter { it in values }.joinToString(";") { it+"="+values[it] }
    fun summary() = (fields+importFields).mapNotNull { k ->
        val v = values[k] ?: return@mapNotNull null
        when(k) {
            "frameType" -> v
            "sensorFormat" -> "Format $v"
            "series","pairBatch" -> null
            "pair" -> "Ⅱ "+v.companionName()
            "pipeline" -> "Ekos "+v
            "maskRequired" -> "HORIZON"
            "ditherN" -> "DITH $v"
            "GuideDeviation" -> "GUIDE ≤ $v″"
            "GuideStartDeviation" -> "START ≤ $v″"
            "RefocusEveryN" -> "AF $v min"
            "RefocusOnTemperatureDelta" -> "AF Δ$v°C"
            "RefocusOnMeridianFlip" -> "AF FLIP"
            "HFRCheckAlgorithm" -> "HFR "+when(v){
                "1"->this["HFRDeviation"]+" px"
                "2"->"median +"+this["HFRCheckThreshold"]+"%"
                else->"AF +"+this["HFRCheckThreshold"]+"%"
            }+" / "+this["HFRCheckFrames"]
            in ekosHfrFields -> null
            "moonMax" -> "☾ ≤$v°"
            "skyPA" -> "PA $v°"
            "startAt" -> "≥"+displayScheduleTime(v)
            "stopAt" -> "≤"+displayScheduleTime(v)
            "cycles" -> if(v=="0")"↻ ∞" else "↻ $v"
            "iso" -> "ISO $v"
            "gain" -> "G$v"
            "offset" -> "O$v"
            "temp" -> "$v°C"
            "bin" -> "BIN $v"
            "gap" -> "+${v}s"
            "after" -> "≥$v"
            "before" -> "<$v"
            "moonMin" -> "☾ ≥$v°"
            "sunMax" -> "☉ ≤$v°"
            "altFloor" -> "ALT ≥$v°"
            "angle" -> "ROT $v°"
            "flatADU" -> "ADU $v"
            "flatTol" -> "±$v ADU"
            "skyFlat" -> "Sky Flat"
            "darkFlat" -> "Dark Flat"
            "transfer","encoding" -> v
            "focusPos" -> "AF $v"
            else -> v
        }
    }.joinToString("  ")
    init {
        require(values.keys.all { it in fields || it in importFields } && frame in types) { "Frame" }
        require("iso" !in values || "gain" !in values) { "ISO / Gain" }
        for ((key,v) in values) {
            val n = v.toDoubleOrNull()?.takeIf { it.isFinite() }
            require(when(key){
                "GuideDeviation","GuideStartDeviation","RefocusOnTemperatureDelta" -> n!=null && n>0 && n<=1e6
                "RefocusEveryN","HFRCheckFrames" -> v.toIntOrNull() in 1..1000000
                "RefocusOnMeridianFlip" -> v=="1"
                "HFRCheckAlgorithm" -> v in setOf("0","1","2")
                "HFRDeviation","HFRCheckThreshold" -> n!=null && n in 0.0..1e6
                "sensorFormat" -> v.length in 1..100 && v.none{it.isISOControl() || it==';'}
                "frameType" -> v in types
                "iso" -> validIso(v)
                "series","pairBatch" -> v.matches(Regex("[0-9a-f-]{36}"))
                "pipeline" -> v=="None" || v.split(',').all { it in taskNames.values }
                "pair" -> light && v.length in 10..4096 && v.matches(Regex("[a-zA-Z0-9_.-]+")) && v.count {it=='.'}==9 && runCatching {v.companionName().isNotBlank()}.getOrDefault(false)
                "maskRequired" -> v=="1"
                "moonMax" -> light && n!=null && n in -90.0..90.0
                "skyPA" -> light && n!=null && n in -360.0..360.0 && "angle" !in values
                "startAt","stopAt" -> runCatching { scheduleTime(v) }.isSuccess
                "cycles","ditherN" -> v.toIntOrNull() in 0..9999

                "after","before" -> v.length==5 && runCatching { LocalTime.parse(v) }.isSuccess
                "roi" -> runCatching {
                    val b=roi!!
                    b.size==4 && b.all { it in 0..200000 } && b[2]>0 && b[3]>0
                }.getOrDefault(false)
                "bin" -> v.toIntOrNull() in 1..32
                "focusPos" -> light && v.toIntOrNull() in 0..Int.MAX_VALUE
                "gap" -> n!=null && n in 0.0..3600.0
                "sunMax" -> light && n!=null && n in -90.0..0.0
                "moonMin" -> light && n!=null && n in 0.0..180.0
                "altFloor" -> light && n!=null && n in 0.0..90.0
                "angle" -> light && n!=null && n in 0.0..360.0
                "flatTol" -> frame=="FLAT" && "flatADU" in values && n!=null && n>0 && n<=65535
                "skyFlat" -> frame=="FLAT" && "flatADU" in values && v=="1"
                "darkFlat" -> frame=="DARK" && v=="1"
                "transfer" -> v in listOf("CLIENT","LOCAL","BOTH")
                "encoding" -> v in listOf("FITS","RAW")
                "flatADU" -> frame=="FLAT" && n!=null && n in 1.0..65534.0
                else -> n!=null && abs(n)<1e8 && v.length<=25
            }) { "Invalid · $key" }
        }
        if(ekosHfrFields.any{it in values}){
            require(ekosHfrFields.all{it in values} && (this["HFRCheckAlgorithm"]!="1" || number("HFRDeviation")!!>0)){"HFRCheck"}
        }
        if("startAt" in values && "stopAt" in values)require(scheduleTime(this["startAt"])<scheduleTime(this["stopAt"])) { "Start ≥ End" }
        require(this["after"].isEmpty() || this["after"]!=this["before"]) { "HH:mm" }
    }
    companion object {
        fun parse(raw:String)=Recipe(if(raw.isEmpty()) emptyMap() else raw.split(";").associate {
            require('=' in it)
            it.substringBefore('=') to it.substringAfter('=')
        })
    }
}

fun Step.recipe()=Recipe.parse(settings)
fun CaptureFields.draft(t:Target):Step {
    val seconds = num("exp").also { require(it in .001..86400.0) { "Exposure" } }
    val total = get("count").toInt().also { require(it in 1..9999) { "Count" } }
    val filter = get("slot").ifEmpty{"0"}.toInt().also { require(it in 0..999) { "Filter" } }
    val priority = get("rank").ifBlank{"0"}.toInt().also { require(it in 0..99) { "0–99" } }
    val retained=if(this is JobDraft)source.recipe().values.filterKeys {
        it=="sensorFormat" || it in ekosLimitFields && get("frameType")=="LIGHT"
    } else emptyMap()
    val recipe=Recipe(fields.associateWith { get(it).trim().replace('，',',') }.filterValues { it.isNotEmpty() }+retained)
    return Step(name=t.name,ra=t.ra,dec=t.dec,seconds=seconds,total=total,filter=filter,
        settings=recipe.pack(),priority=priority)
}

fun withinWindow(start:String,end:String,at:LocalTime):Boolean {
    val a=if(start.isBlank()) LocalTime.MIN else LocalTime.parse(start)
    val b=if(end.isBlank()) null else LocalTime.parse(end)
    return when {
        b==null -> at>=a
        a>b -> at>=a || at<b
        else -> at>=a && at<b
    }
}

data class Limits(val lat:Double,val lon:Double,val min:Double,val max:Double,val hour:Double?,val mask:List<Double>) {
    init {
        require(lat in -90.0..90.0 && lon in -180.0..180.0) { "GPS" }
        require(min in 0.0..90.0 && max in min..90.0 && max>min && (hour==null || hour in 0.01..12.0)) { "ALT · HA" }
        require(mask.isEmpty() || (mask.size==8 && mask.all { it in 0.0..90.0 })) { "N NE E SE S SW W NW" }
    }
    fun floor(az:Double):Double {
        if(mask.isEmpty())return min
        val i=az.mod(360.0)/45
        val k=i.toInt().coerceAtMost(7)
        return maxOf(min,mask[k]+(mask[(k+1)%8]-mask[k])*(i-k))
    }
    fun reject(eod:Target,time:Long):String? {
        val p=eod.horizontal(lat,lon,time)
        if(p.alt !in floor(p.az)..max) return "ALT "+p.alt.f(1)+"°"
        if(hour!=null && abs(eod.ha(lon,time))>hour*15) return "HA"
        return null
    }
}
fun Settings.optional(key:String) = if(get(key).isBlank())null else num(key)
fun Settings.limits()=limitsAt(num("lat"),num("lon"))
internal fun Settings.limitsAt(lat:Double, lon:Double)=Limits(lat,lon,num("minAlt"),num("maxAlt"),optional("haLimit"),
    get("horizon").trim().takeIf { it.isNotBlank() }?.split(Regex("[,， ]+"))?.map { it.toDouble() }.orEmpty())

// Validate at both ends and every few minutes across long exposures.
fun Step.blocked(c:Settings,go:Boolean,now:Long=System.currentTimeMillis()):String? {
    val r=recipe()
    if("startAt" in r.values && now<scheduleTime(r["startAt"]))return "START · "+displayScheduleTime(r["startAt"])
    if(expired(now))return "END"
    val from=r["after"]; val until=r["before"]
    val timeGate=from.isNotEmpty() || until.isNotEmpty()
    val skyGate=listOf("sunMax","moonMin","moonMax","altFloor","maskRequired").any { r[it].isNotEmpty() }
    if(skyGate) require(go) { "GoTo · ALT / ☉ / ☾" }
    val site=if(go && r.light)c.limits() else null
    if("maskRequired" in r.values)require(site!=null && site.mask.size==8) { "HORIZON · 8" }
    if(!timeGate && site==null)return null
    val n=ceil(seconds/if(timeGate) 60 else 300).toInt()
    for(i in 0..n) {
        val at=now+(seconds*1000*i/n).toLong()
        if(timeGate && !withinWindow(from,until,Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalTime()))return "HH:mm"
        if(site==null)continue
        val u=target().date(at)
        site.reject(u,at)?.let { return it }
        if(u.alt(site.lat,site.lon,at)<(r.number("altFloor")?:0.0))return "ALT"
        if(r.number("sunMax")!=null || r.number("moonMin")!=null || r.number("moonMax")!=null) {
            val sky=solarSystem(at)
            if(sky[0].date(at).alt(site.lat,site.lon,at)>(r.number("sunMax")?:90.0))return "☉"
            if(sky[3].date(at).alt(site.lat,site.lon,at)>(r.number("moonMax")?:90.0))return "☾ ALT"
            if(target().distance(sky[3])<(r.number("moonMin")?:0.0))return "☾"
        }
    }
    return null
}

fun filterPosition(reference:String,offsets:String,slot:Int):Int {
    val base=reference.toInt().also { require(it>=0) }
    val delta=offsets.split(',', '，').map { it.trim().toInt() }
    require(slot in 1..delta.size)
    return Math.addExact(base,delta[slot-1]).also { require(it>=0) }
}

// Bounded short-horizon RA trend in calibrated pulse units. Ignore noisy,
// reversing and irregular samples and never cross the minimum move threshold.
class RaTrend {
    private var t=0L
    private var e=0.0
    private var dt=0L
    private var change=0.0
    fun reset(){ t=0;dt=0 }
    fun estimate(now:Long,error:Double):Double {
        val interval=now-t
        val delta=error-e
        val forecast=if(t>0 && dt>0 && interval in 50..10000 && interval.toDouble()/dt in .75..1.33 &&
            abs(error)>=25 && delta*change>0 && delta*error>0 && abs(delta/change) in .5..2.0)
            minOf(abs(error)*.2,abs(delta)*.5,100.0)*sign(error) else 0.0
        dt=if(t==0L)0 else interval
        t=now;e=error;change=delta
        return error+forecast
    }
}
