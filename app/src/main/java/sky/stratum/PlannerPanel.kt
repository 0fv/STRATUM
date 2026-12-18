package sky.stratum

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import kotlinx.coroutines.*

@Composable
fun Rig.Sheet(title:String,close:()->Unit,content:@Composable ColumnScope.()->Unit) {
    val redDim = if (cfg.yes("night")) (1f - (cfg["redLevel"].toFloatOrNull()?.coerceIn(.35f, 1f) ?: 1f)) else 0f
    // Floating dialogs can measure against the entire display even when Android
    // positions their window between the bars. Bound the content from the host.
    val density=androidx.compose.ui.platform.LocalDensity.current
    val config=androidx.compose.ui.platform.LocalConfiguration.current
    val bars=WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val maxHeight=with(density){
        (config.screenHeightDp.dp-(bars.getTop(this)+bars.getBottom(this)).toDp()).coerceAtLeast(1.dp)
    }
    Dialog(close,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Box(Modifier.heightIn(max=maxHeight).safeDrawingPadding().imePadding().padding(10.dp).widthIn(max=860.dp).fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().background(console.panel).border(1.dp,Edge).padding(14.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Line {
                    Label(title,white,21,Modifier.weight(1f),true)
                    Key(tr("关闭","Close")) { close() }
                }
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement=Arrangement.spacedBy(10.dp),content=content)
            }
            if (redDim > 0.01f) Box(Modifier.matchParentSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = redDim)))
        }
    }
}

@Composable
fun Columns(left:@Composable ColumnScope.()->Unit,right:@Composable ColumnScope.()->Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap=Arrangement.spacedBy(10.dp)
        if(maxWidth>=600.dp) Row(horizontalArrangement=Arrangement.spacedBy(22.dp)) {
            Column(Modifier.weight(1f),verticalArrangement=gap,content=left)
            Column(Modifier.weight(1f),verticalArrangement=gap,content=right)
        } else Column(verticalArrangement=gap) { left();right() }
    }
}

@Composable
fun Rig.PairFields(a:String,an:String,b:String,bn:String,cfg:CaptureFields=this.cfg) {
    Line {
        Field(a,an,Modifier.weight(1f),cfg=cfg)
        Field(b,bn,Modifier.weight(1f),cfg=cfg)
    }
}
@Composable
fun Rig.RecipeKey() {
    var edit by remember { mutableStateOf(false) }
    LaunchedEffect(editOpen){if(editOpen){edit=true;editOpen=false}}
    val free=!busy&&!guiding
    val summary=runCatching { cfg.draft(target).recipe() }
    Key(tr("序列参数与时段","Job settings & time")+"  ›",Modifier.fillMaxWidth(),enabled=free) { edit=true }
    Label(summary.getOrNull()?.summary()?:("! "+summary.exceptionOrNull()?.message),if(summary.isSuccess)console.good else console.warning,13,lines=5)
    val editor=queueEditor
    if(!edit && editor==null)return
    val cfg:CaptureFields=editor ?: this.cfg
    val target=editor?.source?.target() ?: this.target
    val original=editor?.takeUnless {it.copy}?.source
    val r=runCatching { cfg.draft(target).recipe() }
    fun close(){edit=false;queueEditor=null}
    Sheet((original?.let {tr("编辑序列","Edit job")+" #"+it.id}?:tr("新序列","New job"))+"   /   "+target.name,::close) {
        if(original!=null){
            Key(tr("保存修改","Save changes")+" #"+original.id,Modifier.fillMaxWidth(),true,
                free && original in steps && r.isSuccess){
                if(add(listOf(target),original,cfg))close()
            }
        }else Key(tr("加入队列","Add to queue"),Modifier.fillMaxWidth(),true,free && r.isSuccess) {
            if(add(listOf(target),draft=cfg))close()
        }
        if(r.isFailure)Label("! "+r.exceptionOrNull()?.message,console.warning)
        Templates(cfg,target)
        Columns({
            Section(tr("相机参数","CAMERA"))
            Line {
                types.forEachIndexed { i,v ->
                    Key(tr(listOf("亮场","暗场","偏置","平场")[i],v),Modifier.weight(1f),cfg["frameType"]==v,free) {
                        cfg["frameType"]=v
                        if(v!="FLAT")for(k in listOf("flatADU","flatTol","skyFlat"))cfg[k]=""
                        if(v!="DARK")cfg["darkFlat"]=""
                        if(v!="LIGHT")lightOnly.forEach { cfg[it]="" }
                    }
                }
            }
            ExposureSensitivity(cfg)
            PairFields("count",tr("张数","Frames"),"offset",tr("偏移","Offset"),cfg=cfg)
            PairFields("temp",tr("温度 °C","Temp °C"),"bin",tr("合并 N×N","Binning N"),cfg=cfg)
            Field("roi","ROI · X,Y,W,H",cfg=cfg)
            PairFields("slot",tr("滤镜槽","Filter slot"),"gap",tr("间隔 s","Delay s"),cfg=cfg)
            for((key,options) in listOf("transfer" to listOf("CLIENT","LOCAL","BOTH"),"encoding" to listOf("FITS","RAW"))){
                Line {
                    Key(tr("默认","Default"),Modifier.weight(1f),cfg[key].isBlank(),free){cfg[key]=""}
                    for(opt in options)Key(opt,Modifier.weight(1f),cfg[key]==opt,free){cfg[key]=opt}
                }
            }
            if(cfg["frameType"]=="FLAT"){
                PairFields("flatADU",tr("目标 ADU · FITS","Target ADU · FITS"),"flatTol",tr("容差 · 默认 5%","Tolerance · default 5%"),cfg=cfg)
                Key(tr("天空平场 · 每张前测光","Sky flat · meter each frame"),Modifier.fillMaxWidth(),cfg["skyFlat"]=="1",free){
                    cfg["skyFlat"]=if(cfg["skyFlat"]=="1")"" else "1"
                }
            }
            if(cfg["frameType"]=="DARK")Key(tr("暗平场 · 请遮光","Dark flat · cover optics"),Modifier.fillMaxWidth(),cfg["darkFlat"]=="1",free){
                cfg["darkFlat"]=if(cfg["darkFlat"]=="1")"" else "1"
            }
            if(cfg["frameType"]=="LIGHT")PairFields("focusPos",tr("焦点绝对位置","Focus position"),"angle",tr("旋转器 °","Rotator °"),cfg=cfg)
            if(cfg["frameType"]=="LIGHT") {
                Field("filterOffsets",tr("滤镜焦点偏移 · 从槽 1 起，逗号分隔","Focus offsets by slot · 0,15,-10"),cfg=cfg)
                val slot=cfg["slot"].toIntOrNull()
                val base=get(this@RecipeKey.cfg["focus"],"ABS_FOCUS_POSITION")?.fields?.get("FOCUS_ABSOLUTE_POSITION")?.toDoubleOrNull()?.toInt()
                val pos=runCatching { filterPosition(cfg["focusBase"],cfg["filterOffsets"],slot?:0) }.getOrNull()
                Line {
                    Field("focusBase",tr("基准焦点","Reference"),Modifier.weight(1f),cfg=cfg)
                    Key(tr("读当前值","Read"),enabled=free && base!=null) { cfg["focusBase"]=base.toString() }
                    Key(tr("填入","Use")+" "+(pos?:"—"),enabled=free && pos!=null) { cfg["focusPos"]=pos.toString() }
                }
                Label(tr("点填入才应用到本行。更换滤镜槽后请重新填入。","Tap Use to apply. Reapply after changing slots."),dim,13,lines=3)
            }
            Label(tr("留空沿用设备当前值。温度仅在相机已启用制冷时设置。","Blank keeps device state. Enable cooling before setting temperature."),dim,lines=4)
        },{
            Section(tr("可拍条件","OBSERVING WINDOW"))
            Field("rank",tr("优先级 0–99 · 大数优先","Priority 0–99 · high first"),cfg=cfg)
            PairFields("cycles",tr("轮次 · 0 循环","Cycles · 0 loops"),"ditherN",tr("抖动 · 空继承 / 0 关","Dither N · blank inherits / 0 off"),cfg=cfg)
            PairFields("after",tr("开始 HH:mm","From HH:mm"),"before",tr("结束 HH:mm","Until HH:mm"),cfg=cfg)
            if(cfg["frameType"]=="LIGHT") {
                PairFields("altFloor",tr("最低高度 °","Min ALT °"),"moonMin",tr("最小月距 °","Moon sep °"),cfg=cfg)
                PairFields("sunMax",tr("太阳最高 °","Sun below °"),"moonMax",tr("月亮最高 °","Moon below °"),cfg=cfg)
                Line {
                    listOf("-6","-12","-18","").forEach { v ->
                        Key(if(v=="")tr("不限","Any") else "$v°",Modifier.weight(1f),cfg["sunMax"]==v,free) { cfg["sunMax"]=v }
                    }
                }
            }
            if(cfg["frameType"]=="LIGHT") {
                Line {
                    Field("skyPA",tr("天空位置角 °","Sky PA °"),Modifier.weight(1f),cfg=cfg)
                    Key(tr("取拼图角","Grid PA"),enabled=free) { cfg["skyPA"]=this@RecipeKey.cfg["gridPA"];cfg["angle"]="" }
                }
                if(cfg["skyPA"].isNotEmpty())Label(tr("天空角与机械角只能选一项。需开启指向、居中与旋转授权。","Use sky PA or mechanical angle. Enable GoTo, centering and rotation."),console.warning,lines=5)
            }
            var dates by remember { mutableStateOf(false) }
            Key(tr("指定日期","Fixed dates")+"  ›",Modifier.fillMaxWidth(),dates) { dates=!dates }
            if(dates || cfg["startAt"].isNotEmpty() || cfg["stopAt"].isNotEmpty()) {
                Field("startAt",tr("最早开始 · 2027-01-01 19:30","Start · 2027-01-01 19:30"),cfg=cfg)
                Field("stopAt",tr("最晚结束 · 2027-01-02 03:30","End · 2027-01-02 03:30"),cfg=cfg)
            }
            Label(tr("使用平板当地时间，支持跨午夜。天文条件需开启自动指向。提交后才更新队列。编辑或复制已有序列时，关闭将丢弃本次修改。","Tablet local time, including overnight. Sky constraints require GoTo. Edits apply to the draft only."),dim,lines=5)
            Key(tr("重置可选参数","Reset optional fields"),Modifier.fillMaxWidth(),enabled=free) {
                fields.forEach { cfg[it]=if(it=="frameType")"LIGHT" else "" }
                cfg["rank"]="0"
            }
            Label(r.getOrNull()?.summary()?:"! "+r.exceptionOrNull()?.message,console.good,lines=6)
        })
    }
}

@Composable
fun Rig.Automation() {
    var advanced by remember { mutableStateOf(false) }
    Key(tr("翻转、导星与重对焦","Flip, guide & refocus")+"  ›",Modifier.fillMaxWidth()) { advanced=true }
    if(advanced) Sheet(tr("序列自动化","Automation"),{advanced=false}) {
        Columns({
            Section(tr("指向与翻转","MOUNT"))
            Toggle("skyRotate",tr("授权按天空角旋转","Allow sky PA rotation"))
            if(cfg.yes("skyRotate")) {
                Toggle("paReversed",tr("机械角增大时天空角减小","Reverse sky PA direction"))
                PairFields("paTolerance",tr("角容差 °","Tolerance °"),"paTravel",tr("单次构图总行程 °","Travel limit °"))
                Label(tr("仅对填写天空角的行有效。每次重新拍摄核对。请先检查线缆余量和方向。","Each move is verified with a new exposure. Check direction and cables first."),console.warning,lines=5)
            }
            Field("alignExp",tr("居中曝光 s","Centering exposure s"))
            Field("flipOffset",tr("过中天后翻转角度 0–2°","Flip offset 0–2°"))
            Field("solveLimit",tr("逐帧盲解暂停阈值 ′","Max solved error ′"))
            Label(tr("开启逐帧盲解后，填入阈值会等待每张解算，超差或失败时暂停供核对。留空只记录。","Enable frame solving. Set a limit to wait and pause on errors or failed solves. Leave blank to log only."),dim,lines=5)
            Toggle("optimizeNight",tr("同优先级按截止余量、高度变化及月距选目标","Rank equal priorities by deadline, altitude and Moon separation"))
            Toggle("retrySolve",tr("居中解算未匹配时最多补拍两次","Retry center solve twice on missing match"))
            Field("waitMinutes",tr("已停放时每段最多等待分钟","Per parked gap · min"))
            Toggle("watchMount",tr("无自动指向时也监测限位","Watch limits without GoTo"))
            Label(tr("无可拍目标时，只有已确认停放才会等待。告警时暂停，请现场核对设备。","Waiting requires confirmed park. Verify equipment on alarm."),dim,lines=4)
        },{
            Section(tr("对焦与导星","FOCUS & GUIDE"))
            PairFields("focusMinutes",tr("重调间隔 min","Every min"),"focusTemp",tr("温差 °C","Temp Δ °C"))
            Field("focusHfr",tr("超过此 HFR 重调 px","Refocus above HFR px"))
            Field("focusSlope",tr("温度补偿 · 步/°C","Compensation · steps/°C"))
            Toggle("focusFlip",tr("翻转后重新对焦","Refocus after flip"))
            Label(tr("需开启序列前对焦，留空关闭对应条件。","Enable autofocus. Blank disables a condition."),dim)
            Field("ditherEvery",tr("每 N 张抖动","Dither every N"))
            Field("ditherPx",tr("抖动幅度 · 导星像素","Dither amount · guide px"))
            if (parseDitherPx(cfg["ditherPx"]) == null) {
                Label(ditherRangeMessage(),console.warning,lines=3)
            } else {
                Label(tr("0.5–20 px，留空默认 4 px。","0.5–20 px. Blank uses 4 px. ") +
                    if (external) tr("实际幅度还受 PHD2 的 Dither Scale 影响。","PHD2 also applies Dither Scale.")
                    else tr("内置螺旋每轴最大偏移为设定值，常规步长为其一半。","Spiral limit per axis. Normal steps are half this value."),
                    dim,lines=5)
            }
            Field("driftLimit",tr("内置导星稳定阈值 px","Internal settle px"))
            Toggle("rejectDrift",tr("导星超差暂停并核对原片","Pause for guide drift"))
        })
    }
}

@Composable
fun Rig.QueueCard(s:Step,enabled:Boolean) {
    var remove by remember { mutableStateOf(false) }
    val r=s.recipe()
    Column(Modifier.fillMaxWidth().border(1.dp,Edge).padding(10.dp),verticalArrangement=Arrangement.spacedBy(7.dp)) {
        Line {
            Label(s.name,white,17,Modifier.weight(1f),true)
            Label("P"+s.priority,dim)
            Label(s.progress(),console.good,16,bold=true)
        }
        Gauge(s.done.toFloat()/(s.planned()?:s.passEnd()))
        Label(displaySeconds(s.seconds)+"s   F"+s.filter+(if(s.filter==0)tr(" 不换滤镜"," keep filter") else "")+"   "+r.summary(),dim,lines=5)
        if(s.timedOut(System.currentTimeMillis()))Label(tr("已到期，未拍完","Expired · incomplete")+"  "+s.progress(),console.warning)
        PairKey(s,enabled)
        val available=remember(s.id,s.done,deep.series){deep.seriesCount(s.id)}
        if(available>0)Key(tr("处理已接收原片","Process accepted frames")+" × "+available,enabled=enabled){
            deep.selectSeries(s.id);deep.begin(names=deep.series)
        }
        if(available>0&&r.frame=="FLAT"&&!s.pending){
            var pair by remember {mutableStateOf(false)}
            val ready=enabled&&steps.none {it.remaining()}
            Key(tr("按实拍时长生成暗平场","Pair measured dark flats"),enabled=ready){pair=true}
            if(!ready)Label(tr("请先结束其他任务，关闭平场灯并遮光。","Finish other jobs, switch off the panel and cover optics first."),dim,lines=3)
            if(pair){
                val times=remember(s.id,s.done){deep.measuredFlats(s.id)}
                val jobs=remember(times){if(times.isEmpty())emptyList() else s.darkFlatPairs(times)}
                AlertDialog(onDismissRequest={pair=false},title={Text(tr("确认已遮光","Confirm optics covered"))},
                    text={Text(tr("仅按本地已接收平场生成。请核对相机、增益与偏移，关闭灯板并遮光。追加后需手动启动。","Uses accepted local flats. Verify camera, gain and offset. Turn off panel and cover optics. Start manually.")+"\n"+jobs.take(6).joinToString("\n"){it.total.toString()+" × "+it.seconds+" s"}+"\nΣ "+times.size)},
                    confirmButton={TextButton({pair=false;queue {addAll(jobs)}},enabled=ready&&jobs.isNotEmpty()){Text(tr("已遮光，追加","Covered · append"))}},
                    dismissButton={TextButton({pair=false}){Text(tr("取消","Cancel"))}})
            }
        }
        if(!s.pending && s.remaining() && enabled) {
            val reason by produceState<String?>(null,s,cfg["goto"],cfg["minAlt"],cfg["maxAlt"],cfg["lat"],cfg["lon"]) {
                while(isActive) {
                    value=withContext(Dispatchers.Default) {
                        runCatching { s.eligible(cfg,System.currentTimeMillis()) }.getOrElse { it.message?:"?" }
                    }
                    delay(30000)
                }
            }
            reason?.let { Label(tr("暂不可拍 · ","Waiting · ")+it,console.warning,13) }
        }
        if(s.pending) {
            deep.reviewName(s.id)?.let {Label(it,accent,lines=3)}
            Label(tr("曝光结果未知，检查相机和文件后确认","Check device & files before counting"),console.warning)
            Line {
                Key(tr("已收到","Received"),Modifier.weight(1f),enabled=enabled) { queue { edit(s.copy(done=s.done+1,pending=false));deep.resolveReview(s.id,true) } }
                Key(tr("重拍","Retry"),Modifier.weight(1f),enabled=enabled) { queue { edit(s.copy(pending=false));deep.resolveReview(s.id,false) } }
            }
        } else {
            fun load(edit:Boolean){
                queueEditor=JobDraft(s,copy=!edit).also { draft->
                    for(k in listOf("focusBase","filterOffsets"))draft[k]=cfg[k]
                }
            }
            Line {
                Key(tr("编辑","Edit"),Modifier.weight(1f),enabled=enabled&&s.done==0){load(true)}
                Key(tr("复制","Copy"),Modifier.weight(1f),enabled=enabled&&"pipeline" !in r.values&&"series" !in r.values){load(false)}
                Key(tr("删除","Delete"),Modifier.weight(1f),enabled=enabled){remove=true}
            }
            Line {
                Label(tr("优先级","Priority")+" "+s.priority,dim,13,Modifier.weight(1f))
                Key(tr("降低","Lower"),enabled=enabled&&s.priority>0){changePriority(s,-1)}
                Key(tr("提高","Raise"),enabled=enabled&&s.priority<99){changePriority(s,1)}
            }
            if(s.done>0)Label(tr("已开拍，仅可复制为新序列","Started · original locked"),dim)
        }
    }
    if(remove) AlertDialog(onDismissRequest={remove=false},title={Text(tr("从队列移除","Remove job")+" · "+s.name)},
        confirmButton={TextButton({remove=false;queue { remove(s) }},enabled=enabled){Text(tr("移除","Remove"))}},
        dismissButton={TextButton({remove=false}){Text(tr("取消","Cancel"))}})
}

@Composable
fun Rig.Board(modifier:Modifier) {
    var completed by remember { mutableStateOf(false) }
    val queue=steps
    val tick by produceState(System.currentTimeMillis()) { while(isActive) { delay(15000);value=System.currentTimeMillis() } }
    val active=remember(queue,tick) { queue.filter { it.remaining(tick) } }
    val visible=if(completed)queue else active
    val expired=queue.filter {it.timedOut(tick)}
    val listState=rememberLazyListState()
    LaunchedEffect(addedId,visible){
        val ix=visible.indexOfFirst {it.id==addedId}
        if(ix>=0 && addedId>0){listState.scrollToItem(ix);addedId=0}
    }
    val endless=active.any { it.planned()==null }
    val left=active.sumOf { ((it.planned()?:it.done)-it.done)*it.seconds }
    val done=queue.sumOf { it.done.toLong() }
    val all=done+active.sumOf { ((it.planned()?:it.passEnd())-it.done).toLong() }
    Column(modifier.background(Ink).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Line {
            Label(tr("拍摄队列","QUEUE")+"   "+done+" / "+if(endless)"∞" else all.toString(),white,20,Modifier.weight(1f),true)
            Tag(if(endless)"↻ ∞" else "Σ  "+(left/60).f(1)+" min",console.good)
        }
        val undo=steps.firstOrNull {it.id==undoId&&it.done==0&&!it.pending}
        if(undo!=null&&!busy&&!guiding)Key(tr("撤销添加","Undo add")+" · "+undo.name){queue {remove(undo)};undoId=0}
        Gauge(done.toFloat()/maxOf(1L,all))
        if(queue.isEmpty()) {
            Box(Modifier.weight(1f)) { Standby() }
        } else LazyColumn(Modifier.weight(1f),state=listState,verticalArrangement=Arrangement.spacedBy(9.dp)) {
            if(expired.isNotEmpty())item {
                Label(tr("到期未拍完","Expired before completion")+" × "+expired.size+" · "+expired.take(3).joinToString {it.name+" "+it.progress()},console.warning,15,lines=4)
            }
            if(visible.isEmpty() && expired.isEmpty()) item { Label(tr("队列已完成","All jobs completed"),console.good,18) }
            items(visible,key={it.id}) { QueueCard(it,!busy && !guiding) }
        }
        Line {
            Key(tr("完成或到期","Done / ended")+" "+(queue.size-active.size),hot=completed) { completed=!completed }
            Label(tr("仅计曝光","Exposure only"),dim,13,Modifier.weight(1f))
            JournalKey()
        }
    }
}

@Composable
fun Rig.JournalKey() {
    var show by remember { mutableStateOf(false) }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/tab-separated-values")) { uri ->
        if(uri!=null) scope.launch {
            runCatching { requireNotNull(app.contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(journal.content()) } }
                .onSuccess { log(tr("日志已导出","Log exported")) }.onFailure { log("! "+it.message) }
        }
    }
    Key(tr("观测记录","Night log")) { show=true }
    if(show) Sheet(tr("观测记录","Night log"),{show=false}) {
        var frames by remember { mutableStateOf(false) }
        val logs by produceState(emptyList<String>(),note) { delay(150);value=withContext(Dispatchers.IO) { journal.recent() } }
        Line {
            Key(tr("仅原片","Frames"),hot=frames) { frames=!frames }
            Key(tr("导出 TSV","Export TSV")) { export.launch("STRATUM-"+System.currentTimeMillis()+".tsv") }
        }
        Trend(logs)
        logs.filter { !frames || "FRAME  " in it }.forEach {
            Label(it,when { "!" in it -> console.warning; "FRAME  " in it -> console.good; else -> dim },13,lines=5)
        }
    }
}

private fun Rig.isoIndices():Map<Int,String>{
    val p=get(cam,"CCD_ISO")?:get(cam,"ISO")?:return emptyMap()
    val labels=p.isoOptions().entries.associate {it.value to it.key}
    return p.fields.keys.mapIndexedNotNull {i,k->labels[k]?.let {i to it}}.toMap()
}

private fun Rig.filterNames() = get(cfg["wheel"],"FILTER_NAME")?.fields.orEmpty().mapNotNull { (k,v) ->
    k.substringAfterLast('_').toIntOrNull()?.let { it to v.trim() }
}.toMap()

@Composable
fun Rig.ExchangeKey() {
    var preview by remember { mutableStateOf<List<Step>>(emptyList()) }
    var pending by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    val jobs=rememberCoroutineScope()
    val resolver=app.contentResolver
    val free=!busy&&!guiding
    val reader=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val current=target
        val filters=filterNames()
        if(uris.isNotEmpty())jobs.launch {
            runCatching { withContext(Dispatchers.IO) {
                require(uris.size<=401)
                val selectedFiles=uris.associateBy { u ->
                    resolver.query(u,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
                        check(it.moveToFirst())
                        it.getString(0)
                    } ?: error("File name")
                }
                require(selectedFiles.size==uris.size) { "Duplicate file" }
                val refs=selectedFiles.filterKeys {it.substringAfterLast('.').lowercase() in setOf("fit","fits","fts")}.mapValues {(name,uri)->
                    referenceCenter(name,requireNotNull(resolver.openInputStream(uri)).use(::fitsHeader))
                }
                val files=selectedFiles-refs.keys
                val zip=files.keys.singleOrNull()?.takeIf { it.endsWith(".zip",true) }
                val data=if(zip!=null) requireNotNull(resolver.openInputStream(files.getValue(zip))).use(::unpackSchedule)
                    else {
                        var freeBytes=16000000
                        files.mapValues { (_,uri) ->
                            val limit=minOf(2000000,freeBytes)
                            val bytes=requireNotNull(resolver.openInputStream(uri)).use { it.readNBytesCompat(limit+1) }
                            require(bytes.size in 1..limit) { "ESQ · size" }
                            freeBytes-=bytes.size
                            bytes
                        }
                    }
                readPlan(data,current,filters,cfg["lon"].toDoubleOrNull(),isoIndices(),refs)
            } }.onSuccess { if(it.size<=500)preview=it else message="> 500" }
                .onFailure { message="! "+it.message }
        }
    }
    val writer=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/xml")) { uri ->
        val data=pending
        if(uri!=null && data.isNotEmpty())jobs.launch {
            runCatching { withContext(Dispatchers.IO) {
                requireNotNull(resolver.openOutputStream(uri,"wt")).bufferedWriter().use { it.write(data) }
            } }.onSuccess { message=tr("已导出 ESQ","ESQ exported") }.onFailure { message="! "+it.message }
        }
    }
    Line {
        Key(tr("导入计划","Import plan"),Modifier.weight(1f),enabled=free) {
            message=""
            reader.launch(arrayOf("*/*"))
        }
        Key(tr("导出目标 ESQ","Export target ESQ"),Modifier.weight(1f),enabled=free) {
            runCatching {
                val active=steps.filter { it.name==target.name && it.ra==target.ra && it.dec==target.dec }
                require(active.isNotEmpty()) { tr("当前目标无序列","No jobs for this target") }
                pending=sequenceXml(active,filterNames(),isoByIndex=isoIndices())
                writer.launch("STRATUM.esq")
            }.onFailure { message="! "+it.message }
        }
    }
    PackKey { message=it }
    Label(message.ifEmpty { tr("可选 ZIP。单选 ESQ 套用当前目标，或同时选择 ESL 和对应 ESQ。导出当前目标全部张数，仅含拍摄参数。","ZIP or ESQ. ESQ uses current target. Select ESL together with its ESQs. Export includes capture settings and full counts only.") },dim,13,lines=5)
    Label(tr("引用 FITS 的任务请同时选择已解算的 J2000 TAN 原片。将以图像中心为目标，追加前核对坐标。","Select solved J2000 TAN FITS references alongside the plan. Verify image centers before import."),dim,lines=4)
    if(preview.isNotEmpty()) Sheet("Ekos  /  "+preview.size,{ preview=emptyList() }) {
        Label(tr("仅追加，不自动运行。需手动授权计划中的指向、旋转和自动化。忽略路径、脚本和设备配置。","Append listed values only. Check pointing, rotation, automation and limits separately. Paths, scripts and device profiles ignored."),console.warning,15,lines=6)
        val limits=preview.map {it.recipe().values.filterKeys {k->k in ekosLimitFields}}.filter {it.isNotEmpty()}.distinct()
        var keepLimits by remember(preview){mutableStateOf(true)}
        val conflicts=preview.flatMap{it.recipe().conflictingLimits()}.distinct()
        var dropConflict by remember(preview){mutableStateOf(false)}
        if(keepLimits && conflicts.isNotEmpty()){
            Label(tr("ESL 未授权对应步骤，不能直接沿用这些限制。可仅移除冲突项，或返回桌面修改步骤。","Missing ESL steps. Remove conflicting limits only or edit the desktop plan.")+" "+conflicts.joinToString(),console.warning,lines=8)
            Key(tr("仅移除冲突限制","Remove only conflicting limits"),hot=dropConflict){dropConflict=!dropConflict}
        }
        if(limits.isNotEmpty()){
            Label(tr("已读取导星和重对焦限制。导星按角秒核对，需有效像素比例。计划须授权相应的导星、自动对焦步骤。","Imported guide limits use arcseconds and require a pixel scale. Enable the corresponding guide and autofocus steps."),console.warning,lines=5)
            for(values in limits)Label(Recipe(values).summary(),accent,lines=6)
            Key(if(keepLimits)tr("沿用 ESQ 限制","Use ESQ limits") else tr("忽略 ESQ 限制，仅用本机设置","Ignore ESQ limits, use local settings"),hot=keepLimits){keepLimits=!keepLimits}
        }
        val formats=preview.mapNotNull{it.recipe().values["sensorFormat"]}.distinct()
        if(formats.isNotEmpty())Label(tr("执行时将切换支持的采集格式并复核，请确认相机设置","Supported capture formats will switch and be verified before exposure")+" · "+formats.joinToString(),console.warning,lines=4)
        if(preview.any {it.recipe()["iso"]!=""})Label(tr("ISO 依当前相机列表解析，核对数值再追加。","Verify ISO against the connected camera before adding."),console.warning,lines=3)
        if(preview.any {it.recipe()["transfer"]=="LOCAL"})Label(tr("LOCAL 只保存在相机主机，确认主机目录。","LOCAL saves on the INDI host only. Verify the destination."),console.warning,lines=3)
        if(preview.any { it.planned()==null })Label(tr("含循环任务，会持续运行至截止时间或手动停止。","Contains looping jobs. Stop manually unless a deadline is set."),console.warning,lines=4)
        val rows=when {
            !keepLimits -> preview.map {row->row.copy(settings=Recipe(row.recipe().values-ekosLimitFields.toSet()).pack())}
            dropConflict -> preview.map {it.withoutConflictingLimits()}
            else -> preview
        }
        Key(tr("确认追加到队列","Append to queue"),Modifier.fillMaxWidth(),true,free&&(!keepLimits||conflicts.isEmpty()||dropConflict)) {
            queue { addAll(rows) }
            preview=emptyList()
        }
        LazyColumn(Modifier.heightIn(max=350.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            items(rows) { s ->
            Label("P"+s.priority+" · "+s.name+"   "+s.ra.f(4)+"° "+s.dec.f(4)+"°   "+s.total+" × "+s.seconds+" s   F"+s.filter+"   "+s.recipe().summary(),white,14,lines=8)
            }
        }
    }
}

@Composable
private fun Rig.Trend(logs:List<String>) {
    val records=remember(logs) { frameStats(logs).asReversed() }
    val all=records.filter { it.kind=="LIGHT" }
    if(all.isEmpty())return
    var selected by remember { mutableStateOf<String?>(null) }
    var metric by remember {mutableIntStateOf(0)}
    val metrics=listOf("HFR","★","RMS","BG","σ")
    val list=all.filter { selected==null || it.target==selected }
    val points=list.map {when(metric){1->it.stars?.toDouble();2->it.rms;3->it.sky;4->it.noise;else->it.hfr}}
    val top=points.filterNotNull().maxOrNull()?:0.0
    val good=console.good
    val warning=console.warning
    val grid=dim.copy(.35f)
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        Key(tr("全部亮场","Lights"),hot=selected==null) { selected=null }
        for(t in all.map { it.target }.distinct()) Key(t,hot=selected==t) { selected=t }
    }
    Line {
        Label(tr("最近 500 条记录","Last 500 events")+"   ·   "+list.size+"   /   "+(list.sumOf { it.seconds }/60).f(1)+" min",white,14,Modifier.weight(1f),lines=2)
    }
    Label(tr("确认计入计划","Counted in queue")+" · "+list.filter {it.accepted==true}.sumOf {it.seconds}.f(1)+" s   "+tr("待核对","Review")+" · "+list.count {it.accepted==false})
    Line{
        metrics.forEachIndexed {i,key->Key(key,Modifier.weight(1f),metric==i){metric=i}}
    }
    if(top>0) {
        val med=points.filterNotNull().median()
        Label(metrics[metric]+"   0 – "+top.f()+"   ·   "+tr("中位","Median")+" "+med.f()+"    /    "+tr("导星异常","Guide alerts")+" "+list.count { it.flagged },dim,13,lines=3)
        Canvas(Modifier.fillMaxWidth().height(104.dp).background(Ink).padding(6.dp)) {
            val w=size.width/maxOf(1,list.size-1)
            for(i in 0..4) {
                val y=i*size.height/4
                drawLine(grid,androidx.compose.ui.geometry.Offset(0f,y),androidx.compose.ui.geometry.Offset(size.width,y))
            }
            fun point(i:Int,v:Double)=androidx.compose.ui.geometry.Offset(w*i,size.height*(1-(v/top).toFloat()))
            points.forEachIndexed { i,v ->
                if(v!=null) {
                    val pos=point(i,v)
                    if(i>0)points[i-1]?.let { drawLine(good,point(i-1,it),pos,1.5.dp.toPx()) }
                    drawCircle(if(list[i].flagged)warning else good,3.dp.toPx(),pos)
                }
            }
        }
        Line { Label(list.first().time,dim,12,Modifier.weight(1f));Label(list.last().time,dim,12) }
    }
}

@Composable
private fun Rig.PackKey(report:(String)->Unit) {
    var open by remember { mutableStateOf(false) }
    var data by remember { mutableStateOf<ByteArray?>(null) }
    val jobs=rememberCoroutineScope()
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val zip=data
        data=null
        if(zip!=null && uri!=null)jobs.launch {
            runCatching { withContext(Dispatchers.IO) {
                requireNotNull(app.contentResolver.openOutputStream(uri,"wt")).use { it.write(zip) }
            } }.onSuccess { report(tr("已导出整套计划","Plan exported")) }.onFailure { report("! "+it.message) }
        } else if(uri!=null) report(tr("请重新导出","Export again"))
    }
    Key(tr("导出整套计划 · ESL + ESQ","Export plan · ESL + ESQ")+"  ›",Modifier.fillMaxWidth(),
        enabled=steps.isNotEmpty() && !busy && !guiding && data==null) { open=true }
    if(open)Sheet("Ekos   /   ZIP",{open=false}) {
        var unfinished by remember { mutableStateOf(true) }
        val selection=if(unfinished)steps.filter { it.remaining() } else steps
        val conflicts=selection.filter {it.deadlineConflict()}
        var policy by remember(conflicts){mutableStateOf(DeadlineExport.REQUIRE_CHOICE)}
        val filters=filterNames()
        val defaults=taskNames.filterKeys { cfg.yes(it) }.values.toSet()
        var issue by remember { mutableStateOf("") }
        Columns({
            Section(tr("导出范围","INCLUDE"))
            Line {
                Key(tr("未完成","Open"),Modifier.weight(1f),unfinished) { unfinished=true }
                Key(tr("全部","All"),Modifier.weight(1f),!unfinished) { unfinished=false }
            }
            Label(tr("序列","Jobs")+" × "+selection.size+"   ·   "+defaults.joinToString(" "),accent,lines=3)
            Label(tr("导出原始张数与轮次，不复制已拍进度。桌面解压后检查站点、滤镜、存储目录和自动化。","Exports full counts and cycles. Review site, filters, paths and automation after extraction."),dim,lines=6)
        },{
            if(conflicts.isNotEmpty()){
                Label(tr("桌面端只支持一种结束条件。请选择保留张数（不限制时间）或保留截止时间（循环至截止）。","Ekos can keep counts without a deadline, or loop until the deadline.")+" · "+conflicts.joinToString {it.name},console.warning,lines=6)
                Line {
                    Key(tr("保留张数","Counts"),Modifier.weight(1f),policy==DeadlineExport.KEEP_COUNT){policy=DeadlineExport.KEEP_COUNT}
                    Key(tr("循环至截止","Until deadline"),Modifier.weight(1f),policy==DeadlineExport.KEEP_TIME){policy=DeadlineExport.KEEP_TIME}
                }
            }
            if(selection.any {it.recipe()["iso"].isNotEmpty() && it.recipe()["iso"] !in isoIndices().values})
                Label(tr("有 ISO 无法映射到桌面索引，请在 Ekos 核对。","Some ISO values lack an index. Verify in Ekos."),console.warning,lines=3)
            Section(tr("桌面 KStars","DESKTOP KSTARS"))
            Field("ekosFolder",tr("解压到桌面的绝对路径","Absolute extraction folder"))
            Label(tr("如 /home/astro/STRATUM。解压到这个目录再打开 STRATUM.esl。每日时段、机械角与焦点位置仅平板回读。桌面延时向上取整，太阳高度统一用天文暮光。","Example /home/astro/STRATUM. Extract there and open STRATUM.esl. Daily windows, mechanical angle and focus position are tablet only. Ekos delay rounds up and twilight uses −18°."),console.warning,lines=9)
            if(issue.isNotEmpty())Label(issue,console.warning,lines=3)
            Key(tr("生成 ZIP","Create ZIP"),Modifier.fillMaxWidth(),true,selection.isNotEmpty() && !busy && (conflicts.isEmpty() || policy!=DeadlineExport.REQUIRE_CHOICE)) {
                val folder=cfg["ekosFolder"]
                jobs.launch {
                    runCatching { withContext(Dispatchers.Default) { schedulePack(selection,filters,folder,defaults,policy,isoIndices()) } }
                        .onSuccess { data=it;open=false;picker.launch("STRATUM.zip") }.onFailure { issue="! "+it.message }
                }
            }
        })
    }
}
