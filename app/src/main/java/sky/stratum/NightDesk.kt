package sky.stratum

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.unit.dp
import java.time.*
import kotlin.math.*
import kotlinx.coroutines.*

internal fun twilight(ticks:List<SkyTick>,limit:Double):String {
    val dark=ticks.filter {it.sunAlt<=limit}
    return if(dark.isEmpty())"—" else localStamp(dark.first().ms,"HH:mm")+" – "+localStamp(dark.last().ms,"HH:mm")
}
internal fun dewPoint(c:Double,rh:Double):Double? {
    if(c !in -60.0..70.0 || rh<=0 || rh>100 || !rh.isFinite())return null
    val a=17.62*c/(243.12+c)+ln(rh/100)
    return 243.12*a/(17.62-a)
}
@Composable internal fun Rig.NightConditions(){
    val site=runCatching {cfg.limits()}.getOrNull()
    val now by produceState(System.currentTimeMillis()){while(true){delay(60000);value=System.currentTimeMillis()}}
    val sky by produceState<NightSky?>(null,site,now){
        value=site?.let {withContext(Dispatchers.Default){runCatching {NightSky.load(it,nightDate(ZonedDateTime.now(),it),ZoneId.systemDefault())}.getOrNull()}}
    }
    Section(tr("观测环境","CONDITIONS"))
    if(site==null)Label(tr("在设置填写地点以计算暮光和月距","Set the site for twilight and Moon distance"),dim)
    else sky?.let {n->
        Label(tr("天文黑夜","Astronomical night")+"   "+twilight(n.ticks,-18.0)+"     −12°   "+twilight(n.ticks,-12.0))
        val moon=remember(now){solarSystem(now)}
        val lit=(1-cos(moon[0].distance(moon[3])*rad))*50
        Label(tr("月面","Moon")+" "+lit.f(0)+"%    ALT "+moon[3].date(now).alt(site.lat,site.lon,now).f(1)+"°    "+target.name+" ↔ ☾ "+target.distance(moon[3]).f(1)+"°")
    }
    val source=cfg["weather"]
    val properties=props.filter {it.device==source && it.name.startsWith("WEATHER") && it.kind=="Number"}
    fun weather(vararg names:String)=properties.firstNotNullOfOrNull {p->names.firstNotNullOfOrNull {p.fields[it]?.toDoubleOrNull()?.takeIf(Double::isFinite)}}
    val temp=weather("WEATHER_TEMPERATURE")
    val humidity=weather("WEATHER_HUMIDITY")
    val dew=weather("WEATHER_DEWPOINT","WEATHER_DEW_POINT")?:temp?.let {t->humidity?.let {dewPoint(t,it)}}
    val cloud=weather("WEATHER_CLOUD_COVER","WEATHER_CLOUDS")
    val wind=weather("WEATHER_WIND_SPEED")
    fun number(v:Double?)=v?.f(1)?:"—"
    Label(tr("云量","Cloud")+" "+number(cloud)+"%     RH "+number(humidity)+"%     "+tr("露点","Dew point")+" "+number(dew)+"°C     "+tr("风速","Wind")+" "+number(wind),dim,lines=3)
    Label(if(properties.isEmpty())tr("未接入天气数据 · 在赤道仪控制中选择天气设备","No weather data · select weather in mount controls")
        else source+tr(" · 风速按驱动单位，露点缺测时按温湿度估算"," · wind in driver units, missing dew point estimated"),dim,12,lines=3)
}

internal data class Projection(val row:Step,val start:Long,val end:Long,val waitMs:Long,val flip:Long?,val warning:String)
internal fun estimateMs(s:Step,overhead:Double):Long {
    val n=((s.planned()?:s.passEnd())-s.done).coerceAtLeast(0)
    return (1000*((s.seconds+overhead)*n+(s.recipe().number("gap")?:0.0)*max(0,n-1))).toLong()
}
internal suspend fun Rig.project(now:Long,rows:List<Step>,extra:Double):List<Projection> {
    val result=mutableListOf<Projection>()
    val open=rows.filter {it.remaining(now)}.toMutableList()
    var cursor=now
    val end=now+86400000L

    val issues=mutableMapOf<Long,String>()
    var waited=0L
    val setup=cfg["setupSeconds"].toDoubleOrNull()?.takeIf {it in 0.0..7200.0}?:0.0
    val flipCost=cfg["flipSeconds"].toDoubleOrNull()?.takeIf {it in 0.0..7200.0}?:0.0
    while(cursor<end && open.isNotEmpty() && result.size<240){
        currentCoroutineContext().ensureActive()
        val row=open.nextJobs(cursor).filter {s->
            val why=if(s.pending)tr("待核对","Pending") else runCatching {s.eligible(cfg,cursor)}.getOrElse {it.message?:"?"}
            if(why!=null){issues[s.id]=why}
            why==null
        }.dispatch(cfg,cursor)
        if(row==null){
            if(open.none { !it.pending && it.remaining(cursor) })break
            cursor+=300000;waited+=300000;continue
        }
        val start=cursor
        val part=row.passPart()
        var finish=start+estimateMs(part,extra)+(setup*1000).toLong()
        val flip=if(row.enabled(cfg,"goto")&&cfg.yes("flip"))runCatching {
            culminationTime(row.target(),cfg.num("lon"),0,start)+(cfg.num("flipOffset")*240000).toLong()
        }.getOrNull()?.takeIf {it in start..finish} else null
        if(flip!=null)finish+=(flipCost*1000).toLong()
        val warn=when{
            row.planned()==null->tr("无限循环，仅估本轮","Continuous · one pass")
            finish>end->tr("超过 24 小时","Over 24h")
            (start..finish step 300000L).any {row.eligible(cfg,min(it,max(start,finish-(row.seconds*1000).toLong())))!=null}||
                row.eligible(cfg,max(start,finish-((row.seconds+extra)*1000).toLong()))!=null ->tr("可能超出可拍窗口","Window conflict")
            else->""
        }
        result.add(Projection(row,start,finish,waited,flip,warn));waited=0
        val advanced=row.copy(done=row.done+part.total)
        val idx=open.indexOf(row)
        if(advanced.remaining(finish) && (row.planned()!=null||row.recipe()["series"].isNotBlank()))open[idx]=advanced else open.removeAt(idx)
        cursor=finish
        if(row.planned()==null&&row.recipe()["series"].isBlank())break
        if(row.planned()==null&&open.filter {it.recipe()["series"]==row.recipe()["series"]}.all {it.done>=(rows.first {r->r.id==it.id}.passEnd())})break
    }
    open.forEach {result.add(Projection(it,now,now,0,null,issues[it.id]?:tr("未排入","Unscheduled")))}
    return result
}
@Composable private fun Rig.Timeline(close:()->Unit){
    val now=remember {System.currentTimeMillis()}
    val rows=steps
    val extra=cfg["readout"].toDoubleOrNull()?.takeIf {it in 0.0..600.0}?:0.0
    val inputs=listOf(cfg["setupSeconds"],cfg["flipSeconds"],cfg["optimizeNight"])
    val plan by produceState<List<Projection>?>(null,rows,extra,inputs){
        value=null;delay(200)
        value=withContext(Dispatchers.Default){project(now,rows,extra)}
    }
    Sheet(tr("整夜时间轴","Night timeline"),close){
        NightConditions()
        Field("readout",tr("每帧额外耗时估算 · 秒","Overhead seconds per frame"))
        Field("setupSeconds",tr("每行转场、对焦与解算合计 · 秒","Slew, focus and solve per pass · s"))
        Field("flipSeconds",tr("翻转与恢复 · 秒","Flip and recover · s"))
        Label(tr("未来 24 小时 · 最多 240 段。分轮交错，空档按 5 分钟采样。耗时估算留空按 0 秒计算，窗口内抢占以实际逐帧调度为准。","24 h · up to 240 passes. Interleaved groups, gaps sampled every 5 min. Blank overheads count as zero. Preemption checked during capture."),dim,lines=6)
        val limit=cfg["waitMinutes"].ifBlank {"0"}.toDoubleOrNull()?.takeIf { it in 0.0..720.0 }
        Label(tr("仅确认停放后才等待，每段单独计时。未停放、超时或设为 0 将暂停，需手动继续。","Each gap requires confirmed park. Unparked, zero or expired wait pauses the plan for manual resume."),dim,lines=5)
        Label(tr("每段上限","Limit per gap")+" · "+(limit?.toString()?:"! 0–720")+" min")
        val start=localStamp(now,"HH:mm")
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            listOf(start,"+6h","+12h","+18h","+24h").forEach {Label(it,dim)}
        }
        if(plan==null)Label("…")
        if(plan?.isEmpty()==true)Label(tr("没有待拍序列","No pending jobs"))
        val bar=accent;val bg=Edge;val marker=white
        plan?.forEach {p->
            Label(p.row.name+" · F"+p.row.filter+" · #"+(p.row.done/p.row.total+1)+"   "+if(p.start==p.end)"—" else localStamp(p.start,"MM-dd HH:mm:ss")+" → "+localStamp(p.end,"MM-dd HH:mm:ss"))
            Canvas(Modifier.fillMaxWidth().height(16.dp)){
                fun x(t:Long)=((t-now)/86400000f).coerceIn(0f,1f)*size.width
                drawRect(bg)
                if(p.end>p.start)drawRect(bar,Offset(x(p.start),0f),Size(max(2f,x(p.end)-x(p.start)),size.height))
                p.flip?.let {drawLine(marker,Offset(x(it),0f),Offset(x(it),size.height),4f)}
            }
            if(p.waitMs>0){
                val warning=when {
                    limit==null || limit==0.0 -> tr("未启用等待，将暂停","Waiting disabled · will pause")
                    p.waitMs>limit*60000 -> tr("预计超时暂停","Likely to time out")
                    else -> tr("需确认停放，否则暂停","Requires park or plan pauses")
                }
                Label(tr("预计空档","Estimated gap")+" "+p.waitMs/60000+" min · "+warning,console.warning,lines=3)
            }
            p.flip?.let {Label(tr("预计翻转","Estimated flip")+" "+localStamp(it))}
            if(p.warning.isNotBlank())Label(p.warning,console.warning)
        }
    }
}
internal fun nightSummary(text:String,zh:Boolean):String {
    val frames=frameStats(text.lines().map {it.substringBefore('\t').take(14)+" "+it.substringAfter('\t')}).filter {it.kind=="LIGHT"}
    val good=frames.filterNot {it.flagged}
    val rms=Regex("""GUIDE_RMS  ([0-9.]+)""").findAll(text).mapNotNull {it.groupValues[1].toDoubleOrNull()}.toList()
    val focus=Regex("""AF  /  (\d+)""").findAll(text).map {it.groupValues[1]}.toList()
    fun t(a:String,b:String)=if(zh)a else b
    return buildString {
        appendLine(t("亮场记录","Lights")+"  "+frames.size+"    "+t("未标记曝光","Unflagged exposure")+"  "+good.sumOf {it.seconds}.f(1)+" s")
        appendLine(t("导星异常占比","Guide flags")+"  "+if(frames.isEmpty())"—" else (100.0*(frames.size-good.size)/frames.size).f(1)+"%")
        frames.groupBy {it.target}.forEach {(target,list)->
            val usable=list.filterNot {it.flagged}
            appendLine("$target   "+usable.size+"/"+list.size+"   "+usable.sumOf {it.seconds}.f(1)+"s    HFR "+(usable.mapNotNull {it.hfr}.takeIf {it.isNotEmpty()}?.average()?.f()?:"—"))
        }
        appendLine("RMS   "+(rms.takeIf {it.isNotEmpty()}?.let {sqrt(it.map {x->x*x}.average()).f()}?:"—")+" px")
        appendLine("AF   "+focus.joinToString(" → ").ifBlank{"—"})
        text.lineSequence().filter {it.contains("\tOUTPUT  ")||it.contains("\tCULL  ")}.forEach {appendLine(it.substringAfter('\t'))}
    }
}
@Composable internal fun Rig.Report(close:()->Unit){
    var offset by remember {mutableIntStateOf(0)}
    val day=LocalDateTime.now().minusHours(12).toLocalDate().minusDays(offset.toLong())
    val summary by produceState("…",day){
        value=withContext(Dispatchers.IO){
            val lines=journal.content().lineSequence().filter {line->
                runCatching {Instant.parse(line.substringBefore('\t')).atZone(ZoneId.systemDefault()).toLocalDateTime().minusHours(12).toLocalDate()==day}.getOrDefault(false)
            }.joinToString("\n")
            nightSummary(lines,cfg["lang"]=="zh")
        }
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")){uri->
        if(uri!=null)scope.launch(Dispatchers.IO){
            runCatching {requireNotNull(app.contentResolver.openOutputStream(uri)).bufferedWriter().use {it.write("$day\n$summary")}}
                .onFailure {log("! "+it.message)}
        }
    }
    Sheet(tr("拍摄报告","Session report"),close){
        Line {
            Key("−"){offset++};Label(day.toString(),white,17,Modifier.weight(1f));Key("+",enabled=offset>0){offset--}
        }
        Label(summary,lines=500)
        Label(tr("按本地正午划分，以保留日志为准。未标记不保证成片质量。CULL 记录每次叠加的选片结果。","Local noon to noon. Retained logs only. Unflagged frames require review. CULL is per integration."),dim,lines=5)
        Key(tr("保存报告","Save report")){export.launch("STRATUM-$day.txt")}
    }
}
@Composable internal fun Rig.PlanTools(){
    var view by remember {mutableIntStateOf(0)}
    Line {
        Box(Modifier.weight(1f)){CheckKey {page->requestedPage=page}}
        Key(tr("时间轴","Timeline"),Modifier.weight(1f)){view=1}
        Key(tr("报告","Report"),Modifier.weight(1f)){view=2}
    }
    if(view==1)Timeline {view=0}
    if(view==2)Report {view=0}
}
