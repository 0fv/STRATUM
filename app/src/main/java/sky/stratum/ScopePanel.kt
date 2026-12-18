package sky.stratum

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private fun Rig.scopeTitle(path: OpticalPath) = if (path == OpticalPath.MAIN)
    tr("主望远镜", "Main telescope") else tr("导星镜", "Guide scope")

private fun Rig.binding(path: OpticalPath) = path.binding(props, if(path==OpticalPath.GUIDE && head) "" else cfg[path.camera], mount)

@Composable
internal fun Rig.ScopeKey(path: OpticalPath, modifier: Modifier = Modifier.fillMaxWidth()) {
    var open by remember { mutableStateOf(false) }
    val source = binding(path)
    val focal = cfg[path.focal].positive() ?: source?.focal
    val aperture = cfg[path.aperture].positive() ?: source?.aperture
    val summary = if (focal == null && aperture == null) tr("设置", "Setup")
        else (aperture?.opticalText() ?: "—") + " / " + (focal?.opticalText() ?: "—") + " mm"
    Key(scopeTitle(path) + "  ·  " + summary + "  ›", modifier) { open = true }
    if (open) Dialog(onDismissRequest = { open = false },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.safeDrawingPadding().imePadding().padding(10.dp).widthIn(max = 540.dp)
            .fillMaxWidth().border(1.dp, Edge), color = console.panel) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Line {
                    Label(scopeTitle(path), white, 20, Modifier.weight(1f), true)
                    Key(tr("关闭", "Close")) { open = false }
                }
                val guide = path == OpticalPath.GUIDE
                if(guide && head) Label(cam+" / CCD2",accent) else Pick(path.camera, if (guide) tr("导星相机", "Guide camera") else tr("主相机", "Camera"),
                    props.map { it.device }.distinct())
                key(cfg[path.camera], source?.prop?.key) { ScopeFields(path, source) }
            }
        }
    }
}

@Composable
private fun Rig.ScopeFields(path: OpticalPath, source: ScopeBinding?) {
    val guide = path == OpticalPath.GUIDE
    val device = if(guide && head) cam else cfg[path.camera]
    val prefix=if(guide && head) "GUIDER" else "CCD"
    val info = get(device, prefix+"_INFO")?.fields.orEmpty()
    val hardwarePixel = info["CCD_PIXEL_SIZE"].positive() ?: info["CCD_PIXEL_SIZE_X"].positive()
    val bins = get(device, prefix+"_BINNING")?.fields.orEmpty()
    fun bin(key: String) = bins[key].positive()?.toInt()?.coerceAtLeast(1) ?: 1
    val free = !busy && !guiding
    var f by remember { mutableStateOf(cfg[path.focal].ifBlank { source?.focal.opticalText() }) }
    var a by remember { mutableStateOf(cfg[path.aperture].ifBlank { source?.aperture.opticalText() }) }
    var px by remember { mutableStateOf(cfg[path.pixel]) }
    var result by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val optics = Optics(f.positive(), a.positive(), if (px.isBlank()) hardwarePixel else px.positive(),
        bin("HOR_BIN"), bin("VER_BIN"), info["CCD_MAX_X"].positive()?.toInt(), info["CCD_MAX_Y"].positive()?.toInt())
    val valid = listOf(f, a, px).all { it.isBlank() || it.positive() != null }
    val sameCamera = device.isNotBlank() && cam == cfg["guide"]
    val args = source?.arguments(f, a)
    fun storeLocal() {
        if (guide && (cfg[path.focal] != f || cfg[path.pixel] != px)) calibration = null
        cfg[path.focal] = f.trim()
        cfg[path.aperture] = a.trim()
        cfg[path.pixel] = px.trim()
    }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Section(tr("光学参数", "OPTICS"))
        Line {
            OutlinedTextField(a, { a = it; result = "" }, Modifier.weight(1f), enabled = free, singleLine = true,
                label = { Text(tr("口径 mm", "Aperture mm")) }, isError = a.isNotBlank() && optics.aperture == null)
            OutlinedTextField(f, { f = it; result = "" }, Modifier.weight(1f), enabled = free, singleLine = true,
                label = { Text(tr("有效焦距 mm", "Focal length mm")) }, isError = f.isNotBlank() && optics.focal == null)
        }
        Label(tr("使用减焦镜或增倍镜时，填入组合后的焦距。", "Include any reducer or Barlow in the focal length."), dim, 12)
        OutlinedTextField(px, { px = it; result = "" }, Modifier.fillMaxWidth(), enabled = free, singleLine = true,
            label = { Text(tr("像元 µm · 留空自动", "Pixel µm · blank for auto")) },
            placeholder = { Text(hardwarePixel.opticalText()) }, isError = px.isNotBlank() && optics.pixel == null)
        if (!valid) Label(tr("请输入正数或留空", "Enter positive numbers or leave blank"), console.warning)
        Label("f/" + (optics.ratio?.f(2) ?: "—") + "    " + (optics.pixel?.f(2) ?: "—") +
            " µm    BIN ${optics.binX} × ${optics.binY}", dim)
        if (optics.scaleX != null && optics.scaleY != null) {
            val scale = if (optics.binX == optics.binY) optics.scaleX.f(3)
                else optics.scaleX.f(3) + " × " + optics.scaleY.f(3)
            Label(tr("像素尺度  ", "Image scale  ") + scale + "″/px", console.good, 16)
        }
        if (optics.fieldWidth != null && optics.fieldHeight != null)
            Label(tr("全幅视场  ", "Full field  ") + optics.fieldWidth.f(1) + "′ × " + optics.fieldHeight.f(1) + "′")
        Line {
            Key(tr("保存到本机", "Save locally"), Modifier.weight(1f), enabled = free && valid) {
                storeLocal()
                result = tr("本机参数已保存", "Local optics saved")
            }
            if (!guide) Key(tr("用于解析", "Use for solver"), Modifier.weight(1f),
                enabled = free && valid && optics.solverScale != null) {
                storeLocal()
                cfg["scale"] = optics.solverScale.opticalText()
                if (optics.width != null && optics.height != null) {
                    cfg["width"] = (optics.width / optics.binX).toString()
                    cfg["height"] = (optics.height / optics.binY).toString()
                }
                result = tr("已保存并更新解析尺度，照片标头优先", "Saved solver scale. Frame metadata takes priority.")
            }
        }
        if (guide && external) Label(tr("PHD2 使用主机端设备方案。", "PHD2 uses its own equipment profile."), dim)
        if (!guide && optics.binX != optics.binY)
            Label(tr("解析需要相同的水平与垂直合并倍数。", "Solver requires equal X and Y binning."), dim)
        Section(tr("设备参数", "INDI OPTICS"))
        if (source == null) {
            Label(tr("连接并分配相机或赤道仪后可读取驱动支持的参数。当前可保存到本机。",
                "Assign a connected camera or mount that provides optics. Local settings are available."), dim, lines = 4)
        } else {
            Label(source.prop.key, dim, 12)
            val aperture = source.aperture?.opticalText()?.plus(" mm") ?: tr("未设置", "Unset")
            val focal = source.focal?.opticalText()?.plus(" mm") ?: tr("未设置", "Unset")
            Label(tr("口径 $aperture    焦距 $focal", "Aperture $aperture    Focal length $focal"))
            val conflict = sameCamera && source.prop.name == "SCOPE_INFO"
            if (conflict) Label(tr("两路相机相同，请先区分主相机与导星相机。", "Assign separate cameras before writing."), console.warning)
            if (!source.prop.editable) Label(tr("驱动只读", "Read only"), dim)
            else if (a.positive() != null && f.positive() != null && args == null && source.prop.state != "Busy")
                Label(tr("参数超出驱动范围", "Values outside driver limits"), console.warning)
            Line {
                Key(tr("读取 INDI", "Read INDI"), Modifier.weight(1f),
                    enabled = free && (source.focal != null || source.aperture != null)) {
                    f = source.focal.opticalText()
                    a = source.aperture.opticalText()
                    result = tr("已填入设备参数", "Loaded device values")
                }
                Key(tr("写入 INDI", "Write INDI"), Modifier.weight(1f), true,
                    free && online && valid && args != null && !conflict) { confirm = true }
            }
        }
        if (result.isNotBlank()) Label(result, if (result.startsWith("!")) console.warning else console.good, lines = 4)
    }
    if (confirm && source != null) {
        val link = remember { runCatching { conn() }.getOrNull() }
        AlertDialog(onDismissRequest = { confirm = false },
            title = { Text(tr("确认写入", "Write") + " · " + scopeTitle(path)) },
            text = { Text(source.prop.key + "\n" + tr("口径 $a mm  ·  有效焦距 $f mm\n同时保存本机参数。",
                "Aperture $a mm · Focal length $f mm\nAlso save locally.")) },
            dismissButton = { TextButton({ confirm = false }) { Text(tr("取消", "Cancel")) } },
            confirmButton = { TextButton(enabled = free && link != null && args != null, onClick = {
                confirm = false
                run(source.prop.name) {
                    try {
                        val expectedDevice = if (guide && head) cam else cfg[path.camera]
                        val bindDevice = if (guide && head) "" else device
                        check(!guiding && link != null && conn() === link && expectedDevice == device)
                        val live = requireNotNull(path.binding(link.props.values.toList(), bindDevice, mount))
                        check(live.prop.key == source.prop.key && live.arguments(f, a) == args)
                        if (guide) calibration = null
                        val values = requireNotNull(args)
                        val reply = link.setAndAwait(live.prop, 10000, *values.toList().toTypedArray())
                        check(conn() === link && live.matches(reply, values))
                        storeLocal()
                        result = tr("驱动已确认，已保存到本机", "Driver confirmed. Saved locally.")
                    } catch (e: Exception) {
                        result = tr("! 写入未确认，请核对驱动当前值", "! Unconfirmed. Check driver values.")
                    }
                    log(result)
                }
            }) { Text(tr("确认", "Confirm")) } })
    }
}
