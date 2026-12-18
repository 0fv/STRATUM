package sky.stratum

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.collect

class MainActivity : ComponentActivity() {
    override fun onPause() {
        (application as Sky).rig.mountPress?.release()
        super.onPause()
    }

    override fun onStop() {
        if (!isChangingConfigurations) (application as Sky).rig.guideFocus?.stop()
        super.onStop()
    }

    override fun onNewIntent(intent:android.content.Intent){
        super.onNewIntent(intent)
        if(intent.action=="sky.stratum.ALERT")(application as Sky).rig.alarms.show=true
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.BLACK),
            navigationBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.BLACK),
        )
        val rig = (application as Sky).rig
        if(intent.action=="sky.stratum.ALERT")rig.alarms.show=true
        setContent {
            val base=androidx.compose.ui.platform.LocalDensity.current
            val scale=if(rig.cfg.yes("outdoor"))rig.cfg["fieldScale"].toFloatOrNull()?.coerceIn(1f,1.22f)?:1.14f else 1f
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides Density(base.density*scale,base.fontScale)){
                ConsoleTheme(rig.cfg.yes("night")){
                    Box {
                        rig.Screen()
                        if(rig.deep.siril.visible)rig.deep.SirilSheet()
                        if(rig.cfg.yes("night"))Box(Modifier.matchParentSize().background(Color.Black.copy(alpha=1f-(rig.cfg["redLevel"].toFloatOrNull()?:1f).coerceIn(.35f,1f))))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Rig.Screen() {
    var page by rememberSaveable { mutableIntStateOf(0) }
    var returnPage by rememberSaveable { mutableIntStateOf(-1) }
    var stage by rememberSaveable { mutableStateOf<FieldStage?>(null) }
    var wizard by rememberSaveable { mutableStateOf(false) }
    val focusConfig = listOf(cam, guider, head.toString(), external.toString(), cfg["focus"])
    var previousConfig by remember { mutableStateOf(focusConfig) }
    LaunchedEffect(stage, focusConfig) {
        if (stage != FieldStage.FOCUS || previousConfig != focusConfig) dualFocus = DualFocus()
        previousConfig = focusConfig
    }
    var full by rememberSaveable { mutableStateOf(false) }
    var tonight by rememberSaveable { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(full || tonight) {
        full = false
        tonight = false
    }
    fun go(dest:Int){page=dest;full=false;tonight=false;wizard=false}
    LaunchedEffect(requestedPage){if(requestedPage>=0){go(requestedPage);requestedPage=-1}}
    ConnectionAlerts()
    if(alarms.show)Alerts { if(!deep.running){wall.inDesk=false;if(deep.visible)deep.close();go(it)} }
    val focusSession = guideFocus
    LaunchedEffect(page, online, guiding, guider, head, external, cam, phd.connected, deep.visible) {
        if (page != 5 || deep.visible || !online || guiding || phd.connected || focusSession?.device != guider ||
            focusSession.head != head || (!head && guider == cam)) {
            focusSession?.stop()
            guideFocus = null
        }
    }
    if(deep.visible){
        if(wall.inDesk)Box(Modifier.fillMaxSize().background(Ink).safeDrawingPadding()){
            Desk31 {wall.inDesk=false}
        } else deep.Workspace()
        return
    }
    val preview = focusSession?.reading?.takeIf {
        page == 5 && !guiding && online && focusSession.device == guider && focusSession.head == head
    }
    val guideViewport = remember(focusSession) { ViewPort31() }
    val names =
        listOf(
            tr("设备", "Rig"),
            tr("拍摄", "Capture"),
            tr("目标", "Targets"),
            tr("对焦", "Focus"),
            tr("极轴", "Polar"),
            tr("导星", "Guide"),
            tr("计划", "Plan"),
            tr("图库", "Files"),
            tr("设置", "Setup"),
            tr("校准","Calibration"),
        )
    val night = cfg.yes("night")
    val codes = listOf("RIG", "CAPTURE", "TARGETS", "FOCUS", "POLAR", "GUIDE", "PLAN", "FILES", "SETUP","CALIBRATION")
    val order=listOf(0,1,2,3,4,5,6,7,9,8)
    val c = console
    BoxWithConstraints(Modifier.fillMaxSize().background(Ink).safeDrawingPadding()) {
        val wide = maxWidth >= 740.dp
        val rail = maxWidth >= 1000.dp
        val tall = maxHeight > 580.dp
        val compact=maxWidth<530.dp
        @Composable
        fun nav(i: Int) {
            val active = i == page
            val anchor = remember { BringIntoViewRequester() }
            LaunchedEffect(active, rail, names[i]) {
                if (active) {
                    withFrameNanos { }
                    anchor.bringIntoView()
                }
            }
            val fg = if (active) Ink else accent
            Row(
                Modifier.then(if (rail) Modifier.fillMaxWidth() else Modifier)
                    .background(if (active) accent else Ink)
                    .border(1.dp, if (active) accent else Edge.copy(.58f))
                    .bringIntoViewRequester(anchor)
                    .selectable(selected = active, role = Role.Tab, onClick = {
                        returnPage=-1
                        tonight = false
                        page = i
                        full = false
                    })
                    .heightIn(min = if (rail) 54.dp else 48.dp)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Label((order.indexOf(i)+1).toString().padStart(2,'0'), fg, 13)
                Spacer(Modifier.width(8.dp))
                Label(names[i], if (active) Ink else white, 15, bold = true)
            }
        }
        val immersive=page==7&&full&&!online&&!guiding
        Column {
            if(!immersive)Row(
                Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Image(painterResource(R.drawable.console_mark), null, Modifier.size(32.dp),
                    colorFilter = ColorFilter.tint(accent))
                if(!compact)Label("STRATUM", accent, if (this@BoxWithConstraints.maxWidth < 345.dp) 18 else 22, Modifier.widthIn(max = 116.dp), true, lines = 1)
                if (wide) {
                    Stripes(Modifier.width(44.dp).height(15.dp), Edge)
                    Label("OBSERVATORY   /   "+BuildConfig.VERSION_NAME, dim, 12, bold = true)
                }
                Spacer(Modifier.weight(1f))
                if(this@BoxWithConstraints.maxWidth>=1110.dp)TopMetrics()
                if (wide) LocalClock()
                if(!wizard)FieldShortcuts(names,page,::go)
                Key(if(alarms.latest.isNotEmpty())"! "+alarms.history.size else tr("提醒","Alerts"),danger=alarms.latest.isNotEmpty()){alarms.show=true}
                Tag(if (online) "INDI" else if (trying) "LINK…" else "OFF",
                    if (online) c.good else if (trying) accent else dim)
                Key(if (night) "R+" else "R−", hot = night) {
                    cfg["night"] = if (night) "0" else "1"
                }
                Key(tr("EN", "中文")) { cfg["lang"] = tr("en", "zh") }
            }
            HorizontalDivider(color = accent)
            if(this@BoxWithConstraints.maxWidth<1110.dp && !full && (online||guiding||cfg.yes("outdoor")))Row(Modifier.padding(horizontal=8.dp).horizontalScroll(rememberScrollState())){TopMetrics()}
            if (!rail && !full && !wizard)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    order.forEach { nav(it) }
                }
            Row(Modifier.weight(1f)) {
                if (rail && !full && !wizard)
                    Column(Modifier.width(116.dp).verticalScroll(rememberScrollState())) {
                        order.forEach { nav(it) }
                    }
                @Composable
                fun panel(m: Modifier) {
                    Column(
                        m.background(c.panel).border(1.dp, Edge)
                            .padding(horizontal = 14.dp)
                            .verticalScroll(key(page) { rememberScrollState() }),
                        verticalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        Spacer(Modifier.height(1.dp))
                        Line {
                            Label((order.indexOf(page)+1).toString().padStart(2,'0'), Ink, 19, Modifier.background(accent).padding(horizontal = 7.dp), true)
                            Label(names[page], white, 23, Modifier.weight(1f), true)
                            Label(tr(codes[page], "SYS  /  " + (order.indexOf(page)+1).toString().padStart(2,'0')), accent, 14, bold = true)
                        }
                        if (page == 8) LicenseBrowser()
                        if(page==6 && wide) Line {
                            Key(tr("队列","Queue"),Modifier.weight(1f),!cfg.yes("planImage")) { cfg["planImage"]="0" }
                            Key(tr("照片","Image"),Modifier.weight(1f),cfg.yes("planImage")) { cfg["planImage"]="1" }
                        }
                        if(returnPage>=0 && page!=returnPage){
                            Key(tr("返回","Return")+" · "+names[returnPage],Modifier.fillMaxWidth(),true){go(returnPage);returnPage=-1}
                            if(page==0 && online){
                                val devices=props.map {it.device}.distinct()
                                Pick("cam",tr("主相机","Camera"),devices)
                                if(returnPage==3)Pick("focus",tr("调焦器","Focuser"),devices)
                                if(returnPage==5)Pick("guide",tr("导星相机","Guider"),devices)
                                if(returnPage==4||returnPage==5)Pick("mount",tr("赤道仪","Mount"),devices)
                            }
                            if(page==8&&returnPage==4)BlindTools(false)
                        }
                        if(page==0 && (!wide || image!=null || quick!=null))GettingStarted(::go){
                            stage=stage?:FieldStage.AIM;wizard=true
                        }
                        if (page == 4 || (page==0 && stage!=null)) {
                            val current = stage
                            Key(if (current == null) tr("极轴与对焦向导  →", "Field wizard  →")
                                else tr("继续向导  /  ", "Resume  /  ") + tr(current.zh, current.en),
                                Modifier.fillMaxWidth(), hot = current != null, enabled = !busy && !guiding) {
                                stage = current ?: FieldStage.AIM
                                wizard = true
                            }
                        }
                        val guideNeedsRig = page == 5 && (!online || !external && get(guider,guidePrefix+"_EXPOSURE")==null)
                        if(page in listOf(1,3,4,6) || guideNeedsRig)issue(page)?.let {why->
                            Key(why+" ›",Modifier.fillMaxWidth()){returnPage=page;go(if(page==4&&online&&mount.isNotBlank()&&cam.isNotBlank())8 else 0)}
                        }
                        key(page) { Panel(page,wide,{ tonight = true }) { page = it } }
                        Spacer(Modifier.height(24.dp))
                    }
                }
                @Composable
                fun screen(m: Modifier) {
                    if(preview!=null) Viewer(m,false,preview.trial.frame,
                        tr("导星镜","Guide")+"  #"+preview.number,full=full,gallery=guideViewport,guidePreview=true){full=!full}
                    else if(page==0&&!full&&image==null&&quick==null)Box(m){Home(::go){stage=stage?:FieldStage.AIM;wizard=true}}
                    else if(page==2 && !cfg.yes("hideMap")) SkyChart(m,full) { full=!full }
                    else if(page==6 && wide && !full && !cfg.yes("planImage")) Board(m)
                    else if((page==6||page==8)&&cfg.yes("liveColor")&&reduction.rgb.monitor&&reduction.rgb.shown!=null&&(page!=8||selected==null)){
                        val rgb=reduction.rgb.shown
                        Viewer(m,false,rgb?.frame,"RGB × "+(rgb?.count?:0),liveRGB=true){full=!full}
                    }
                    else Viewer(m,page==4,full=full) { full=!full }
                }
                if (wizard && stage != null) {
                    FieldWizard(requireNotNull(stage), change = {
                        stage = it
                        wizard = it != null
                    }, devices = {
                        wizard = false
                        page = 0
                    }, finish = {
                        stage = null
                        wizard = false
                        page = 1
                    })
                } else if (tonight) {
                    Tonight {
                        tonight = false
                        page = it
                    }
                } else if(page==7||page==9){
                    if(page==7)Wall31(goDesk={wall.returnToWall=true;go(9)},expand={full=it})
                    else Desk31 {wall.returnToWall=false;go(7)}
                } else if (wide || full) {
                    Column(Modifier.weight(1f)) {
                        screen(Modifier.weight(1f))
                        if (!full && tall && (page!=0||image!=null||guiding)) Telemetry()
                    }
                    if (!full) panel(Modifier.width(if (rail) 384.dp else 322.dp).fillMaxHeight())
                } else
                    Column(Modifier.fillMaxSize()) {
                        if (page in listOf(1, 2, 3, 4, 6, 7) && !tall)
                            Key(tr("查看画面", "View image"), Modifier.fillMaxWidth()) { full = true }
                        if (preview != null) screen(Modifier.fillMaxWidth().fillMaxHeight(if (tall) .36f else .32f))
                        else if (page in listOf(1, 2, 3, 4, 6, 7) && tall)
                            screen(Modifier.fillMaxWidth().fillMaxHeight(.4f))
                        panel(Modifier.fillMaxSize())
                    }
            }
            if(!immersive||busy)Row(
                Modifier.fillMaxWidth().background(c.panel).border(1.dp, Edge).padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Label(
                    if(external && (phd.stopping || phd.needsReview))phdStatus() else if (!online && trying) tr("断线 · 等待重连", "Offline · retrying") else if(activeJob.isNotEmpty()) activeJob+"   ·   "+steps.sumOf {it.done}+tr(" 张已确认"," confirmed")+(if(lastSuccess>0)"   ✓ "+localStamp(lastSuccess,"HH:mm:ss") else "")+"    "+note else note,
                    if (phd.needsReview || note.startsWith("!") || (!online && trying)) c.warning else white,
                    13,
                    Modifier.weight(1f),
                )
                if (busy && focusSession?.running == true)
                    Key(tr("停止", "Stop"), enabled = !focusSession.stopping) { focusSession.stop() }
                else if (busy) Key(tr("暂停", "Pause")) { stop() }
                if (online) Key(tr("中止", "ABORT"), danger = true) { abort() }
                else Spacer(Modifier.height(39.dp))
            }
        }
    }
}

@Composable
fun Rig.Telemetry() {
    val scale=if(external)phd.scale else guideScale
    val unit=if(scale>0)"″" else "px"
    val k=if(unit=="px")1.0 else scale
    val d = drift.takeLast(100).map{Star(it.x*k,it.y*k)}
    val c = console
    val first = if (external) "RA" else "X"
    val second = if (external) "DEC" else "Y"
    val rms = if (d.isEmpty()) "—" else sqrt(d.map { it.len * it.len }.average()).f()
    Row(Modifier.fillMaxWidth().background(Ink).border(1.dp, Edge).padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(94.dp)) {
            Label("GUIDE   /   RMS", accent, 13, bold = true)
            Label("$rms $unit", white, 23, bold = true)
            Tag(if (external) phd.state else if (guiding) "ACTIVE" else "STANDBY",
                if (guiding) c.good else dim)
        }
        Column(Modifier.weight(1f)) {
            Line {
                Label(first + " " + if (d.isEmpty()) "—" else sqrt(d.map { it.x * it.x }.average()).f(), accent, 12)
                Label(second + " " + if (d.isEmpty()) "—" else sqrt(d.map { it.y * it.y }.average()).f(), c.secondary, 12)
            }
            Plot(d.map { it.x }, d.map { it.y }, 70.dp)
        }
    }
}

@Composable
fun Plot(xs: List<Double>, ys: List<Double> = emptyList(), height: Dp = 88.dp) {
    val c = console
    Canvas(Modifier.fillMaxWidth().height(height).background(Ink).clipToBounds()) {
        val w = size.width
        val h = size.height
        val grid = c.line.copy(.6f)
        for (i in 0..4) drawLine(if (i == 2) c.line else grid, Offset(0f, i * h / 4), Offset(w, i * h / 4))
        for (i in 0..12) drawLine(grid, Offset(w * i / 12, 0f), Offset(w * i / 12, h))
        val range = max(2.0, (xs + ys).maxOfOrNull { abs(it) } ?: 2.0)
        listOf(xs, ys).forEachIndexed { j, arr ->
            fun pt(i: Int) = Offset(i * w / max(1, arr.lastIndex), h / 2 - (arr[i] * h / (2.1 * range)).toFloat())
            val tint = if (j == 0) c.accent else c.secondary
            if (arr.isNotEmpty()) {
                val path = Path().apply {
                    moveTo(pt(0).x, pt(0).y)
                    for (i in 1 until arr.size) lineTo(pt(i).x, pt(i).y)
                }
                drawPath(path, tint, style = Stroke(1.5.dp.toPx(),
                    pathEffect = if (j == 1) PathEffect.dashPathEffect(floatArrayOf(9.dp.toPx(), 3.dp.toPx())) else null))
                drawCircle(tint, 2.dp.toPx(), pt(arr.lastIndex))
            }
        }
    }
}

@Composable
fun Rig.Viewer(m: Modifier, polarPage: Boolean, frame: Frame? = image, scopeLabel: String? = null, liveRGB:Boolean=false, full:Boolean=false, gallery:ViewPort31?=null, turn:((Int)->Unit)?=null, guidePreview:Boolean=false, toggle: () -> Unit) {
    val lineColor = white
    val marker = console.warning
    val measured = remember(frame) { java.util.concurrent.atomic.AtomicBoolean() }
    val mono=!liveRGB&&cfg["colorMode"]=="MONO"
    val neutral=liveRGB&&reduction.rgb.neutral
    val auto=cfg.yes("stretchAuto")
    val stf=cfg.yes("stfMode")
    val incoming = if (scopeLabel == null) quick else null
    var held by remember { mutableStateOf<Pair<Frame?,android.graphics.Bitmap>?>(null) }
    val night = cfg.yes("night")
    var zoom by (gallery?.zoom?:remember(if (polarPage) frame?.w else frame) { mutableFloatStateOf(1f) })
    val ownPan=remember(if (polarPage) frame?.w else frame) { mutableStateOf(Offset.Zero) }
    val viewportPan:MutableState<Offset> = gallery?.pan ?: ownPan
    var pan by viewportPan
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    var probeText by remember(frame) { mutableStateOf("") }
    val visibleStars = remember(frame) { frame?.stars?.take(35).orEmpty() }
    val visibleMatches = remember(frame, solution) {
        if (frame == null) emptyList()
        else solution?.markers?.filter { abs(it.x) < frame.w * .5 && abs(it.y) < frame.h * .5 }.orEmpty()
    }
    val starRing = remember { Stroke(1f) }
    val solvedRing = remember { Stroke(1.5f) }
    // Keep the slider itself at input rate, but coalesce texture changes when guiding.
    val liveGain by produceState(1f, frame, guiding, incoming != null) {
        if (frame != null && guiding && incoming == null) {
            snapshotFlow { if (cfg.dragging) cfg.stretch else 1f }.conflate().collect {
                value = it
                delay(67)
            }
        }
    }
    val rendered by
        produceState<Triple<Frame, ImageBitmap, Boolean>?>(null, frame, night, incoming != null,mono,auto,neutral,stf) {
            // The embedded JPEG covers the old texture. Resume on cancel or RAW handoff.
            if (incoming != null) return@produceState
            if (frame == null) {
                value = null
                return@produceState
            }
            // While guiding, upload just one small texture per drag. The canvas adjusts
            // brightness interactively. Always restore the exact asinh/STF transfer on release.
            snapshotFlow {
                val moving = cfg.dragging
                val fast = moving && guiding
                Triple(if (fast) 1f else cfg.stretch, moving, fast)
            }.conflate().collect { (gain, moving, fast) ->
                val start = android.os.SystemClock.uptimeMillis()
                value = Triple(frame, renderPreview(frame, night, gain, moving,mono,auto,neutral,stf).asImageBitmap(), fast)
                if (moving && !fast) delay(33L - (android.os.SystemClock.uptimeMillis() - start))
            }
        }
    // Keep the embedded JPEG through the first RAW render, never draw the previous
    // texture with a new frame's star coordinates. Cancellation without a new frame clears it.
    val early = incoming ?: held?.takeIf { it.first !== frame && rendered?.first !== frame }?.second
    SideEffect {
        if (incoming != null && held?.second !== incoming) held = frame to incoming
        else if (early == null && held != null) held = null
    }
    Box(m.fillMaxWidth().background(Color.Black).border(1.dp, Edge).clipToBounds()) {
        if (early != null) {
            val jpg = remember(early) { early.asImageBitmap() }
            Canvas(Modifier.fillMaxSize()) {
                val k = min(size.width / jpg.width, size.height / jpg.height)
                val w = (jpg.width*k).toInt()
                val h = (jpg.height*k).toInt()
                drawImage(jpg, dstSize = IntSize(w,h),
                    dstOffset = IntOffset((size.width.toInt()-w)/2,(size.height.toInt()-h)/2),
                    colorFilter = if (night) ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
                        .299f,.587f,.114f,0f,0f, 0f,0f,0f,0f,0f, 0f,0f,0f,0f,0f, 0f,0f,0f,1f,0f))) else if(mono) ColorFilter.colorMatrix(ColorMatrix().apply{setToSaturation(0f)}) else null)
                if (firstDrawNs == 0L) firstDrawNs = System.nanoTime()
            }
            Label(tr("RAW  /  相机快览 · 正在接收", "RAW  /  CAMERA PREVIEW · RECEIVING"), accent, 12,
                Modifier.align(Alignment.BottomStart).background(Ink).padding(8.dp))
            return@Box
        }
        if (frame == null) {
            Standby(scopeLabel,full,toggle)
            return@Box
        }
        run {
            val maxZoom = maxOf(12f, frame.w / 120f)
            fun transform(size: IntSize, at: Offset, move: Offset, factor: Float) {
                viewSize = size
                val next = (zoom * factor).coerceIn(1f, maxZoom)
                val scale = min(size.width.toFloat()/frame.w, size.height.toFloat()/frame.h) * next
                pan = if (next == 1f) Offset.Zero else Offset(
                    panAxis(pan.x, at.x-size.width/2f, move.x, next/zoom, frame.w*scale, size.width),
                    panAxis(pan.y, at.y-size.height/2f, move.y, next/zoom, frame.h*scale, size.height)
                )
                zoom = next
            }
            Canvas(
                Modifier.fillMaxSize().pointerInput(frame) {
                    detectTapGestures(
                        onTap = { at ->
                            viewSize = size
                            val scale = min(size.width.toFloat() / frame.w, size.height.toFloat() / frame.h) * zoom
                            val ix = ((at.x - size.width / 2f - pan.x) / scale + frame.w / 2f).toInt()
                            val iy = ((at.y - size.height / 2f - pan.y) / scale + frame.h / 2f).toInt()
                            if (ix in 0 until frame.w && iy in 0 until frame.h) {
                                val adu = frame.data[4 + iy * frame.w + ix]
                                probeText = "($ix, $iy)  ADU ${adu.toDouble().f(1)}"
                            }
                        },
                        onDoubleTap = { at ->
                            transform(size, at, Offset.Zero, if (zoom > 1f) 0f else 3f)
                        }
                    )
                }.pointerInput(frame) {
                    if(turn==null)detectTransformGestures { at, move, z, _ -> transform(size, at, move, z) }
                    else androidxGesture31({zoom},turn){at,move,z->transform(size,at,move,z)}
                }
            ) {
                val k = min(size.width / frame.w, size.height / frame.h) * zoom
                val mid = center + pan
                val w = (frame.w * k).toInt()
                val h = (frame.h * k).toInt()
                rendered?.takeIf { it.first === frame || (guidePreview && it.first.w==frame.w && it.first.h==frame.h) }?.let { (_, bitmap, fast) ->
                    val filter = if (fast) {
                        // Match the exact curve at the measured background intensity.
                        val x = 5.0 * frame.sigma / (frame.high - frame.low + 5 * frame.sigma)
                        val v = (asinh(x * liveGain) / asinh(x)).toFloat()
                        ColorFilter.colorMatrix(ColorMatrix().apply { setToScale(v, v, v, 1f) })
                    } else null
                    drawImage(
                        bitmap,
                        colorFilter = filter,
                        dstOffset = IntOffset(mid.x.toInt() - w / 2, mid.y.toInt() - h / 2),
                        dstSize = IntSize(w, h),
                    )
                    if (measured.compareAndSet(false,true)) rawDrawNs = System.nanoTime()
                }
                if (guidePreview || cfg.yes("marks"))
                    (if (guidePreview) rendered?.first?.stars?.take(35).orEmpty() else visibleStars).forEach {
                        drawCircle(
                            marker,
                            9f,
                            mid +
                                Offset(
                                    ((it.x - frame.w / 2) * k).toFloat(),
                                    ((it.y - frame.h / 2) * k).toFloat(),
                                ),
                            style = starRing,
                        )
                    }
                if (polarPage)
                    pa.overlay
                        ?.takeIf { it.first === frame }
                        ?.second
                        ?.let { guide ->
                            fun point(s: Star) =
                                mid + Offset((s.x * k).toFloat(), (s.y * k).toFloat())
                            val a = point(guide.from)
                            val b = point(guide.elbow)
                            val c = point(guide.to)
                            drawCircle(lineColor, 10f, a, style = Stroke(2f))
                            drawLine(lineColor, a, b, 3f)
                            drawLine(
                                marker,
                                b,
                                c,
                                4f,
                                pathEffect =
                                    androidx.compose.ui.graphics.PathEffect.dashPathEffect(
                                        floatArrayOf(7f, 4f)
                                    ),
                            )
                            drawCircle(marker, 5f, b)
                            drawCircle(marker, 15f, c, style = Stroke(3f))
                            drawCircle(marker, 21f, c, style = Stroke(2f))
                        }
                else if (scopeLabel == null)
                    solution?.let { s ->
                        visibleMatches.forEach {
                                drawCircle(
                                    marker,
                                    7f,
                                    mid + Offset((it.x * k).toFloat(), (it.y * k).toFloat()),
                                    style = solvedRing,
                                )
                            }
                        val delta = Offset((s.dx * k).toFloat(), (s.dy * k).toFloat())
                        drawLine(marker, mid, mid + delta, 2f)
                        drawRect(
                            marker,
                            mid + delta - Offset(w * .5f, h * .5f),
                            Size(w.toFloat(), h.toFloat()),
                            style = Stroke(2f),
                        )
                    }
                drawCircle(marker, 19f, center, style = Stroke(1f))
                drawLine(marker, center - Offset(32f, 0f), center + Offset(32f, 0f))
                drawLine(marker, center - Offset(0f, 32f), center + Offset(0f, 32f))
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val file=frame.source?.takeIf {scopeLabel==null && !liveRGB && frame!==reduction.derivative}
            val meta=file?.takeIf {it==selected}?.let {viewInfo}
            Column(Modifier.weight(1f)) {
                Label(
                    scopeLabel ?: file?.name ?: if (blindResult != null) tr("盲解中心", "Solved center") else if(frame===reduction.derivative)reduction.label else target.name,
                    white,
                    19,
                    Modifier.background(Ink.copy(.78f)).padding(horizontal = 5.dp),
                    bold = true,
                )
                Label(
                    if(liveRGB) (reduction.rgb.shown?.seconds?:0.0).f(1)+" s" else scopeLabel?.let { "HFR   /   PX" } ?: blindResult?.coordinates()
                        ?: file?.let {
                            solution?.center?.let {v->tr("解算","Solved")+" α "+(v.ra/15).f(4)+"h δ "+v.dec.f(4)+"°"}
                                ?: listOfNotNull(meta?.target,meta?.date,meta?.seconds,meta?.filter,meta?.coords,tr("未解算","Unsolved")).filter {v->v.isNotBlank()}.joinToString(" · ")
                        } ?: "α " + (target.ra / 15).f(3) + " h   δ " + target.dec.f(3) + "°",
                    dim,
                    12,
                    Modifier.background(Ink.copy(.78f)).padding(horizontal = 5.dp),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Key("STF", hot = stf) { cfg["stfMode"] = if (stf) "0" else "1" }
                val oneToOne = if (viewSize.width > 0 && viewSize.height > 0)
                    maxOf(1f, maxOf(frame.w.toFloat() / viewSize.width, frame.h.toFloat() / viewSize.height)) else 3f
                Key("1:1", hot = abs(zoom - oneToOne) < 0.15f && zoom > 1.05f) {
                    if (abs(zoom - oneToOne) < 0.15f && zoom > 1.05f) { zoom = 1f; pan = Offset.Zero }
                    else { zoom = oneToOne.coerceIn(1f, maxOf(12f, frame.w / 120f)); pan = Offset.Zero }
                }
                Key(zoom.toDouble().f(1) + "×") {
                    if (zoom > 1) {
                        zoom = 1f
                        pan = Offset.Zero
                    } else toggle()
                }
            }
        }
        if (blinkList.size >= 2) {
            LaunchedEffect(blinkList, blinkPlaying) {
                while (blinkPlaying && blinkList.size >= 2) {
                    delay(1200)
                    stepBlink(1)
                }
            }
            Row(
                Modifier.align(Alignment.BottomEnd).padding(8.dp).background(Ink.copy(.9f)).border(1.dp, Edge).padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Key("‹") { blinkPlaying = false; stepBlink(-1) }
                Key(if (blinkPlaying) "❚❚" else "▶", hot = blinkPlaying) { blinkPlaying = !blinkPlaying }
                Key("›") { blinkPlaying = false; stepBlink(1) }
                Label("${blinkIndex + 1}/${blinkList.size}", accent, 12)
                Key("×") { stopBlink() }
            }
        }
        Label(
                (frame.sensor+"   /   ") + "${frame.w} × ${frame.h}   /   ★ ${frame.stars.size}   HFR " +
                    (if (frame.stars.isEmpty()) "—" else frame.hfr.f()) +
                    (if (probeText.isNotEmpty()) "   ·   $probeText" else ""),
                accent,
                12,
                Modifier.align(Alignment.BottomStart).background(Ink).padding(8.dp),
            )

    }
}

