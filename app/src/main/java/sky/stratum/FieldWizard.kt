package sky.stratum

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.*
import kotlin.math.*

internal enum class FieldStage(val zh: String, val en: String) {
    AIM("粗对极轴", "Rough polar"),
    FOCUS("粗对焦", "Rough focus"),
    ALIGN("精对极轴", "Fine polar"),
    VERIFY("精对焦", "Fine focus")
}

@Composable
internal fun Rig.FieldWizard(stage: FieldStage, change: (FieldStage?) -> Unit, devices: () -> Unit, finish: () -> Unit) {
    val free = !busy && !guiding
    val rough = stage == FieldStage.FOCUS
    val hasGuide = external || guideAvailable(cam, guider, head, external)
    val allowNext = free && (!rough || dualFocus.ready(hasGuide))
    var guide by rememberSaveable(stage) { mutableStateOf(false) }
    val i = stage.ordinal
    var expanded by rememberSaveable(stage) { mutableStateOf(false) }
    var ask by remember(stage) { mutableStateOf(false) }
    fun previous() {
        if (expanded) expanded = false
        else if (free) change(FieldStage.entries.getOrNull(i - 1))
    }
    BackHandler { previous() }
    if (ask) {
        val message = when (stage) {
            FieldStage.AIM -> tr("请手动核对方位和高度，取下平板，再移动镜筒。", "Check altitude and direction. Remove the tablet before moving the telescope.")
            FieldStage.FOCUS -> (if (hasGuide) tr("主镜和导星镜均已确认。进入三点极轴校准？", "Both scopes confirmed. Start polar setup?")
                else tr("主镜已确认（无导星模式）。进入三点极轴校准？", "Main scope confirmed (unguided). Start polar setup?")) +
                if (pa.count > 0) tr(" 继续会清空之前的极轴采样。", " Continuing clears previous polar samples.") else ""
            FieldStage.ALIGN -> if (pa.hits == 2) tr("两帧达标。锁紧底座后复核误差。", "Two passes. Check alignment after locking the base.")
                else tr("尚未连续两帧达标。请确认已自行校准，或返回继续测量。", "Two passes not verified. Confirm external alignment or return to measure.")
            FieldStage.VERIFY -> tr("请确认复拍星点清晰。结束向导后进入拍摄页，不会启动曝光。", "Verify sharp stars in a new frame. Finish opens Capture without starting an exposure.")
        }
        AlertDialog(onDismissRequest = { ask = false },
            title = { Text(tr(stage.zh, stage.en)) }, text = { Text(message) },
            confirmButton = { TextButton(enabled = allowNext, onClick = {
                ask = false
                if (stage == FieldStage.FOCUS) pa.reset()
                if (stage == FieldStage.VERIFY) finish() else change(FieldStage.entries[i + 1])
            }) { Text(if (stage == FieldStage.AIM) tr("已取下平板", "Tablet removed") else tr("确认", "Confirm")) } },
            dismissButton = { TextButton({ ask = false }) { Text(tr("返回", "Back")) } })
    }
    Column(Modifier.fillMaxSize()) {
        if (!expanded) {
            Row(Modifier.fillMaxWidth().background(console.panel)) {
                FieldStage.entries.forEachIndexed { n, step ->
                    val active = n == i
                    Column(Modifier.weight(1f).padding(horizontal = 3.dp)) {
                        Label("0${n + 1}  " + tr(step.zh, step.en), if (active) accent else dim, 15,
                            Modifier.padding(horizontal = 4.dp, vertical = 8.dp), bold = true)
                        Box(Modifier.fillMaxWidth().height(3.dp).background(if (active) accent else Edge))
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val wide = maxWidth >= 740.dp
            val tall = maxHeight > 445.dp
            val polar = stage == FieldStage.ALIGN
            @Composable fun preview(m: Modifier) {
                if (rough) {
                    val trial = if (guide) dualFocus.guide else dualFocus.main
                    val title = if (guide) tr("导星镜", "Guide") else tr("主镜", "Main")
                    Viewer(m, false, trial.frame, title,full=expanded) { expanded = !expanded }
                } else Viewer(m, polar,full=expanded) { expanded = !expanded }
            }
            @Composable fun controls(m: Modifier) {
                Column(m.background(console.panel).border(1.dp, Edge)
                    .verticalScroll(key(stage) { rememberScrollState() }).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!tall && !wide) Key(tr("查看画面", "View image"), Modifier.fillMaxWidth()) { expanded = true }
                    if (!online || cam.isBlank() || (polar && mount.isBlank()))
                        Label(tr("请到设备页连接 INDI 并分配主相机和赤道仪，再继续向导。",
                            "Connect INDI and assign camera and mount in Rig, then resume."), console.warning, lines = 4)
                    if (polar) {
                        Label(tr("选择远离天极的开阔星区。手动三拍时，每次同向只转赤经轴 10–30°。第三拍后开启实时测量。",
                            "Choose clear sky away from the pole. For manual samples rotate RA only, 10–30° each time in one direction. Then start live checks."), white, 14, lines = 6)
                        MountKey()
                    }
                    if (rough) DualFocusControls(guide) { guide = it }
                    else key(stage) { Panel(if (polar) 4 else 3, wide, {}, wizard = true, nav = {}) }
                }
            }
            when {
                stage == FieldStage.AIM -> AimPanel()
                expanded -> preview(Modifier.fillMaxSize())
                wide -> Row(Modifier.fillMaxSize()) {
                    preview(Modifier.weight(1f).fillMaxHeight())
                    controls(Modifier.width(if (this@BoxWithConstraints.maxWidth >= 1000.dp) 408.dp else 340.dp).fillMaxHeight())
                }
                else -> Column(Modifier.fillMaxSize()) {
                    if (tall) preview(Modifier.fillMaxWidth().fillMaxHeight(.36f))
                    controls(Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
        if (!expanded) Line {
            Key(tr("退出", "Exit"), enabled = free) { change(null) }
            if (i > 0) {
                Key(tr("上一步", "Back"), enabled = free) { previous() }
                Key(tr("设备", "Rig"), enabled = free) { devices() }
            }
            val next = FieldStage.entries.getOrNull(i + 1)
            Key(if (next == null) tr("完成 → 拍摄", "Finish → Capture") else tr("下一步", "Next") + "  →  " + tr(next.zh, next.en),
                Modifier.weight(1f), true, allowNext) { ask = true }
        }
    }
}

@Composable
private fun Rig.AimPanel() {
    var edge by rememberSaveable { mutableIntStateOf(0) }
    val lat = cfg["lat"].toDoubleOrNull()?.takeIf { it in -90.0..90.0 }
    val lon = cfg["lon"].toDoubleOrNull()?.takeIf { it in -180.0..180.0 }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Columns({
            val reading = poleReading(lat, lon, edge)
            if (lat != null && lon != null) AimDisplay(lat, reading)
            else Label(tr("先填写观测地点，或使用 GPS 获取坐标。", "Enter the observing site or use GPS."), accent, 18, lines = 3)
            Line {
                val measured = reading.measuredUt
                val expected = reading.expectedUt
                val abnormal = measured != null && expected != null && !plausibleStrength(measured, expected)
                Metric(tr("实测磁场强度", "MAGNETIC FIELD"), measured?.f(1) ?: "—", "µT",
                    Modifier.weight(1f), if (abnormal) console.warning else white)
                Metric(tr("当地地磁估计", "LOCAL MODEL"), expected?.f(1) ?: "—", "µT", Modifier.weight(1f))
            }
            if ((lat == null || lon == null) && reading.compass == Compass.ABSENT)
                Label(tr("无磁力计", "No magnetometer"), console.warning)
        }, {
            Section(tr("平板朝向 · 选靠近物镜的一边", "TABLET EDGE TOWARD OBJECTIVE"))
            Line {
                listOf("↑", "→", "↓", "←").forEachIndexed { n, arrow ->
                    Key(arrow, Modifier.weight(1f), edge == n) { edge = n }
                }
            }
            Label(tr("停转并回到机械零位，确认镜筒与赤经轴平行、物镜朝天极。屏幕朝上，将平板贴稳在与镜筒平行的平面上，防止滑落。",
                "Stop tracking and return home. Make sure the tube is parallel to RA, facing the pole. Secure the tablet face up on a flat surface parallel to the tube."), white, 15, lines = 8)
            Label(tr("只调底座高度和方位。方位从上往下看。磁吸壳、电机和金属会影响读数，请用地标复核，最后用星图解算校准。",
                "Adjust the base only. Rotation is viewed from above. Magnets, motors and metal can bias readings. Cross-check against a landmark, then plate solve."), dim, 14, lines = 7)
            SitePanel()
        })
    }
}

@Composable
private fun Rig.AimDisplay(lat: Double, reading: PoleReading) {
    val aim = reading.aim
    val az = aim?.clockwise
    val alt = aim?.lift
    val pole = if (lat < 0) tr("真南 180°", "True S 180°") else tr("真北 0°", "True N 0°")
    Section(tr("目标  /  ", "TARGET  /  ") + pole + "     ALT  ${abs(lat).f(1)}°")
    val tint = accent
    val grid = Edge
    val zone = console.good
    Canvas(Modifier.fillMaxWidth().height(228.dp).background(Ink).border(1.dp, Edge)) {
        val unit = size.minDimension / 12
        for (i in -5..5) {
            val x = center.x + i * unit
            val y = center.y + i * unit
            val color = if (i == 0) tint.copy(.6f) else grid.copy(.55f)
            drawLine(color, Offset(x, 0f), Offset(x, size.height))
            drawLine(color, Offset(0f, y), Offset(size.width, y))
        }
        for (i in listOf(1, 3, 5)) drawCircle(if (i == 1) zone else grid, unit * i, style = Stroke(1.dp.toPx()))
        if (alt != null) {
            val y = center.y + unit * alt.coerceIn(-5.5, 5.5).toFloat()
            if (az == null) drawLine(tint, Offset(0f, y), Offset(size.width, y), 3.dp.toPx())
            else {
                val dot = Offset(center.x - unit * az.coerceIn(-5.5, 5.5).toFloat(), y)
                drawLine(tint, center, dot, 1.5.dp.toPx())
                drawCircle(tint, 6.dp.toPx(), dot)
            }
        }
    }
    Line {
        Metric(tr("当前高度", "ALT"), aim?.altitude?.f(1) ?: "—", "°", Modifier.weight(1f))
        Metric(tr("真方位", "TRUE AZ"), aim?.azimuth?.f(1) ?: "—", "°", Modifier.weight(1f))
    }
    Line {
        fun adjustment(value: Double?, positive: String, negative: String): String = when {
            value == null -> "—"
            abs(value) < .05 -> "≈ 0°"
            else -> (if (value > 0) positive else negative) + " " + abs(value).f(1) + "°"
        }
        Label(adjustment(alt, tr("抬高", "Lift"), tr("降低", "Lower")), tint, 19, Modifier.weight(1f), true)
        Label(adjustment(az, tr("顺时针", "CW"), tr("逆时针", "CCW")), tint, 19, Modifier.weight(1f), true)
    }
    Label(when (reading.compass) {
        Compass.ACTIVE -> tr("让光点靠近中心 · 每格 1°，超出范围贴边显示。仅供粗调。", "Bring the dot to center. 1° per division, clipped at edges. Rough only.")
        Compass.VERTICAL -> tr("接近竖直，方位不可用。", "Near vertical. Azimuth unavailable.")
        Compass.DISTURBED -> tr("磁场异常或精度不足。远离干扰并校准指南针，方位请手动核对。", "Unreliable heading. Recalibrate away from metal and verify direction manually.")
        Compass.ABSENT -> if (aim == null) tr("无姿态传感器，请按目标值手调。", "No tilt sensor. Adjust manually.") else
            tr("无磁力计。横线指示高度，方位请手动核对。", "No compass. Line shows altitude only. Check direction manually.")
        Compass.WAITING -> tr("等待传感器读数，请保持平稳。", "Waiting for sensors. Hold steady.")
    }, if (az == null) console.warning else dim, 14, lines = 5)
}

@Composable
internal fun Rig.FocusCheck(ready: Boolean) {
    var measurements by remember(cam, cfg["afExp"]) { mutableStateOf(emptyList<Pair<Int, Double?>>()) }
    Key(tr("复拍核焦", "Verify focus"),
        Modifier.fillMaxWidth(), true, ready) {
        run("HFR") {
            val seconds = cfg.num("afExp").also { require(it in .01..60.0) { "0.01–60 s" } }
            val frame = lightShot(seconds)
            val count = frame.stars.size
            val hfr = if (count > 0) frame.hfr.takeIf { it.isFinite() && it > 0 } else null
            selected = null
            solution = null
            blindResult = null
            image = frame
            measurements = (measurements + (count to hfr)).takeLast(12)
            log("★ $count    HFR  " + (hfr?.f() ?: "—") + " px")
        }
    }
    measurements.lastOrNull()?.let { (count, hfr) ->
        Line {
            Metric("★  $count   /   HFR", hfr?.f() ?: "—", "px", Modifier.weight(1f))
            Metric(tr("前一帧", "PREVIOUS"), measurements.getOrNull(measurements.size - 2)?.second?.f() ?: "—",
                "px", Modifier.weight(1f))
        }
        if (count < 3) Label(tr("星点少于 3 颗，请调整后重试。", "Fewer than three stars. Adjust and retry."), console.warning)
    }
}
