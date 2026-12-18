package sky.stratum

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.*
import androidx.compose.ui.graphics.asImageBitmap
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun Rig.Field(
    k: String,
    s: String,
    m: Modifier = Modifier.fillMaxWidth(),
    enabled: Boolean = !busy && !guiding,
    cfg: CaptureFields = this.cfg,
) {
    OutlinedTextField(
        cfg[k],
        { cfg[k] = it },
        m,
        keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=when(k){
            "count","slot","port","webPort","phdPort","width","height","step","pulse","rank","cycles","ditherN","bin","focusPos","slack","flatADU","ditherEvery","gridX","gridY" -> androidx.compose.ui.text.input.KeyboardType.Number
            "readout","exp","afExp","guideExp","alignExp","gap","scale","mainFocal","mainAperture","guideFocal","guideAperture","guidePixelSize","pixelSize","gain","paStep","paGoal","paRefresh","minAlt","maxAlt","ditherPx","driftLimit","wormPeriod","waitMinutes","focusMinutes","focusHfr" -> androidx.compose.ui.text.input.KeyboardType.Decimal
            else -> androidx.compose.ui.text.input.KeyboardType.Text
        }),
        singleLine = true,
        label = { Text(s, fontSize = 12.sp) },
        enabled = enabled,
    )
}

@Composable
fun Rig.Toggle(k: String, s: String) {
    val on = cfg.yes(k)
    val enabled = !busy && !guiding
    val tint = if (!enabled) dim.copy(.65f) else if (on) accent else dim
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(on, enabled, Role.Switch) {
        if(k=="guideHead"){calibration=null;guideScale=0.0;drift=emptyList()}
        if(it&&k=="liveColor")cfg["liveStack"]="0"
        if(it&&k=="liveStack")cfg["liveColor"]="0"
        cfg[k] = if (it) "1" else "0"
    }, verticalAlignment = Alignment.CenterVertically) {
        Label(s, if (enabled) white else dim, 13, Modifier.weight(1f))
        Box(Modifier.width(54.dp).background(if (on) tint else Ink).border(1.dp, tint)
            .padding(vertical = 5.dp), contentAlignment = Alignment.Center) {
            Label(if (on) "ON" else "OFF", if (on) Ink else tint, 14, bold = true)
        }
    }
}

@Composable
fun Rig.Pick(k: String, name: String, items: List<String>) {
    fun display(v:String):String = if(k !in setOf("upload","captureFormat","colorMode","engine"))v.ifEmpty{"—"} else when(v){
        "AUTO"->tr("自动","Auto")
        "RAW"->tr("原生 RAW","Native RAW")
        "CLIENT"->tr("本机","Tablet")
        "LOCAL"->tr("主机","Host")
        "BOTH"->tr("双存","Both")
        "COLOR"->tr("彩色","Color")
        "MONO"->tr("单色","Mono")
        "INTERNAL"->tr("内置","Internal")
        else->v
    }
    var open by remember { mutableStateOf(false) }
    Box {
        Key(
            name + "   /   " + display(cfg[k]) + "  ▾",
            Modifier.fillMaxWidth(),
            enabled = !busy && !guiding && (k!="engine" || !phd.connected),
        ) {
            open = true
        }
        DropdownMenu(open, { open = false }) {
            (if (k in setOf("upload","captureFormat","colorMode","engine")) items else listOf("") + items).forEach { v ->
                DropdownMenuItem(
                    { Text(display(v)) },
                    {
                        if(k=="engine") drift=emptyList()
                        cfg[k] = v
                        calibration = null
                        open = false
                    },
                )
            }
        }
    }
}

@Composable
fun Rig.Panel(page: Int, wide:Boolean=false, tonight:()->Unit, wizard: Boolean = false, nav: (Int) -> Unit) {
    val free = !busy && !guiding
    val ready = online && free
    val devices = props.map { it.device }.distinct()
    var browser by remember { mutableStateOf<Pair<String, String>?>(null) }
    fun inspect(device: String, property: String = "") {
        browser = device to property
    }
    browser?.let { (device, name) ->
        DriverDialog(device, name) { browser = null }
    }
    val c = cfg
    val t = target
    val frame = image
    var ask by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    fun confirm(s: String, act: () -> Unit) {
        ask = s to act
    }
    ask?.let { a ->
        AlertDialog(
            modifier = Modifier.border(1.dp, accent),
            titleContentColor = accent,
            onDismissRequest = { ask = null },
            title = { Text(a.first) },
            text = {
                Text(
                    tr(
                        "核对设备、位置、限位和周边空间。断网时无法自动翻转或停放，已下发的动作可能继续。",
                        "Check equipment, site, limits and clearance. A lost link prevents flips and parking. Existing commands may continue.",
                    )
                )
            },
            confirmButton = {
                TextButton({
                    ask = null
                    a.second()
                }) {
                    Text(tr("确认", "Confirm"))
                }
            },
            dismissButton = { TextButton({ ask = null }) { Text(tr("取消", "Cancel")) } },
        )
    }
    when (page) {
        0 -> {
            Section(tr("直连主机", "INDI SERVER"))
            Line {
                Field("host", tr("主机地址", "Host"), Modifier.weight(2f), !trying)
                Field("port", tr("端口", "Port"), Modifier.weight(1f), !trying)
            }
            Key(
                if (trying) tr("断开连接", "Disconnect") else tr("连接 INDI", "Connect INDI"),
                Modifier.fillMaxWidth(),
                true,
            ) {
                if (trying) {
                    if (busy || guiding) confirm(tr("断开连接", "Disconnect")) { disconnect() }
                    else disconnect()
                } else connect()
            }
            if(!trying)NetworkKey()
            if (!online)
                Label(
                    tr(
                        "连接同一局域网中的 INDI Server。所有计划由本机执行。",
                        "Use the same LAN as your INDI server. Plans run on this device.",
                    ),
                    dim,
                )
            if(!wide || image!=null || quick!=null) {
                ProfileKey()
                CheckKey(nav)
                SimulatorKey()
            }
            MountKey()
            if(online)AccessoryKey()
            Section(tr("望远镜与导星镜", "TELESCOPE & GUIDER"))
            Line {
                ScopeKey(OpticalPath.MAIN, Modifier.weight(1f))
                ScopeKey(OpticalPath.GUIDE, Modifier.weight(1f))
            }
            Section(tr("设备", "DEVICES") + "   /   " + devices.size)
            val grouped = props.groupBy { it.device }
            if (online && devices.isNotEmpty()) {
                Key(tr("全部 INDI 属性", "All INDI properties") + "   /   " + props.size,
                    Modifier.fillMaxWidth()) { inspect(cam.ifBlank { devices.first() }) }
            }
            devices.forEach { d ->
                val properties = grouped[d].orEmpty()
                val status = deviceStatus(online, properties)
                val tint = when {
                    status.switching -> accent
                    status.connected -> console.good
                    else -> dim
                }
                Column(Modifier.fillMaxWidth().background(Ink).border(1.dp, Edge)) {
                    Row(Modifier.fillMaxWidth().padding(start = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Tag(connectionLabel(status), tint)
                        Column(Modifier.weight(1f).clickable { inspect(d) }.padding(vertical = 6.dp)) {
                            Label(d, white, 14)
                            val activity = if (status.working) tr("工作中 · ", "Busy · ") else ""
                            Label(activity + tr("配置", "Properties") + "  " + properties.size + "  ›", accent, 12)
                        }
                        Key(if (status.connected) tr("断开", "Off") else tr("连接", "Link"), enabled = ready) {
                            write(d, "CONNECTION", (if (status.connected) "DISCONNECT" else "CONNECT") to "On")
                        }
                    }
                    if (status.connectionAlert)
                        DeviceAlert(tr("连接告警", "Link alert"), "CONNECTION") { inspect(d, "CONNECTION") }
                    for (name in status.propertyAlerts)
                        DeviceAlert(tr("属性告警", "Property alert"), name) { inspect(d, name) }
                }
            }
            Section(tr("光路分配", "OPTICAL TRAIN"))
            listOf(
                    "cam" to tr("主相机", "Camera"),
                    "mount" to tr("赤道仪", "Mount"),
                    "guide" to tr("导星相机", "Guider"),
                    "focus" to tr("调焦器", "Focuser"),
                    "wheel" to tr("滤镜轮", "Wheel"),
                )
                .forEach { (k, s) -> Pick(k, s, devices) }
            ProfileKey()
        }
        1 -> {
            Label(cam.ifEmpty { tr("请分配主相机", "Assign camera") }, dim)
            ExposurePanel()
            if(deep.last.isNotEmpty())Key(tr("精修刚拍的照片","Develop last shot"),Modifier.fillMaxWidth(),enabled=free){ deep.begin(names=listOf(deep.last),quickEdit=true) }
            ExposureSensitivity()
            Exposures()
            Line {
                Key(tr("曝光", "Shoot"), Modifier.weight(1f), true, online && !busy) {
                    run("CCD") { manualShot() }
                }
                Key(tr("循环", "Loop"), Modifier.weight(1f), enabled = online && !busy) {
                    run("CCD") {
                        while (true) {
                            manualShot()
                            delay(200)
                        }
                    }
                }
            }
            ScopeKey(OpticalPath.MAIN)
            MountKey()
            if(online)AccessoryKey()
            Section(tr("相机控制", "CAMERA"))
            props
                .filter {
                    it.device == cam &&
                        it.name in
                            listOf(
                                "CCD_COOLER_POWER", "CCD_CAPTURE_FORMAT", "CCD_TRANSFER_FORMAT",
                                "CCD_OFFSET",
                                "CCD_TEMPERATURE",
                                "CCD_BINNING",
                                "CCD_COOLER",
                                "CCD_FRAME",
                                "CCD_CONTROLS",
                                "CCD_FRAME_TYPE",
                            )
                }
                .forEach { p ->
                    Key(
                        p.name.removePrefix("CCD_") +
                            "   " +
                            p.fields.values.joinToString(" / ").take(18),
                        Modifier.fillMaxWidth(),
                    ) {
                        inspect(cam, p.name)
                    }
                }
            CameraOptions()
            Pick("upload", tr("存储", "Storage"), listOf("BOTH", "CLIENT", "LOCAL"))
            Key(tr("图片存储位置 →", "Photo storage →"), Modifier.fillMaxWidth()) { nav(8) }
            val info=get(cam,"CCD_INFO")?.fields.orEmpty()
            Label(listOf(info["CCD_MAX_X"],info["CCD_MAX_Y"]).joinToString(" × "){it?:"—"}+
                "  /  "+c["pixelSize"].ifBlank { info["CCD_PIXEL_SIZE"]?:"—" }+" µm",dim)
            Field("pixelSize",tr("像元 µm · 留空自动","Pixel µm · blank for auto"))
            Section(tr("直方图", "HISTOGRAM"))
            if (frame != null)
                Label(
                    "σ " +
                        frame.sigma.f() +
                        "   BG " +
                        frame.bg.f() +
                        "   " +
                        (if (frame.data[3] > 0) frame.data[3].toDouble().f(3) + "″/px" else ""),
                    dim,
                )
            val chart = console
            Canvas(Modifier.fillMaxWidth().height(76.dp).background(Ink).border(1.dp, Edge)) {
                for (i in 1..7) {
                    val x = size.width * i / 8
                    drawLine(chart.line.copy(.55f), Offset(x, 0f), Offset(x, size.height))
                }
                for (i in 1..3) {
                    val y = size.height * i / 4
                    drawLine(chart.line.copy(.55f), Offset(0f, y), Offset(size.width, y))
                }
                frame?.let { f ->
                    val w = size.width / 96
                    val max = ln(1.0 + f.hist.max()).coerceAtLeast(.001)
                    f.hist.forEachIndexed { i, n ->
                        drawLine(
                            chart.accent,
                            Offset(w * i, size.height),
                            Offset(w * i, size.height * (1 - ln(1.0 + n) / max).toFloat()),
                            w * .8f,
                        )
                    }
                }
            }
            DisposableEffect(c) { onDispose { if (c.dragging) c.finishStretch() } }
            Toggle("marks", tr("标出星点", "Star markers"))
            Line {
                Label(tr("拉伸", "Stretch"), dim)
                Slider(
                    c.stretch,
                    { c.previewStretch(it) },
                    Modifier.weight(1f),
                    valueRange = .1f..4f,
                    onValueChangeFinished = { c.finishStretch() },
                )
                Key(tr("自动", "Auto")) { c.finishStretch(1f) }
            }
            Key(tr("编辑拍摄计划", "Edit capture plan"), Modifier.fillMaxWidth()) { nav(6) }
        }
        2 -> {
            Line {
                Key(tr("星图","Map"),Modifier.weight(1f),!c.yes("hideMap")){ c["hideMap"]="0" }
                Key(tr("照片","Image"),Modifier.weight(1f),c.yes("hideMap")){ c["hideMap"]="1" }
                TileKey()
            }
            Key(tr("今夜可观测 · 清单与时段","Tonight · lists & windows")+"  ›", Modifier.fillMaxWidth()) { tonight() }
            solution?.let { solved ->
                Key(tr("套用解算中心和构图角","Use solved center & sky PA")+"  ›",Modifier.fillMaxWidth(),enabled=free) {
                    target=solved.center.copy(name="WCS "+solved.center.ra.f(3)+" "+solved.center.dec.f(3))
                    solved.plate?.let { c["gridPA"]=(atan2(-it.b,-it.d)/rad).mod(360.0).f(3) }
                    c["hideMap"]="0"
                }
            }
            QuickPlan(nav)
            OrbitKey()
            Field("search", tr("搜索编号或名称", "Object or ID"), enabled = true)
            val q = c["search"].replace(" ", "")
            val catalog = targets
            val results by produceState(emptyList<Target>(), catalog, q) {
                value = emptyList()
                if (q.isNotEmpty()) delay(100)
                value = withContext(Dispatchers.Default) {
                    val matches = ArrayList<Target>(8)
                    for (entry in catalog) {
                        val name = entry.name.replace(" ", "")
                        if (name.equals(q, true)) {
                            matches.add(0, entry)
                            break
                        }
                        if (matches.size < 8 && (name + entry.alias.replace(" ", "")).contains(q, true))
                            matches.add(entry)
                        if (q.isEmpty() && matches.size == 8) break
                    }
                    matches.take(8)
                }
            }
            Column(Modifier.heightIn(max = 170.dp).verticalScroll(rememberScrollState())) {
                results.forEach { o ->
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(enabled = free) {
                                target = o
                                solution = null
                                blindResult = null
                            }
                            .padding(vertical = 10.dp)
                    ) {
                        Label(
                            o.name,
                            if (o.name == t.name) accent else white,
                            13,
                            Modifier.width(98.dp),
                        )
                        Label(
                            tr(o.alias, o.alias.dropWhile { it.code > 127 || it.isWhitespace() })
                                .take(28),
                            dim,
                            12,
                        )
                    }
                }
            }
            Section(t.name)
            MountKey()
            SurveyKey()
            Label("J2000   " + (t.ra / 15).f(4) + " h    " + t.dec.f(4) + "°")
            val lat = c["lat"].toDoubleOrNull()
            val lon = c["lon"].toDoubleOrNull()
            if (lat != null && lon != null) {
                val now = System.currentTimeMillis()
                val u = t.date()
                val alt = List(145) { u.alt(lat, lon, now + it * 600000L) }
                val min = c["minAlt"].toDoubleOrNull() ?: 20.0
                fun time(i: Int) =
                    SimpleDateFormat("HH:mm", Locale.US).format(Date(now + i * 600000L))
                Label(
                    "ALT  " + alt.first().f(1) + "°   /   HA " + (u.ha(lon) / 15).f(2) + " h",
                    accent,
                )
                Plot(alt, List(145) { min })
                val windows =
                    alt.indices
                        .filter { alt[it] >= min && (it == 0 || alt[it - 1] < min) }
                        .joinToString("  ") { i ->
                            time(i) + "–" + time((i..144).firstOrNull { alt[it] < min } ?: 144)
                        }
                Label(tr("24h 高度窗口 ", "24h above limit ") + windows.ifEmpty { "—" })
            } else Key(tr("设置观测地点", "Set site")) { nav(8) }
            val scale =
                blindResult?.scale
                    ?: frame?.data?.get(3)?.toDouble()?.takeIf { it > 0 }
                    ?: c["scale"].toDoubleOrNull()
                    ?: 0.0
            Label(
                "FOV  " +
                    ((frame?.let { it.w * it.bin } ?: c["width"].toDoubleOrNull() ?: 0.0) * scale /
                            60)
                        .f(1) +
                    "′ × " +
                    ((frame?.let { it.h * it.bin } ?: c["height"].toDoubleOrNull() ?: 0.0) * scale /
                            60)
                        .f(1) +
                    "′"
            )
            Line {
                Key("GoTo", Modifier.weight(1f), true, ready) {
                    confirm("GoTo  " + t.name) { run("GoTo") { slew(t) } }
                }
                Key(tr("居中", "Center"), Modifier.weight(1f), enabled = ready) {
                    confirm(t.name) { run("WCS") { center(t) } }
                }
            }
            Key(
                tr("解析当前照片", "Solve frame"),
                Modifier.fillMaxWidth(),
                enabled = frame != null && free,
            ) {
                run("WCS") { resolve(t) }
            }
            BlindTools()
            QuickPlan(nav)
        }
        3 -> {
            val d = c["focus"]
            val p = get(d, "ABS_FOCUS_POSITION")
            val canShoot = ready && cam.isNotBlank()
            if (wizard) {
                Label(tr("使用拍摄滤镜。小步调焦，比较同一星区的 HFR，越小越好。自动对焦后会复拍验焦。",
                        "Use your imaging filter. Adjust in small steps and minimize HFR on the same field. Autofocus verifies the final position."), white, 14, lines = 6)
                Field("afExp", tr("对焦曝光 · 秒", "Exposure · s"))
                FocusCheck(canShoot)
                if (p == null) Label(tr("可手拧调焦轮，再次试拍。连接绝对调焦器后可电调。", "Turn the focus knob by hand and retake, or connect an absolute focuser."), dim, lines = 4)
            }
            if (!wizard || p != null) {
                ManualFocus(rough = false, showExposure = !wizard)
                Key(tr("七点自动对焦", "7-point autofocus"), Modifier.fillMaxWidth(), true, if (wizard) canShoot else ready) {
                    confirm("AF") { run("AF") { focus() } }
                }
            }
            if(focusNote.isNotBlank())Label(focusNote,if(focusNote.startsWith("!"))console.warning else console.good,14,lines=5)
            if(!wizard)Field("focusSlope",tr("温度补偿 · 步/°C，留空关闭","Temperature compensation · steps/°C"))
            FocusField()
            if (!wizard) Metric("HFR", verifiedHfr?.f() ?: curve.lastOrNull()?.second?.f() ?: frame?.takeIf { it.stars.isNotEmpty() }?.hfr?.f() ?: "—",
                "px", Modifier.fillMaxWidth())
            if (!wizard || curve.isNotEmpty()) {
                if (wizard) Section(tr("最近扫描 · HFR", "LAST SCAN · HFR"))
                Plot(curve.map { it.second })
                curve.forEach { Label(it.first.toString() + "    " + it.second.f()) }
            }
        }
        4 -> {
            val step =
                cfg["paStep"] +
                    "° × 2 " +
                    if (cfg.yes("paWest")) tr("向西", "West") else tr("向东", "East")
            Label(
                pa.status.ifEmpty { tr("无需看见天极 · 选择开阔星区", "Open sky · pole visibility optional") },
                accent,
            )
            pa.error?.let { e ->
                Label("Σ  " + e.total.f() + "′  /  " + pa.updates + " WCS", white, 18)
                Line {
                    Metric("ALT", (-e.alt).f(), "′", Modifier.weight(1f))
                    Metric("AZ", (-e.az).f(), "′", Modifier.weight(1f), console.warning)
                }
                Text(
                    tr(
                        "高度正值抬高，方位正值从上往下看顺时针。沿实线调高度，再沿虚线调方位至双环。",
                        "Positive lifts ALT or turns AZ clockwise from above. Follow solid ALT then dashed AZ to double ring.",
                    ),
                    color = dim,
                    fontSize = 13.sp,
                )
            }
            if (busy) Key(tr("停止", "Stop"), Modifier.fillMaxWidth(), danger = true) { abort() }
            if (pa.count == 3)
                Key(tr("重新实时测量", "Resume live check"), Modifier.fillMaxWidth(), true, ready) {
                    run("PA") { pa.refreshLoop() }
                }
            Key(
                tr("自动三拍", "Auto 3") + "   ·   " + step,
                Modifier.fillMaxWidth(),
                pa.count != 3,
                ready,
            ) {
                confirm("RA  " + step) { run("PA") { pa.automatic() } }
            }
            Text(
                tr(
                    "开启恒星跟踪，确认站点、限位和线缆。自动模式需离线索引及镜筒侧别。",
                    "Track at sidereal rate. Verify site, limits and cables. Auto requires indexes and pier side.",
                ),
                color = dim,
                fontSize = 13.sp,
            )
            Line {
                Field("polarExp", tr("极轴曝光 · 秒", "Polar exp · s"), Modifier.weight(1f))
                Field("paStep", tr("步长 · 度", "Step · °"), Modifier.weight(1f))
            }
            Toggle("paWest", tr("向西转动", "Rotate west"))
            Line {
                Field("paPeriod", tr("刷新间隔 · 秒", "Interval · s"), Modifier.weight(1f))
                Field("paGoal", tr("达标 · 角分", "Goal · ′"), Modifier.weight(1f))
            }
            Line {
                Key(
                    tr("手动采样 ", "Manual ") + (pa.count + 1).coerceAtMost(3) + "/3",
                    Modifier.weight(1f),
                    false,
                    ready && pa.count < 3,
                ) {
                    run("PA") { pa.sample() }
                }
                Key(tr("清空", "Reset"), enabled = free) { pa.reset() }
            }
            Label(
                tr(
                    "连续两帧达标后停止。刷新期间只调底座，不动赤经赤纬。",
                    "Stops after two passes. Move only the base during refresh.",
                ),
                dim,
            )
        }
        5 -> {
            GuideFocusControls()
            Section(tr("导星设置", "GUIDE SETTINGS"))
            ScopeKey(OpticalPath.GUIDE)
            Pick("engine",tr("导星引擎","Guide engine"),listOf("INTERNAL","PHD2"))
            if(external) PhdPanel(::confirm) else {
            Toggle("guideHead",tr("主相机内置导星芯片 CCD2","Main camera guide head CCD2"))
            if(head) Label(cam+"   CCD2 · FITS + CLIENT",console.good)
            else Label(c["guide"].ifBlank { tr("分配独立导星相机", "Assign separate camera") }, dim)
            if(guiding && guideInfo.isNotEmpty()){
                Label(tr("分析帧 / 取帧耗时  ","Analysis / frame time  ")+guideInfo,dim,11)
                if(guideCycle>0) Label(tr("实测周期  ","Cycle  ")+"$guideCycle ms",accent)
            }
            for(n in listOf(guidePrefix+"_FRAME",guidePrefix+"_BINNING")){
                get(guider,n)?.let { p ->
                    val size=if(n.endsWith("_FRAME")) listOf("WIDTH","HEIGHT") else listOf("HOR_BIN","VER_BIN")
                    val value=size.joinToString(" × "){p.fields[it]?.toDoubleOrNull()?.toInt()?.toString()?:"—"}
                    Key((if(n.endsWith("_FRAME")) "ROI  " else "BIN  ")+value,Modifier.fillMaxWidth(),enabled=ready && p.writable){
                        inspect(guider, n)
                    }
                }
            }
            val guideDevice=c["guide"]
            val binProp=get(guideDevice,"CCD_BINNING")
            if(!head && guideDevice!=cam && binProp?.writable==true &&
                binProp.fields.keys.containsAll(listOf("HOR_BIN","VER_BIN"))){
                Line {
                    for(bin in 1..2) Key("BIN $bin × $bin",Modifier.weight(1f),enabled=ready){
                        confirm(tr("更改导星合并后需重新校准","Recalibrate after changing guide binning")){
                            run("BIN"){
                                check(guideDevice!=cam && guideDevice==cfg["guide"] && !external && !guiding)
                                calibration=null
                                guideInfo=""
                                val values=arrayOf("HOR_BIN" to bin.toString(),"VER_BIN" to bin.toString())
                                val actual=command(guideDevice,"CCD_BINNING",*values,timeout=8000)
                                check(values.all{actual.fields[it.first]?.toDoubleOrNull()==bin.toDouble()}){"BIN"}
                                log(tr("请重新校准导星","Recalibrate guider"))
                            }
                        }
                    }
                }
            }
            if(guiding && guideCycle>2000 && (c["guideExp"].toDoubleOrNull()?:Double.POSITIVE_INFINITY)<=1.0)
                Label(tr("周期较长，停止导星后可尝试 2×2 或缩小 ROI","Slow cycle. Stop and try 2×2 or a smaller ROI."),accent)
            Field("pulse", tr("校准脉冲 ms", "Calibration ms"))
            periodHint?.let {v->
                Label(tr("稳定段赤经周期候选","Stable RA period estimate")+" · "+v.seconds.f(1)+" s · "+(100*v.explained).f(0)+"%   "+tr("仅供核对，不会自动写入。","Verify independently. No automatic change."),accent,lines=4)
            }
            Field("wormPeriod",tr("蜗杆周期 s · 60–1800 · 留空关闭","Worm period s · 60–1800 · blank off"))
            if(c["wormPeriod"].isNotBlank()) {
                val valid=c["wormPeriod"].toDoubleOrNull()?.let { it in 60.0..1800.0 }==true
                Label(when {
                    !valid -> tr("请填写 60–1800 秒或留空","Use 60–1800 s or leave blank")
                    guiding && periodicReady -> tr("赤经周期补偿已生效","Periodic RA correction active")
                    else -> tr("试验功能。连续两个周期一致后启用，抖动和丢星后重新学习。","Experimental. Needs two consistent cycles. Resets after dither or star loss.")
                },if(valid)dim else console.warning,lines=4)
            } else Toggle("raTrend",tr("赤经短时趋势补偿 · 试验","RA trend correction · experimental"))
            Toggle("guideAbort", tr("曝光中导星超差中止重拍", "Abort & retry exposure on guide spike"))
            Line {
                Key(tr("采集导星暗场 (5张)", "Capture guide dark (5)"), Modifier.weight(1f), enabled = ready) {
                    run("GUIDE DARK") { captureGuideDark() }
                }
                if (guideDarkInfo.isNotEmpty()) Key(tr("清除", "Clear"), enabled = free) { clearGuideDark() }
            }
            if (guideDarkInfo.isNotEmpty()) Label(tr("导星暗场已启用  ", "Guide dark active  ") + guideDarkInfo, console.good)
            if (online && get(guider,guidePrefix+"_EXPOSURE")!=null) issue(5)?.let { Label(it,accent) }
            Key(tr("双轴校准", "Calibrate axes"), Modifier.fillMaxWidth(), enabled = ready) {
                confirm("RA / DEC") { run("CAL") { calibrate() } }
            }
            Key(
                if (guiding) tr("停止导星", "Stop guiding") else tr("开始导星", "Start guiding"),
                Modifier.fillMaxWidth(),
                true,
                online && !busy && calibration != null && (guiding || c["wormPeriod"].isBlank() || c["wormPeriod"].toDoubleOrNull()?.let { it in 60.0..1800.0 }==true),
            ) {
                if (guiding) stopGuide() else startGuide()
            }
            Telemetry()
            Label(if(guideScale>0) "X / Y   "+guideScale.f(3)+"″/px" else tr("X / Y 偏差 · 预览像素", "X / Y drift in preview pixels."), dim)
            }
        }
        6 -> {
            val remainingJobs=steps.filter{it.remaining()}
            val left=remainingJobs.sumOf{((it.planned()?:it.done)-it.done).toLong()}
            if(remainingJobs.isEmpty())Key(tr("先选目标，建立拍摄序列  ›","Choose a target to create a job  ›"),Modifier.fillMaxWidth(),true){nav(2)}
            else Label(tr("待拍 ${remainingJobs.size} 组  ·  $left 张","Queue · ${remainingJobs.size} jobs · $left frames")+
                if(remainingJobs.any{it.planned()==null})tr(" + 循环"," + looping") else "",accent,16,bold=true)
            Section(t.name)
            PlanTools()
            ColorControls()
            if(deep.series.isNotEmpty())Key(tr("处理已接收原片","Accepted frames")+" · "+(steps.find {it.id==deep.seriesRow}?.name?:"#"+deep.seriesRow)+"  × "+deep.series.size,Modifier.fillMaxWidth(),true,free){deep.begin(names=deep.series)}
            ExposureSensitivity()
            Line {
                Field("count", tr("张数", "Count"), Modifier.weight(1f))
                Field("slot", tr("滤镜", "Slot"), Modifier.weight(1f))
            }
            Key(tr("＋ 添加序列", "+ Add sequence"), Modifier.fillMaxWidth(), enabled = free) { add() }
            val block=startBlock()
            Key(
                tr("执行 / 继续", "Start / Resume"),
                Modifier.fillMaxWidth(),
                true,
                block==null,
            ) {
                val now=System.currentTimeMillis()
                val pending=steps.nextJobs(now)
                val next=runCatching{pending.filter{it.eligible(cfg,now)==null}.dispatch(cfg,now)}.getOrNull()?:pending.firstOrNull()
                val light=next?.lighting()
                val notice=if(stationMode.active||light==null)"" else lightInstruction(light)+"\n"+
                    if(steps.filter{it.remaining(now)}.map{it.lighting()}.distinct().size>1)tr("照明条件切换前会暂停，需再次确认。\n","Pauses before a lighting change. Confirm again to resume.\n") else ""
                confirm(notice+(if(stationMode.active)stationMode.describe()+"\n" else "")+(if(steps.any { it.remaining() && it.planned()==null })tr("含循环 · 需手动停止或到期","Loops until stopped or deadline")+"\n" else "")+tr("执行计划", "Run plan")+" · "+steps.filter { it.remaining() }.size+"\n"+
                    steps.filter { it.remaining() }.take(3).joinToString("\n") { it.name+" "+it.recipe().summary().ifEmpty { "LIGHT" } } ) { run("PLAN") { plan(light) } }
            }
            if(block!=null)Label(startHint(block),console.warning,14,lines=4)
            RecipeKey()
            Templates()
            ExchangeKey()
            if(!wide) {
                Section(tr("队列","QUEUE"))
                steps.forEach { s -> key(s.id) { QueueCard(s,free) } }
            }
            Automation()
            StationKey()
            CameraOptions()
            Pick("upload", tr("存储", "Storage"), listOf("BOTH", "CLIENT", "LOCAL"))
            Key(tr("图片存储位置 →", "Photo storage →"), Modifier.fillMaxWidth()) { nav(8) }
            listOf(
                    "unpark" to tr("允许自动解除停放", "Allow unpark"),
                    "goto" to tr("自动指向", "GoTo"),
                    "align" to tr("解析居中", "Center"),
                    "autoFocus" to tr("序列前对焦", "Autofocus"),
                    "autoGuide" to tr("校准与导星", "Guide"),
                    "liveColor" to tr("实时彩色叠加","Live RGB stack"),
                    "liveStack" to tr("实时亮度叠加","Live luma stack"),
                    "checkFrames" to tr("逐帧盲解与质检", "Solve and review frames"),
                    "dither" to "Dither",
                    "flip" to tr("中天翻转", "Meridian flip"),
                    "park" to tr("结束停放", "Park at end"),
                )
                .forEach { Toggle(it.first, it.second) }
            Label(
                tr("断网暂停。未确认的曝光须手动核对。", "Link loss pauses the plan. Review any pending frame."),
                dim,
            )
            Key(tr("立即停放", "Park now"), Modifier.fillMaxWidth(), enabled = ready) {
                confirm("PARK") { run("PARK") { park() } }
            }
        }
        8 -> {
            if(!wide || image!=null || quick!=null) {
                ProfileKey()
                CheckKey(nav)
                SimulatorKey()
            }
            MountKey()
            if(online)AccessoryKey()
            Section(tr("望远镜与导星镜", "TELESCOPE & GUIDER"))
            ScopeKey(OpticalPath.MAIN)
            ScopeKey(OpticalPath.GUIDE)
            StoragePanel(::inspect)
            SitePanel()
            MountKey()
            if(online)AccessoryKey()
            Section(tr("设备配置", "DEVICE SETTINGS"))
            Key(tr("INDI 驱动属性", "INDI properties") + "   /   " + props.size, Modifier.fillMaxWidth()) {
                if (online && devices.isNotEmpty()) inspect(cam.ifBlank { devices.first() }) else nav(0)
            }
            Section(tr("本机解析", "LOCAL SOLVER"))
            BlindTools(false)
            Toggle("fallback", tr("快速解析失败后盲解", "Blind fallback"))
            Section(tr("设备方案", "PROFILE"))
            ProfileKey()
            FieldOptions()
            Section(tr("拍摄视场", "OPTICS"))
            Field("scale", tr("角秒 / 像素", "arcsec / pixel"))
            Line {
                Field("width", tr("宽 px", "Width"), Modifier.weight(1f))
                Field("height", tr("高 px", "Height"), Modifier.weight(1f))
            }
            Toggle("night", tr("红色夜视", "Night red"))
            JournalKey()
            Section(tr("运行日志", "LOG"))
            history.forEach { Label(it, dim, 12) }
        }
    }
}

@Composable
fun Rig.CameraOptions() {
    Pick("captureFormat",tr("拍摄格式","Capture format"),listOf("AUTO","FITS","RAW"))
    Pick("colorMode",tr("色彩","Color"),listOf("AUTO","COLOR","MONO"))
    Toggle("quick",tr("原片快览","Embedded RAW preview"))
    Toggle("stretchAuto",tr("自动拉伸","Auto stretch"))
    if(cfg["captureFormat"]!="RAW") Toggle("fastFits",tr("大图压缩 · ≥2000万像素","FITS compression ≥20 MP"))
    image?.let { Label(it.sensor+"  /  "+(it.source?.extension?.uppercase()?:""),dim) }
}

@Composable
fun Rig.PhdPanel(confirm:(String,()->Unit)->Unit) {
    val p=phd
    val idle=!busy && !guiding
    Field("phdHost",tr("PHD2 地址 · 留空同 INDI","PHD2 host · blank for INDI"),enabled=idle&&!p.connected)
    Field("phdPort",tr("端口","Port"),enabled=idle&&!p.connected)
    Label(p.profile,dim,11)
    if(p.connected) Label(tr("主机导星 · 仅遥测  ","Host · telemetry only  ")+p.frameSize,dim,11)
    Label("PHD2 / "+p.state+"   "+(if(p.calibrated) "CAL ✓" else ""),accent)
    if(p.stopping || p.needsReview)Label(phdStatus(),console.warning,lines=3)
    if(p.needsReview) Label(tr("请核对设备和指向，停止导星后重启计划","Verify equipment and pointing, stop guiding and restart plan"),accent)
    if((!p.connected || p.needsReview) && guiding && !busy) Key(tr("手动解除关联","Release session"),Modifier.fillMaxWidth()){
        confirm(tr("已在主机确认停止导星？","Confirmed guiding stopped on host?")){p.releaseStopped()}
    }
    if(!p.connected) Key(tr("连接设备","Connect equipment"),Modifier.fillMaxWidth(),enabled=!busy){
        run("PHD2"){p.connect()}
    } else Key(tr("断开后可切换引擎","Disconnect to switch engine"),Modifier.fillMaxWidth(),
        enabled=idle && p.state=="Stopped"){p.detach();drift=emptyList()}
    Line {
        Key(tr("校准并导星","Calibrate + guide"),Modifier.weight(1f),enabled=idle&&p.connected){
            run("PHD2 CAL"){p.begin(true)}
        }
        Key(tr("开始导星","Guide"),Modifier.weight(1f),true,idle&&p.connected){
            run("PHD2"){p.begin()}
        }
    }
    Line {
        Key(if(p.state=="Paused")tr("恢复","Resume") else tr("暂停","Pause"),
            Modifier.weight(1f),enabled=guiding&&!busy&&p.connected){run("PHD2"){p.pause(p.state!="Paused")}}
        Key("DITHER",Modifier.weight(1f),enabled=guiding&&!busy&&p.connected){run("PHD2"){p.dither()}}
    }
    Key(tr("停止导星","Stop guiding"),Modifier.fillMaxWidth(),enabled=(guiding||p.connected)&&!busy){
        run("PHD2"){p.stop()}
    }
    Telemetry()
    Key(tr("读取导星图","Fetch star image"),Modifier.fillMaxWidth(),enabled=p.connected&&!busy){
        run("PHD2"){p.starImage()}
    }
    p.star?.let { Image(it.asImageBitmap(),"PHD2",Modifier.size(144.dp),
        colorFilter = if (cfg.yes("night")) ColorFilter.colorMatrix(ColorMatrix().apply {
            setToScale(1f, 0f, 0f, 1f)
        }) else null) }
}

@Composable
internal fun Rig.ManualFocus(rough: Boolean, showExposure: Boolean = false) {
    val d = cfg["focus"]
    val p = get(d, "ABS_FOCUS_POSITION")
    val field = "FOCUS_ABSOLUTE_POSITION"
    val position = p?.fields?.get(field)?.toDoubleOrNull()
    Field("step", tr("对焦步长", "Step size"))
    if (!rough) Field("slack", tr("回差补偿步数", "Backlash steps"))
    if (showExposure) Field("afExp", tr("对焦曝光 · 秒", "Exposure · s"))
    Label("ABS   " + (p?.fields?.get(field) ?: "—"), accent)
    Line {
        for (i in listOf(-1, 1)) {
            val delta = cfg["step"].toIntOrNull()?.takeIf { it > 0 }
            val to = if (position != null && position.isFinite() && delta != null)
                (position.roundToLong() + i * delta.toLong()).toString() else null
            Key(if (i < 0) "−" else "+", Modifier.weight(1f),
                enabled = online && !busy && !guiding && p?.editable == true &&
                    p.state != "Busy" && to != null && p.numbers[field]?.accepts(to) != false) {
                if (rough) dualFocus = dualFocus.invalidate(true, false)
                run("AF") { command(d, "ABS_FOCUS_POSITION", field to requireNotNull(to)) }
            }
        }
    }
}

@Composable
private fun DeviceAlert(title: String, name: String, open: () -> Unit) {
    val tint = console.warning
    Row(Modifier.fillMaxWidth().background(tint.copy(alpha = .07f))
        .clickable(role = Role.Button, onClick = open).heightIn(min = 44.dp).padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Stripes(Modifier.size(12.dp, 16.dp), tint)
        Label(title, tint, 13, bold = true)
        Label(name, tint, 12, Modifier.weight(1f))
        Label("›", tint, 16)
    }
}
