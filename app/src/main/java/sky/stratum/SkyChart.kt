package sky.stratum

import android.graphics.Paint
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.*
import kotlin.math.*

internal class SkyIndex(raw:ByteArray) {
    // stars.dat is in magnitude order. Keep positions in unit-vector form.
    val rows=FloatArray(raw.size/8*3)
    init {
        val input=java.nio.ByteBuffer.wrap(raw)
        for(i in rows.indices step 3) {
            val a=input.float*rad; val d=input.float*rad
            rows[i]=(cos(a)*cos(d)).toFloat()
            rows[i+1]=(sin(a)*cos(d)).toFloat()
            rows[i+2]=sin(d).toFloat()
        }
    }
    fun points(t:Target,span:Double):List<Star> {
        val z=t.direction()
        val e=Ray(-sin(t.ra*rad),cos(t.ra*rad),0.0)
        val n=z cross e
        val cut=cos(atan(span*2))
        val last=if(span>.4) min(rows.size,45000) else rows.size
        return buildList {
            for(i in 0 until last step 3) {
                val x=rows[i];val y=rows[i+1];val b=rows[i+2]
                val dot=z.x*x+z.y*y+z.z*b
                if(dot<cut)continue
                add(Star((e.x*x+e.y*y)/dot,(n.x*x+n.y*y+n.z*b)/dot,i/3.0))
            }
        }
    }
}

@Composable
fun Rig.SkyChart(modifier:Modifier,full:Boolean,toggle:()->Unit) {
    val c=console
    val index by produceState<SkyIndex?>(null) {
        value=withContext(Dispatchers.IO){ SkyIndex(app.assets.open("stars.bin").use { it.readBytes() }) }
    }
    val solar by produceState(emptyList<Target>()) {
        while(isActive) {
            value=withContext(Dispatchers.Default) { runCatching { solarSystem(System.currentTimeMillis()) }.getOrDefault(emptyList()) }
            delay(60000)
        }
    }
    var center by remember { mutableStateOf(target) }
    var fov by remember { mutableDoubleStateOf(26.0) }
    val orbit=moving
    val lat=cfg["lat"].toDoubleOrNull()
    val lon=cfg["lon"].toDoubleOrNull()
    val height=cfg["elevation"].ifBlank { "0" }.toDoubleOrNull()
    val trail by produceState<List<Target?>>(emptyList(),orbit,lat,lon,height) {
        value=emptyList()
        val o=orbit?:return@produceState
        if(lat==null || lon==null || height==null)return@produceState
        val period=if(o.satellite!=null)2000L else if(o.planet==3)3600000L else 86400000L
        while(isActive) {
            val now=System.currentTimeMillis()
            value=withContext(Dispatchers.Default) {
                (-8..8).map { i->runCatching { o.j2000(now+i*period,lat,lon,height) }.getOrNull() }
            }
            delay(if(o.satellite!=null)1000L else 30000L)
        }
    }
    val t=target
    LaunchedEffect(t) { center=t }
    LaunchedEffect(trail,orbit) {
        if(orbit!=null && moving==orbit)trail.getOrNull(8)?.let { center=it }
    }
    val grid=runCatching { cfg.grid() }.getOrNull()
    val chart=remember(center) { Chart(center) }
    val span=tan(fov*rad/2)
    val photo=cfg.yes("photoSky")
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val backdrop=if(photo) skyBackdrop(app.assets,chart,span,viewport,cfg.yes("night")) else null
    val showPhoto=backdrop?.ready==true
    var listMode by rememberSaveable { mutableStateOf(false) }
    val annotated=listMode || !showPhoto || !cfg.yes("hidePhotoLabels")
    val stars by produceState(emptyList<Star>(),index,center,fov,showPhoto) {
        if(showPhoto) {
            value=emptyList()
            return@produceState
        }
        val data=index?:return@produceState
        value=withContext(Dispatchers.Default) { data.points(center,span) }
    }
    val bounds=skyEdges(if(cfg.yes("showBounds"))"bounds" else "",chart,span)
    val culture=cfg["skyLines"].takeIf {it in listOf("western","chinese")}.orEmpty()
    val figures=skyEdges(culture,chart,span)
    val transients by produceState(emptyList<Target>(),cfg["snTimestamp"],cfg["snVisible"]){
        value=if(!cfg.yes("snVisible"))emptyList() else withContext(Dispatchers.IO){
            runCatching {readTransients(java.io.File(app.filesDir,"supernova.csv").readText())}.getOrDefault(emptyList())
        }
    }
    val records = observations.entries
    val listed = remember(targets, records) { targets.filter { it.name in records } }
    val fixed = remember(t, targets) { targets.any { it.name == t.name && it.distance(t) < .001 } }
    var editName by rememberSaveable { mutableStateOf("") }
    if (editName.isNotEmpty()) ObservationEditor(editName) { editName = "" }
    val objects=remember(chart,targets,solar,transients,span,t,annotated,listMode,listed) {
        val limit=when { fov>35->600;fov>15->2400;else->Int.MAX_VALUE }
        val catalog = when {
            !annotated -> listOf(t)
            listMode -> listOf(t) + listed
            else -> listOf(t) + transients + solar + targets.take(limit)
        }
        catalog.asSequence().mapNotNull { o ->
            val p=chart.project(o)?:return@mapNotNull null
            if(abs(p.first)>span*1.7 || abs(p.second)>span*2.0) null else o to p
        }.distinctBy { it.first.name }.toList()
    }
    val live=runCatching { get(mount,"EQUATORIAL_EOD_COORD")?.fields?.let {
        Target("INDI",it.getValue("RA").toDouble()*15,it.getValue("DEC").toDouble()).date(back=true)
    } }.getOrNull()
    val currentObjects by rememberUpdatedState(objects)
    val chartFace = LocalConsoleFonts.current.chart
    val paint=remember(chartFace) { Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = chartFace } }
    val free=!busy && !guiding
    Column(modifier.background(Ink).clipToBounds().padding(6.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            Key("−") { fov=min(105.0,fov*1.7) }
            Key("+") { fov=max(.15,fov/1.7) }
            Key(tr("实拍底图","Sky photo"),hot=photo) { cfg["photoSky"]=if(photo)"0" else "1" }
            if(showPhoto && !listMode)Key(tr("标注","Labels"),hot=annotated) { cfg["hidePhotoLabels"]=if(annotated)"1" else "0" }
            Key(tr("星界","Borders"),hot=cfg.yes("showBounds")){cfg["showBounds"]=if(cfg.yes("showBounds"))"0" else "1"}
            Key(when(culture){"western"->tr("西方星座","Western");"chinese"->tr("中国星官","Chinese");else->tr("星座连线","Lines")},hot=culture.isNotEmpty()){
                cfg["skyLines"]=when(culture){""->"western";"western"->"chinese";else->""}
            }
            TransientKey(transients.size)
            if(orbit!=null)Key(tr("结束跟随","Stop follow"),Modifier,true) { moving=null;center=t }
            Key(t.name.take(15)) { moving=null;center=t }
            Key("FOV",enabled=grid!=null) {
                moving=null;center=t
                if(grid!=null)fov=(max(grid.width*grid.cols,grid.height*grid.rows)*1.8).coerceIn(.15,105.0)
            }
            if(live!=null) Key("INDI") { moving=null;center=live }
            Key(tr("清单","List") + " " + listed.size, hot=listMode) {
                listMode = !listMode
            }
            Key(if(full)tr("返回","Back") else tr("全屏","Full")) { toggle() }
        }
        Canvas(Modifier.weight(1f).fillMaxWidth().onSizeChanged { viewport=it }.border(1.dp,Edge).clipToBounds()
            .pointerInput(Unit) {
                detectTransformGestures { _,pan,zoom,_ ->
                    val unit=2*tan(fov*rad/2)/size.width
                    if(zoom==1f && pan!=Offset.Zero) {
                        moving=null
                        center=Chart(center).offset(pan.x*unit,pan.y*unit,"+")
                    }
                    fov=(fov/zoom).coerceIn(.15,105.0)
                }
            }.pointerInput(free) {
                detectTapGestures { at ->
                    if(!free)return@detectTapGestures
                    val scale=size.width/(2*tan(fov*rad/2))
                    val x=(size.width/2f-at.x)/scale
                    val y=(size.height/2f-at.y)/scale
                    val near=currentObjects.minByOrNull { hypot(it.second.first-x,it.second.second-y) }
                    val obj=near?.takeIf { hypot(it.second.first-x,it.second.second-y)*scale<23.dp.toPx() }?.first
                    val p=obj?:Chart(center).offset(x,y,"+")
                    if(p.name in bodies) {
                        log(p.name+"  J2000  "+p.ra.f(3)+"°  "+p.dec.f(3)+"°")
                    } else {
                        target=if(obj!=null)p else p.copy(name="J "+p.ra.f(3)+" "+p.dec.f(3))
                        solution=null;blindResult=null
                    }
                }
            }) {
            val unit=size.width/(2*span)
            fun pos(x:Double,y:Double)=Offset((size.width/2-x*unit).toFloat(),(size.height/2-y*unit).toFloat())
            backdrop?.draw?.invoke(this)
            val mid=pos(0.0,0.0)
            val step=listOf(.01,.05,.1,.25,.5,1.0,2.0,5.0,10.0,15.0,30.0).first { it>=fov/7 }
            val px=(tan(step*rad)*unit).toFloat()
            if(annotated) for(i in -10..10) {
                val dx=mid.x+i*px;val dy=mid.y+i*px
                drawLine(c.line.copy(.32f),Offset(dx,0f),Offset(dx,size.height))
                drawLine(c.line.copy(.32f),Offset(0f,dy),Offset(size.width,dy))
            }
            for(lines in listOf(bounds,figures)){
                val ink=if(lines===bounds)c.secondary.copy(.32f) else c.good.copy(.6f)
                for(i in lines.indices step 2){
                    val a=lines[i];val b=lines[i+1]
                    drawLine(ink,pos(a.x.toDouble(),a.y.toDouble()),pos(b.x.toDouble(),b.y.toDouble()),1.dp.toPx())
                }
            }
            if(!showPhoto) stars.forEach { p ->
                val radius=when {p.flux<90->2.4f;p.flux<1000->1.65f;p.flux<8500->1.0f;else->.62f}
                drawCircle(c.fg.copy(if(radius<1).52f else .9f),radius.dp.toPx(),pos(p.x,p.y))
            }
            val labels=mutableListOf<Rect>()
            paint.textSize=12.dp.toPx()
            if(showPhoto) paint.setShadowLayer(3.dp.toPx(),0f,0f,android.graphics.Color.BLACK)
            else paint.clearShadowLayer()
            if(orbit!=null && trail.getOrNull(8)!=null) {
                val track=trail.map { point -> point?.let { chart.project(it) }?.let { pos(it.first,it.second) } }
                track.zipWithNext().forEachIndexed { i,(a,b) ->
                    if(a!=null && b!=null)drawLine(c.good.copy(if(i<8).38f else .9f),a,b,1.6.dp.toPx())
                }
                track.getOrNull(8)?.let { v->
                    drawCircle(c.good,10.dp.toPx(),v,style=Stroke(2.dp.toPx()))
                    paint.color=c.good.toArgb()
                    val name=orbit.name.take(24)
                    val x=v.x+15.dp.toPx()
                    labels.add(Rect(x,v.y-paint.textSize,x+paint.measureText(name)+5.dp.toPx(),v.y+6.dp.toPx()))
                    drawContext.canvas.nativeCanvas.drawText(name,x,v.y,paint)
                }
            }
            objects.forEach { (o,p) ->
                if(o.name==orbit?.planet?.let { bodies[it] })return@forEach
                val v=pos(p.first,p.second)
                val planet=o.name in bodies
                val seen = listMode && records[o.name]?.seen == true
                val ink=when { o==t->c.accent;o.kind==254->c.warning;planet || seen->c.good;else->c.secondary }
                val radius=(if(o==t)11 else if(planet)7 else 4).dp.toPx()
                if(v.x in 0f..size.width && v.y in 0f..size.height) {
                    drawCircle(ink,radius,v,style=Stroke(if(o==t)2.dp.toPx() else 1.dp.toPx()))
                    val name = when {
                        planet -> tr(o.alias,o.name)
                        o.kind==254 -> o.name+(o.magnitude?.let {" "+it.f(1)}?:"")
                        seen -> "✓ " + o.name
                        else -> o.name
                    }
                    val x=v.x+radius+4.dp.toPx()
                    val box=Rect(x,v.y-paint.textSize,x+paint.measureText(name)+10.dp.toPx(),v.y+6.dp.toPx())
                    if(labels.size<32 && labels.none { it.overlaps(box) }) {
                        labels.add(box)
                        if(showPhoto) drawRect(Ink.copy(.57f),Offset(x-2.dp.toPx(),box.top),
                            Size(paint.measureText(name)+4.dp.toPx(),paint.textSize+3.dp.toPx()))
                        paint.color=ink.toArgb()
                        drawContext.canvas.nativeCanvas.drawText(name,x,v.y,paint)
                    }
                }
            }
            if(grid!=null)runCatching { grid.tiles(t) }.getOrNull()?.forEach { tile ->
                val p=chart.project(tile)?:return@forEach
                val path=Path()
                for((i,corner) in listOf(-1 to -1,1 to -1,1 to 1,-1 to 1).withIndex()) {
                    val (x,y)=grid.rotate(grid.w*corner.first/2,grid.h*corner.second/2)
                    val v=pos(p.first+x,p.second+y)
                    if(i==0)path.moveTo(v.x,v.y) else path.lineTo(v.x,v.y)
                }
                path.close()
                drawPath(path,c.accent,style=Stroke(1.4.dp.toPx()))
            }
            live?.let { chart.project(it) }?.let {
                val v=pos(it.first,it.second)
                drawCircle(c.good,16.dp.toPx(),v,style=Stroke(2.dp.toPx()))
                drawLine(c.good,v-Offset(30f,0f),v+Offset(30f,0f),2f)
                drawLine(c.good,v-Offset(0f,30f),v+Offset(0f,30f),2f)
            }
            drawCircle(c.fg,2.dp.toPx(),mid)
            if(backdrop!=null) {
                val credit=when {
                    backdrop.failed -> tr("实拍图不可用 · 已显示星图","Photo unavailable · chart shown")
                    !showPhoto -> tr("读取离线瓦片…","Loading local tiles…")
                    else -> "NOIRLab/NSF/AURA/E. Slawik/M. Zamani"
                }
                val pad=6.dp.toPx()
                val available=size.width-2*pad
                val lines=buildList<String> {
                    if(showPhoto && fov<2.0) add(tr("低分辨率","Low resolution"))
                    if(showPhoto && paint.measureText(credit)>available) {
                        add(credit.substringBefore("E. Slawik"))
                        add("E. Slawik/M. Zamani")
                    } else add(credit)
                }
                val pitch=paint.textSize+pad
                val h=lines.size*pitch+pad
                drawRect(Ink.copy(.8f),Offset(0f,size.height-h),
                    Size(lines.maxOf { paint.measureText(it) }+2*pad,h))
                paint.color=c.fg.toArgb()
                lines.forEachIndexed { i,line ->
                    drawContext.canvas.nativeCanvas.drawText(line,pad,size.height-h+(i+1)*pitch,paint)
                }
            }
        }
        if (listMode) {
            val next = remember(listed, records, t) { nextUnseen(listed, records, t.name) }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement=Arrangement.spacedBy(7.dp), verticalAlignment=Alignment.CenterVertically) {
                Key(tr("退出清单","Exit list")) { listMode = false }
                if (fixed && orbit == null) {
                    Bookmark(t.name)
                    Key(t.name + " · " + tr("笔记","Notes"), hot=records[t.name]?.seen == true) { editName = t.name }
                }
                Key(tr("下个待观测","Next pending") + "  ›", enabled=free && next != null) {
                    if (next != null) {
                        target = next
                        solution = null
                        blindResult = null
                        queueEditor = null
                    }
                }
                Label(listTitle().take(18) + "  " + listed.count { records[it.name]?.seen == true } + "/" + listed.size, white)
            }
        }
        Label("N ↑   E ←    "+fov.f(2)+"°    α "+center.ra.f(3)+"°   δ "+center.dec.f(3)+"°",dim,12,lines=1)
    }
}

@Composable
fun Rig.TileKey() {
    var edit by remember { mutableStateOf(false) }
    Key(tr("拼图","Tiles")) { edit=true;cfg["hideMap"]="0" }
    if(edit) Sheet(tr("马赛克","Mosaic")+"   /   "+target.name,{edit=false}) {
        val grid=runCatching { cfg.grid() }
        val tiles=grid.mapCatching { it.tiles(target) }
        Columns({
            PairFields("gridX",tr("列数 1–9","Columns 1–9"),"gridY",tr("行数 1–9","Rows 1–9"))
            PairFields("overlap",tr("重叠 %","Overlap %"),"gridPA",tr("构图角 °","Sky PA °"))
            PairFields("width",tr("宽 px","Width px"),"height",tr("高 px","Height px"))
            Field("scale",tr("尺度 ″/px","Scale ″/px"))
        },{
            PairFields("exp",tr("曝光 s","Exposure s"),"count",tr("每格张数","Frames/tile"))
            RecipeKey()
            Toggle("tileAngle",tr("将构图角写到每块的天空位置角","Apply grid PA to all tile jobs"))
            Label(if(cfg.yes("tileAngle"))tr("仅对新分块生效，取代机械角。需开启指向、居中与旋转授权。","New tiles only. Overrides mechanical angle. Requires GoTo, Align and authorized rotation.") else tr("蛇形排序。仅旋转网格，需自行匹配相机方向。","Serpentine order. Match the camera to the grid manually."),dim,lines=5)
            Label(tiles.getOrNull()?.let { "${it.size} × "+(grid.getOrThrow().width.f(2))+"° × "+grid.getOrThrow().height.f(2)+"°" }
                ?:"! "+tiles.exceptionOrNull()?.message,console.good)
            Key(tr("加入全部分块","Add all tiles"),Modifier.fillMaxWidth(),true,
                tiles.isSuccess && !busy && !guiding && cfg["frameType"]=="LIGHT" && runCatching { cfg.draft(target) }.isSuccess) {
                val fields=if(cfg.yes("tileAngle"))object:CaptureFields by cfg{
                    override fun get(k:String)=when(k){"angle"->"";"skyPA"->cfg["gridPA"];else->cfg[k]}
                } else cfg
                if(add(tiles.getOrThrow(),draft=fields))edit=false
            }
        })
    }
}
