package sky.stratum

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal fun Rig.plannedEntry(step:Step):Entry31{
    val r=step.recipe()
    val dev=archive.device()
    val t=System.currentTimeMillis()
    val roi=r.roi
    return Entry31("plan"+step.id,step.name,t,0,"",t,observationNight(t),step.name,0,step.seconds,
        step.filter.takeIf{it>0}?.toString().orEmpty(),cam,dev,archive.setting("cool."+dev),r["gain"].ifBlank{r["iso"]},r["offset"],
        r["temp"].toDoubleOrNull(),r["temp"],bin=r["bin"].takeIf{it!=""}?.let{"${it}x$it"}.orEmpty(),
        roi=roi?.take(2)?.joinToString(",").orEmpty(),optical=archive.setting("optics."+dev),angle=r["angle"].toDoubleOrNull(),iso=r["iso"]!="",sensorFormat=r["sensorFormat"])
}
internal fun job31(e:Entry31,k:Int,count:Int,seconds:Double,slot:Int,adu:String="",plannedRoi:List<Int>?=null,sensorFormat:String?=null):Step{
    require(count in 1..9999&&seconds in .001..86400.0&&slot in 0..999)
    val opts=mutableMapOf("frameType" to if(k==4)"DARK" else deepTypes[k],"transfer" to "CLIENT")
    sensorFormat?.takeIf{it.isNotBlank()}?.let{opts["sensorFormat"]=it}
    if(k==4)opts["darkFlat"]="1"
    if(k==3&&adu.isNotBlank())opts["flatADU"]=adu
    if(e.gain.isNotBlank())opts[if(e.iso)"iso" else "gain"]=e.gain.numberKey()
    if(e.offset.isNotBlank())opts["offset"]=e.offset
    if(e.cooling=="C")e.setpoint.ifBlank{e.temp?.toString().orEmpty()}.takeIf{it!=""}?.let{opts["temp"]=it}
    val bin=e.bin.substringBefore('x').toIntOrNull()
    if(bin!=null){
        require(e.bin=="${bin}x$bin"){"BIN"}
        opts["bin"]=bin.toString()
    }else require(e.bin.isBlank()){"BIN"}
    val dim=e.shape.split("×")
    if(plannedRoi==null && dim.size>=2 && e.roi.isNotBlank()){
        val scale=bin?:1
        opts["roi"]=e.roi+","+(dim[0].toInt()*scale)+","+(dim[1].toInt()*scale)
    }
    if(plannedRoi!=null)opts["roi"]=plannedRoi.joinToString(",")
    return Step(name="CAL-"+deepTypes[k],ra=0.0,dec=0.0,seconds=seconds,total=count,
        filter=if(k==3)slot else 0,settings=Recipe(opts).pack())
}
internal fun outstanding31(wanted:List<Step>,queue:List<Step>,now:Long=System.currentTimeMillis()):List<Step>{
    fun key(s:Step):List<Any>{
        val r=s.recipe()
        return listOf(r.kind,s.seconds,s.filter,r["sensorFormat"].trim().uppercase(),r["skyFlat"],r["flatTol"].numberKey(),r["encoding"],r["transfer"],listOf("iso","gain","offset","bin","roi","temp","flatADU").map{r[it].numberKey()})
    }
    val pending=queue.filterNot { it.expired(now) }.groupBy(::key).mapValues { (_,rows)->
        rows.sumOf { row -> ((row.planned()?:Int.MAX_VALUE)-row.done).coerceAtLeast(0).toLong() }
    }
    return wanted.groupBy(::key).flatMap{(k,rows)->
        // Independent target counts overlap. Chunks of one measured flat series add up.
        val target=rows.groupBy{it.recipe()["pairBatch"]}.map { (batch,parts)->
            if(batch.isEmpty())parts.maxOf{it.total.toLong()} else parts.sumOf{it.total.toLong()}
        }.max()
        val n=target-(pending[k]?:0L)
        (0L until n step 9999L).map{start->rows.first().copy(total=minOf(9999L,n-start).toInt())}
    }
}
@Composable internal fun Rig.Draft31(plan:CalPlan){
    val b=plan.base
    fun planned(e:Entry31)=steps.find{"plan"+it.id==e.id}?.recipe()
    fun formatOf(e:Entry31)=planned(e)?.values?.get("sensorFormat")?:e.sensorFormat.ifBlank{deep.recordedFormat(e).orEmpty()}
    var draft by remember(plan){mutableStateOf(emptyMap<Int,Step>())}
    val scope=rememberCoroutineScope()
    var approved by remember(plan){mutableStateOf<List<Step>?>(null)}
    var saving by remember { mutableStateOf(false) }
    var issue by remember{mutableStateOf("")}
    Label(describe(b),lines=4)
    Label(tr("填写目标张数。扣除队列中同参数的未拍张数，包含剩余轮次。到期任务不计入。","Enter the desired total. Matching shots in all remaining passes count toward it. Expired jobs are ignored."),dim,lines=5)
    if(plan.mode==FlatMode.BIAS)Label(tr("偏置场替代暗平场，无需补拍暗平场","Bias replaces dark flats"),accent)
    else if(plan.flat==null&&b.kind==0&&plan.mode!=FlatMode.NONE)
        Label(tr("暗平场等待平场实测曝光。拍完后在计划中按实拍时长生成。","Pair dark flats from the completed flat job."),accent,lines=4)
    val needed=(1..4).filter{plan.needs(it)}
    val autoJobs=needed.filter{plan.picks[it]==null||"RENEW" in plan.picks.getValue(it).warnings}
    if(autoJobs.isNotEmpty())Key(tr("生成缺项草稿 · 每项 30 张","Draft missing sets · 30 each"),Modifier.fillMaxWidth()){
        val rows=mutableMapOf<Int,Step>()
        val unresolved=mutableListOf<String>()
        for(k in autoJobs){
            val e=if(k==4)plan.flat?.first?:b else b
            runCatching{
                val slot=if(k!=3||e.filter.isEmpty())0 else e.filter.toInt()
                job31(e,k,30,when(k){2->.001;3->1.0;else->e.exposure},slot,plannedRoi=planned(e)?.roi,sensorFormat=formatOf(e))
            }.onSuccess{rows[k]=it}.onFailure{unresolved+=type31(k)}
        }
        draft=rows
        issue=if(unresolved.isEmpty())"" else tr("请手填曝光或滤镜槽位","Specify exposure or slot")+" · "+unresolved.joinToString()
    }
    if(plan.mode!=FlatMode.BIAS&&plan.mode!=FlatMode.NONE){
        for(flatJob in steps.filter{it.recipe().frame=="FLAT"&&it.done>0}){
            val times=deep.measuredFlats(flatJob.id)
            if(times.isNotEmpty())Key(tr("按实拍平场配对","Pair measured flats")+" · "+flatJob.name+" F"+flatJob.filter+" × "+times.size){
                val paired=flatJob.darkFlatPairs(times)
                draft=draft.filterKeys{it>=0}+paired.mapIndexed{i,s->(-1-i) to s}.toMap()
            }
        }
    }
    for(k in listOf(1,2,3,4)){
        if(!plan.needs(k))continue
        val ref=if(k==4)plan.flat?.first?:b else b
        val pick=plan.picks[k]
        val have=pick?.master?.count?:pick?.rows?.size?:0
        key(plan,k){
            val due=pick==null||pick.warnings.contains("RENEW")
            var amount by remember{mutableStateOf(if(due)"30" else "0")}
            var seconds by remember{mutableStateOf(when(k){2->"0.001";3->"1.0";else->ref.exposure.toString()})}
            var slot by remember{mutableStateOf(ref.filter.toIntOrNull()?.toString()?:if(ref.filter.isEmpty())"0" else "")}
            var adu by remember{mutableStateOf("")}
            Section(type31(k)+" · "+tr("已有","Available")+" $have")
            Line{
                OutlinedTextField(amount,{amount=it.filter(Char::isDigit).take(4)},Modifier.weight(1f),label={Text(tr("目标张数","Target count"))})
                OutlinedTextField(seconds,{seconds=it},Modifier.weight(1f),label={Text(tr("曝光 s","Seconds"))})
            }
            if(k==3)Line{
                OutlinedTextField(slot,{slot=it},Modifier.weight(1f),label={Text(tr("滤镜槽位","Filter slot"))})
                OutlinedTextField(adu,{adu=it},Modifier.weight(1f),label={Text(tr("目标 ADU 可选","ADU optional"))})
            }
            Key(if(k in draft)tr("移出草稿","Remove")else tr("加入草稿","Stage"),hot=k in draft){
                issue=""
                if(k in draft)draft=draft-k else runCatching{job31(ref,k,amount.toInt(),seconds.toDouble(),if(k==3)slot.toInt()else 0,adu,planned(ref)?.roi,formatOf(ref))}
                    .onSuccess{draft=draft+(k to it)}.onFailure{issue=tr("核对曝光、数量和设备参数","Check exposure, count and settings")+" · "+it.message}
            }
            LaunchedEffect(amount,seconds,slot,adu){if(k in draft)draft=draft-k}
        }
    }
    if(issue!="")Label(issue,console.warning,lines=3)
    val original=draft.values.toList()
    val rows=outstanding31(original,steps)
    if(original.isNotEmpty()){
        val goal=outstanding31(original,emptyList()).sumOf{it.total}
        val add=rows.sumOf{it.total}
        Label(tr("目标 $goal 张   ·   队列抵扣 ${goal-add} 张   ·   追加 $add 张",
            "Target $goal   ·   Queued ${goal-add}   ·   Add $add"),accent,15,bold=true)
        if(steps.any { it.pending || (it.planned()==null && !it.expired(System.currentTimeMillis())) })
            Label(tr("请先核对待确认曝光。相同参数的无限循环按已覆盖处理。","Resolve pending exposures first. Matching continuous loops cover the requested count."),console.warning,lines=4)
    }
    if(draft.isNotEmpty())Key(tr("清空草稿","Clear draft")){draft=emptyMap()}
    if(rows.isEmpty()&&draft.isNotEmpty())Label(tr("队列已有相同任务","Already queued"))
    Key(tr("核对补拍计划","Review jobs")+" × "+rows.sumOf{it.total},hot=true,enabled=rows.isNotEmpty()&&!busy&&!guiding&&!saving&&steps.none{it.pending}){approved=rows}
    approved?.let { reviewed -> Sheet(tr("确认补拍","Confirm reshoots"),{if(!saving)approved=null}){
        Label(tr("确认当前相机、画幅、遮光与灯板状态。不同照明条件请分开执行。","Verify camera, ROI, cover and panel. Run light and covered jobs separately."),console.warning,lines=5)
        Label(cam+" · "+archive.device())
        for(s in reviewed)Label(s.name+" × "+s.total+" · "+s.seconds+"s F"+s.filter+" · "+s.recipe().summary(),lines=6)
        Label("Σ "+reviewed.sumOf{it.total*it.seconds}.f(1)+" s")
        Label(tr("确认后到「计划」手动执行。","Start manually from Plan after adding."),dim)
        Key(tr("仅追加到计划","Append only"),hot=true,enabled=!busy&&!guiding&&!saving){
            saving=true
            scope.launch {
                try {
                    if(appendReshoots(original,reviewed)){
                        draft=emptyMap()
                        issue=""
                        log(tr("已追加","Appended")+" × "+reviewed.sumOf{it.total})
                    } else issue=tr("队列或状态已变化，请重新核对","Queue or status changed. Review again.")
                } catch(e:Exception){issue=tr("追加失败，请核对队列","Check the queue after a write failure")+" · "+e.message}
                finally {saving=false;approved=null}
            }
        }
    } }
}

