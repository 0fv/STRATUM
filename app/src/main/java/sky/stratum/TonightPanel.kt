package sky.stratum

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.*
import java.time.*
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.*

private val clockFormat = DateTimeFormatter.ofPattern("HH:mm")
private fun SkyTick.local(zone: ZoneId) = Instant.ofEpochMilli(ms).atZone(zone)
private fun NightSky.range(w: SkyWindow, zone: ZoneId) =
    ticks[w.first].local(zone).format(clockFormat) + "–" + ticks[w.last].local(zone).format(clockFormat)

@Composable
fun Rig.Tonight(nav: (Int) -> Unit) {
    val site = runCatching { cfg.limits() }.getOrNull()
    var editingSite by rememberSaveable { mutableStateOf(site==null) }
    if (site == null || editingSite) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Section(tr("今夜可观测", "TONIGHT"))
            Label(tr("请先核对观测地点、上下限、时角和地平线。","Check the site, altitude limits, hour angle and horizon."))
            SitePanel()
            MountKey()
            Key(tr("开始筛选","Show tonight"),Modifier.fillMaxWidth(),true,site!=null) { editingSite=false }
            Key(tr("返回目标","Back to targets")) { nav(2) }
        }
        return
    }
    val zone = ZoneId.systemDefault()
    val today = remember(site,zone) {
        runCatching { nightDate(ZonedDateTime.now(zone),site) }.getOrDefault(LocalDate.now(zone))
    }
    var date by rememberSaveable { mutableLongStateOf(today.toEpochDay()) }
    val day = LocalDate.ofEpochDay(date)
    var group by rememberSaveable { mutableStateOf(SkyGroup.ALL) }
    var mag by rememberSaveable { mutableIntStateOf(10) }
    var half by rememberSaveable { mutableIntStateOf(0) }
    var sun by rememberSaveable { mutableIntStateOf(-12) }
    var moon by rememberSaveable { mutableIntStateOf(30) }
    var duration by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var filters by rememberSaveable { mutableStateOf(false) }
    var chosen by rememberSaveable { mutableStateOf("") }
    var pinned by rememberSaveable { mutableStateOf("") }
    var detail by rememberSaveable { mutableStateOf(false) }
    val catalog = targets
    val book = observations
    val saved = book.entries.keys
    var manage by rememberSaveable { mutableStateOf(false) }
    var editName by rememberSaveable { mutableStateOf("") }
    var pending by rememberSaveable { mutableStateOf(false) }
    val visible = remember(book.entries, pending) {
        if (pending) book.entries.filterValues { !it.seen }.keys else saved
    }
    if (manage) ManageLists(day, { manage = false }) {
        manage = false
        query = ""
        chosen = ""
        detail = false
        group = SkyGroup.SAVED
        pending = false
    }
    if (editName.isNotEmpty()) ObservationEditor(editName) { editName = "" }
    val filter = SkyFilter(sun,moon,half)
    val result by key(site,day,zone) {
        produceState<Result<NightSky>?>(null) {
            value = withContext(Dispatchers.Default) { runCatching { NightSky.load(site,day,zone) } }
        }
    }
    val sky = result?.getOrNull()
    val search = remember(sky, filter) { sky?.let { NightSearch(it,filter) } }
    val picks by key(search,catalog,group,mag,query,duration,if(group==SkyGroup.SAVED) visible else null) {
        produceState<List<NightPick>?>(null) {
            if (search != null && catalog.isNotEmpty()) {
                if (query.isNotBlank()) delay(150)
                value = withContext(Dispatchers.Default) {
                    search.find(catalog,group,visible,mag.takeIf { it>0 },query,duration)
                }
            }
        }
    }
    val pick = remember(picks,chosen) { picks?.firstOrNull { it.target.name == chosen } ?: picks?.firstOrNull() }
    val reference = remember(catalog,pinned) { catalog.firstOrNull { it.name == pinned } }
    val groups = listOf(tr("全部","All"),tr("星云","Nebulae"),tr("星系","Galaxies"),
        tr("星团","Clusters"),tr("恒星","Stars"),tr("清单","List"))
    val halves = listOf(tr("整夜","Night"),tr("前半夜","Evening"),tr("后半夜","Morning"))
    val listState = rememberLazyListState()
    // Keep the event outside the two layout branches. NightSky reloads after rotation.
    val selectedEvent = rememberSaveable(date,sun,moon,half,chosen) { mutableLongStateOf(-1L) }
    var cursorName by rememberSaveable(date,sun,moon,half) { mutableStateOf("") }
    var cursorStart by rememberSaveable(date,sun,moon,half) { mutableIntStateOf(-1) }
    var cursorIndex by rememberSaveable(date,sun,moon,half) { mutableIntStateOf(-1) }
    LaunchedEffect(group,query,mag,filter,day,duration,book.active,pending) { listState.scrollToItem(0) }

    if (filters) Sheet(tr("筛选条件","Filters"), { filters=false }) {
        Columns({
            Section(tr("对象类别","OBJECTS"))
            SkyGroup.entries.chunked(3).forEach { row ->
                Line {
                    row.forEach { g ->
                        Key(groups[g.ordinal],Modifier.weight(1f),group==g) { pending=false; group=g }
                    }
                }
            }
            Section(tr("最暗星等","MAGNITUDE LIMIT"))
            Line {
                listOf(6,8,10,12,0).forEach { m ->
                    Key(if(m==0) tr("不限","Any") else "$m",Modifier.weight(1f),mag==m,group!=SkyGroup.SAVED) { mag=m }
                }
            }
            Label(tr("清单包含本夜不可见和星等未知的天体。","Saved includes unavailable targets and unknown magnitudes."),dim,lines=3)
        },{
            Section(tr("当地时段","LOCAL TIME"))
            Line { halves.forEachIndexed { i,x -> Key(x,Modifier.weight(1f),i==half) { half=i } } }
            Section(tr("太阳最高高度","MAX SUN ALTITUDE"))
            Line { listOf(-6,-12,-18).forEach { v -> Key("$v°",Modifier.weight(1f),sun==v) { sun=v } } }
            Section(tr("最小月距","MIN MOON SEPARATION"))
            Line { listOf(0,30,60,90).forEach { v -> Key("$v°",Modifier.weight(1f),moon==v) { moon=v } } }
        })
        Key(tr("查看结果","Show results"),Modifier.fillMaxWidth(),true) { filters=false }
    }

    BoxWithConstraints(Modifier.fillMaxSize().padding(9.dp)) {
        val split = maxWidth >= 760.dp && maxWidth > maxHeight
        val stacked = !split && maxHeight >= 790.dp && maxWidth >= 540.dp
        val compact = !split && !stacked
        val short = maxHeight < 375.dp && WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
        BackHandler(compact && detail) { detail=false }
        @Composable
        fun list(m: Modifier) {
            Column(m,verticalArrangement=Arrangement.spacedBy(7.dp)) {
                Line {
                    OutlinedTextField(query,{ query=it },Modifier.weight(1f),singleLine=true,
                        label={ Text(tr("编号或名称","Name or ID"),fontSize=13.sp) })
                    if(query.isNotEmpty()) Key("×") { query="" }
                    Key(tr("筛选","Filter")+" ›") { filters=true }
                }
                if (!short) Line {
                    Key(if(group==SkyGroup.SAVED) tr("全部","All") else tr("清单","List")+" "+saved.size,
                        hot=group==SkyGroup.SAVED) { pending=false; group=if(group==SkyGroup.SAVED) SkyGroup.ALL else SkyGroup.SAVED }
                    Label(groups[group.ordinal]+"  /  "+(picks?.size?:"…")+
                        (if(mag>0 && group!=SkyGroup.SAVED) "  ≤$mag mag" else ""),white,13,Modifier.weight(1f))
                    Key(if(duration) tr("时长 ↓","Time ↓") else tr("星等 ↑","Mag ↑")) { duration=!duration }
                }
                if (!short) Line {
                    Key(listTitle() + "  ▾", Modifier.weight(1f)) { manage = true }
                    val count = book.entries.values.count { !it.seen }
                    Key(tr("待观测","Pending") + " $count", hot = pending && group == SkyGroup.SAVED) {
                        pending = group != SkyGroup.SAVED || !pending
                        group = SkyGroup.SAVED
                    }
                }
                if (!short) Label(halves[half]+"   ☉ ≤ $sun°   "+tr("月距","Moon")+" ≥ $moon°",dim,13)
                when {
                    result?.isFailure==true -> Label(tr("星历不可用，请更改日期","Ephemeris unavailable. Change date."),console.warning)
                    picks==null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    picks!!.isEmpty() -> Label(if(group==SkyGroup.SAVED && saved.isEmpty())
                        tr("在列表中点 ☆ 加入清单。","Tap ☆ in the list to save a target.")
                        else if (group == SkyGroup.SAVED && pending && visible.isEmpty())
                            tr("已全部观测。再点待观测可看完整清单。","All observed. Tap Pending to see the full list.")
                        else tr("无匹配项。请调整日期、筛选条件或搜索词。","No matches. Change date, filters or search."),dim,lines=4)
                    sky!=null -> LazyColumn(Modifier.weight(1f),state=listState,verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        items(picks!!,key={it.target.name}) { row ->
                            val t=row.target
                            val active=pick==row
                            val w=row.best
                            Row(Modifier.fillMaxWidth().background(if(active) console.panel else Ink)
                                .border(1.dp,if(active) accent else Edge.copy(.55f)).padding(5.dp),
                                verticalAlignment=Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).clickable { chosen=t.name;detail=true }
                                    .heightIn(min=56.dp).padding(horizontal=6.dp),verticalArrangement=Arrangement.Center) {
                                    Line {
                                        Label(t.name,if(active) accent else white,18,Modifier.weight(1f),true,lines=1)
                                        val record = book.entries[t.name]
                                        if (record?.seen == true) Tag(tr("已观测","Seen"), console.good)
                                        else if (!record?.notes.isNullOrEmpty()) Tag(tr("笔记","Note"), console.secondary)
                                        Label((t.magnitude?.f(1)?:"—")+" mag",dim,13)
                                    }
                                    Label(if(w==null) tr("无窗口","No window") else
                                        sky.range(w,zone)+"   "+w.altitude.f(0)+"°   "+w.minutes+"m",dim,13)
                                }
                                Bookmark(t.name)
                            }
                        }
                    }
                }
            }
        }
        @Composable
        fun info(m: Modifier) {
            Column(m.background(console.panel).border(1.dp,Edge).padding(10.dp)
                .verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(9.dp)) {
                if(compact) Key(tr("‹ 返回列表","‹ List")) { detail=false }
                if(sky!=null && pick!=null) {
                    NightDetail(sky,filter,pick,reference,zone,{ pinned=it },nav,{ editName=pick.target.name },selectedEvent,
                        if(cursorName==pick.target.name) cursorStart else -1,
                        if(cursorName==pick.target.name) cursorIndex else -1) { start, i ->
                        cursorName=pick.target.name
                        cursorStart=start
                        cursorIndex=i
                    }
                } else Label(tr("选择天体查看高度与可拍时段","Select a target to inspect its night"),dim)
            }
        }
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Line {
                if(this@BoxWithConstraints.maxWidth>=600.dp) Label(tr("今夜可观测","TONIGHT"),white,21,Modifier.weight(1f),true)
                if (this@BoxWithConstraints.maxWidth>=600.dp)
                    Key(tr("地点","Site")+"  "+site.lat.f(1)+"°  "+site.lon.f(1)+"°") { editingSite=true }
                Key("‹") { date-- }
                Key(day.toString(),if(this@BoxWithConstraints.maxWidth<600.dp) Modifier.weight(1f) else Modifier,day==today) { date=today.toEpochDay() }
                Key("›") { date++ }
                Key(tr("关闭","Close")) { nav(2) }
            }
            if(split) Row(Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                list(Modifier.width((this@BoxWithConstraints.maxWidth*.38f).coerceIn(310.dp,440.dp)).fillMaxHeight())
                info(Modifier.weight(1f).fillMaxHeight())
            } else {
                if(stacked || detail) info(Modifier.fillMaxWidth().weight(if(stacked) 1.3f else 1f))
                if(stacked || !detail) list(Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}

@Composable
private fun Rig.NightDetail(sky: NightSky, filter: SkyFilter, pick: NightPick, reference: Target?,
                            zone: ZoneId, pin: (String)->Unit, nav: (Int)->Unit, edit: ()->Unit,
                            eventState: MutableLongState, start: Int, cursor: Int, inspect: (Int,Int)->Unit) {
    val t = pick.target
    val other = reference?.takeUnless { it==t }
    val ticks = sky.ticks
    val window = pick.windows.firstOrNull { it.first==start } ?: pick.best
    val index = cursor.takeIf { it in ticks.indices } ?: window?.peak ?: ticks.lastIndex/2
    val site = sky.site
    val daily = remember(sky,t) { sky.eventsFor(t) }
    var selected by eventState
    val event = daily.events.firstOrNull { it.ms == selected }
    val tick = remember(sky,index,event) {
        if (event == null) ticks[index] else {
            val bodies = solarSystem(event.ms)
            fun altitude(body: Target) = body.date(event.ms).alt(site.lat,site.lon,event.ms)
            SkyTick(event.ms, altitude(bodies[0]), bodies[3], altitude(bodies[3]))
        }
    }
    val position = (tick.ms - ticks.first().ms) / 600000f
    fun height(body: Target, samples: List<Double>) = if (event == null) samples[index]
        else body.date(sky.midnight).alt(site.lat,site.lon,tick.ms)


    fun track(o: Target): List<Double> {
        val eod=o.date(sky.midnight)
        return ticks.map { eod.alt(site.lat,site.lon,it.ms) }
    }
    val heights = remember(t,sky) { track(t) }
    val second = remember(other,sky) { other?.let { track(it) } }
    // Millisecond rounding at a horizon crossing can otherwise render as −0.0°.
    val altitude = when (event?.kind) {
        EventKind.RISE, EventKind.SET -> 0.0
        else -> height(t,heights)
    }
    val free = !busy && !guiding
    var confirm by remember(t,window,sky,filter) { mutableStateOf(false) }
    fun useTarget() {
        target=t
        solution=null
        blindResult=null
        cfg["hideMap"]="0"
        queueEditor=null
    }
    Line {
        Column(Modifier.weight(1f)) {
            Label(t.name,white,23,bold=true)
            Label(tr(t.alias,t.alias.dropWhile { it.code>127 || it.isWhitespace() }).trim(),dim,13,lines=1)
        }
        val record = observations.entries[t.name]
        Key(if (record?.seen == true) tr("已观测","Seen") else tr("记笔记","Notes"), hot = record?.seen == true) { edit() }
        Key(if(reference==null) tr("固定对比","Compare") else tr("取消对比","Unpin"),hot=reference!=null) {
            pin(if(reference==null) t.name else "")
        }
    }
    if(reference!=null) Label(if(other==null) tr("已固定，点选另一个天体进行对比","Pinned. Select another target to compare.")
        else "┄  "+other.name+"   "+height(other,second!!).f(1)+"°",console.secondary,14)
    Line {
        Label(tick.local(zone).format(DateTimeFormatter.ofPattern("MM-dd HH:mm xxx")),white,14,Modifier.weight(1f))
        Label("ALT "+altitude.f(1)+"°",accent,17,bold=true)
    }
    AltitudeGraph(sky,filter,pick.windows,heights,second,position,altitude,zone) { selected=-1; inspect(start,it) }
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(7.dp),
        verticalAlignment=Alignment.CenterVertically) {
        if (daily.alwaysUp) Tag(tr("拱极不落","Circumpolar"),console.good)
        if (daily.alwaysDown) Tag(tr("终日不升","Never rises"),console.warning)
        for (e in daily.events) {
            val title = when(e.kind) {
                EventKind.RISE -> tr("升起","Rise")
                EventKind.TRANSIT -> tr("中天","Transit")
                EventKind.SET -> tr("落下","Set")
            }
            val time = Instant.ofEpochMilli(e.ms).atZone(zone)
            val next = if (e.ms >= sky.midnight) " (+1)" else ""
            Key("$title  " + time.format(clockFormat) + next, hot = event == e) { selected = e.ms }
        }
    }
    Label("☉ "+tick.sunAlt.f(1)+"°    ☾ "+tick.moonAlt.f(1)+"°    "+
        tr("月距 ","Sep ")+t.distance(tick.moon).f(1)+"°",white,14)
    if(window!=null) {
        Line {
            Label(tr("可拍时段","Windows"),white,15,bold=true)
            Label(tr("最高 ","Peak ")+window.altitude.f(1)+"°  /  "+
                ticks[window.peak].local(zone).format(clockFormat)+"   "+window.minutes+" min",console.good,14,Modifier.weight(1f))
        }
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(7.dp)) {
            pick.windows.forEach { w ->
                Key(sky.range(w,zone),hot=w==window) { selected=-1; inspect(w.first,w.peak) }
            }
        }
    } else Label(tr("所选时段没有连续可拍窗口","No continuous window for this period"),console.warning)
    val future = window!=null && ticks[window.last].ms>System.currentTimeMillis()
    val light = cfg["frameType"]=="LIGHT"
    Line {
        Key(tr("星图定位","Show on map"),Modifier.weight(1f),enabled=free) { useTarget();nav(2) }
        Key(tr("带入计划草稿","Use in draft"),Modifier.weight(1f),true,free && future && light) { confirm=true }
    }
    if(!light) Label(tr("在计划中切换到亮场后可带入草稿。","Select Light in the plan to use a window."),console.warning)
    else if(!future && window!=null) Label(tr("该时段已过","Window has ended"),console.warning)
    observations.entries[t.name]?.notes?.takeIf { it.isNotBlank() }?.let { Label(it,white,14,lines=4) }
    Label(tr("点事件定位，+1 表示次日。升落按几何地平线估算，不计折射和遮挡。底条为每 10 分钟检查的可拍时段。","Tap an event. +1 is tomorrow. Rise/set use the geometric horizon without refraction or obstructions. Bars show windows sampled every 10 min."),dim,13,lines=3)
    Label("LAT "+site.lat.f(2)+"°   LON "+site.lon.f(2)+"°   ALT "+site.min.f(0)+"–"+site.max.f(0)+"°   "+zone.id,dim,12)
    if(confirm && window!=null) {
        val from=ticks[window.first].ms
        val until=ticks[window.last].ms
        AlertDialog(onDismissRequest={confirm=false},title={Text(tr("更新计划草稿","Update plan draft")+" · "+t.name)},
            text={ Text(ticks[window.first].local(zone).toOffsetDateTime().toString()+"\n"+
                ticks[window.last].local(zone).toOffsetDateTime().toString()+"\n"+
                tr("太阳 ≤ ${filter.sun}°，月距 ≥ ${filter.moon}°。替换草稿日期与天文条件，清空每日时段、额外高度下限和月高上限。保留站点限位和拍摄参数。需自行开启自动指向并添加序列。不会执行计划。",
                    "Sun ≤ ${filter.sun}°, Moon separation ≥ ${filter.moon}°. Replaces draft dates and sky limits. Clears daily hours, extra altitude floor and Moon altitude cap. Keeps site limits and camera settings. Enable GoTo and add the job separately. No execution.")) },
            confirmButton={ TextButton({
                if (System.currentTimeMillis()<until) {
                    useTarget()
                    filter.draftWindow(from,until).forEach { (k,v) -> cfg[k]=v }
                    nav(6)
                } else log(tr("时段已过","Window has ended"))
                confirm=false
            },enabled=free && light) { Text(tr("更新草稿","Update draft")) } },
            dismissButton={ TextButton({confirm=false}) { Text(tr("取消","Cancel")) } })
    }
}

@Composable
private fun AltitudeGraph(sky: NightSky, filter: SkyFilter, windows: List<SkyWindow>,
                          heights: List<Double>, other: List<Double>?, position: Float, altitude: Double,
                          zone: ZoneId, move: (Int)->Unit) {
    val c=console
    val ticks=sky.ticks
    val last=ticks.lastIndex
    val labels=(0..4).map { (last*it/4f).roundToInt() }
    val latest by rememberUpdatedState(move)
    Column {
        Row {
            Column(Modifier.height(164.dp).width(33.dp),verticalArrangement=Arrangement.SpaceBetween) {
                listOf("90°","45°","0°","−45","−90").forEach { Label(it,dim,11) }
            }
            Canvas(Modifier.weight(1f).height(164.dp).background(Ink)
                .pointerInput(last) { detectTapGestures { latest((it.x/size.width*last).roundToInt().coerceIn(0,last)) } }
                .pointerInput(last) {
                    detectHorizontalDragGestures { change,_ ->
                        change.consume()
                        latest((change.position.x/size.width*last).roundToInt().coerceIn(0,last))
                    }
                }) {
                val step=size.width/last
                val pad=8.dp.toPx()
                fun y(alt:Double) = pad + ((90-alt.coerceIn(-90.0,90.0))/180).toFloat()*(size.height-2*pad)
                var shadeStart = -1
                for(i in 0..last) {
                    if(i<last && !filter.dark(ticks[i],sky.midnight)) {
                        if(shadeStart<0) shadeStart=i
                    } else if(shadeStart>=0) {
                        drawRect(c.line.copy(.28f),Offset(shadeStart*step,0f),Size((i-shadeStart)*step,size.height))
                        shadeStart=-1
                    }
                }
                for(i in labels) drawLine(c.line.copy(.7f),Offset(i*step,0f),Offset(i*step,size.height))
                for(a in -90..90 step 45) drawLine(if(a==0)c.dim else c.line,Offset(0f,y(a.toDouble())),Offset(size.width,y(a.toDouble())))
                fun curve(values: List<Double>,color:Color,dash:Boolean) {
                    val path=Path()
                    values.forEachIndexed { i,alt ->
                        if(i==0)path.moveTo(0f,y(alt)) else path.lineTo(i*step,y(alt))
                    }
                    drawPath(path,color,style=Stroke(2.dp.toPx(),pathEffect=if(dash)
                        PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(),4.dp.toPx())) else null))
                }
                if(other!=null) curve(other,c.secondary,true)
                curve(heights,c.accent,false)
                windows.forEach { w ->
                    drawRect(c.good,Offset(w.first*step,size.height-5.dp.toPx()), Size((w.last-w.first)*step,5.dp.toPx()))
                }
                drawLine(c.fg,Offset(position*step,0f),Offset(position*step,size.height),1.dp.toPx())
                drawCircle(c.fg,4.dp.toPx(),Offset(position*step,y(altitude)))
            }
        }
        Row(Modifier.fillMaxWidth().padding(start=30.dp),horizontalArrangement=Arrangement.SpaceBetween) {
            labels.forEach { Label(ticks[it].local(zone).format(clockFormat),dim,12) }
        }
    }
}
