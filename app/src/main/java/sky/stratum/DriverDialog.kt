package sky.stratum

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private fun Prop.summary(): String = when {
    writeOnly -> "WO"
    kind == "BLOB" -> "BLOB"
    kind == "Switch" -> fields.keys.filter { on(it) }.joinToString(" / ") { labels[it].orEmpty().ifBlank { it } }
    else -> fields.values.joinToString(" / ")
}.ifBlank { "—" }

@Composable
private fun StateTag(p: Prop) {
    Tag(p.state.ifBlank { "—" }, when (p.state) {
        "Ok" -> console.good
        "Busy" -> accent
        "Alert" -> console.warning
        else -> dim
    })
}

@Composable
fun Rig.DriverDialog(initial: String, initialName: String, close: () -> Unit) {
    val devices = props.map { it.device }.distinct()
    var device by remember { mutableStateOf(initial.takeIf { it in devices } ?: devices.firstOrNull().orEmpty()) }
    var detail by remember { mutableStateOf(initialName) }
    var query by remember { mutableStateOf("") }
    var group by remember { mutableStateOf<String?>(null) }
    var chooseDevice by remember { mutableStateOf(false) }
    val all = props.filter { it.device == device }
    val groups = all.groupingBy { it.group }.eachCount()
    val filtered = all.filter { (group == null || group == it.group) && it.matches(query) }
    val list = rememberLazyListState()
    LaunchedEffect(device, group, query) { list.scrollToItem(0) }
    fun back() { if (detail.isNotEmpty()) detail = "" else close() }
    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.safeDrawingPadding().padding(10.dp).widthIn(max = 620.dp).fillMaxSize()
            .border(1.dp, Edge), color = console.panel) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Line {
                    if (detail.isNotEmpty()) Key(tr("‹ 列表", "‹ List")) { detail = "" }
                    Label(tr("驱动属性", "INDI PROPERTIES"), white, 18, Modifier.weight(1f), true)
                    Key(tr("关闭", "Close")) { close() }
                }
                Box {
                    Key("$device   /   ${all.size}  ▾", Modifier.fillMaxWidth()) { chooseDevice = true }
                    DropdownMenu(chooseDevice, { chooseDevice = false }) {
                        devices.forEach {
                            DropdownMenuItem({ Text(it) }, {
                                device = it
                                detail = ""
                                group = null
                                query = ""
                                chooseDevice = false
                            })
                        }
                    }
                }
                if (!online || all.isEmpty()) {
                    Label(tr("设备已离线或没有可用属性", "Device offline or no properties"), dim)
                } else if (detail.isNotEmpty()) {
                    val p = all.firstOrNull { it.name == detail }
                    if (p == null) Label(tr("此属性已移除", "Property removed"), dim)
                    else key(p.key) { DriverEditor(p) }
                } else {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(tr("搜索分组、属性或字段", "Search groups, properties or fields")) },
                        trailingIcon = { if (query.isNotEmpty()) TextButton({ query = "" }) { Text("×") } })
                    key(device) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Key(tr("全部", "All") + "  " + all.size, hot = group == null) { group = null }
                            groups.toSortedMap().forEach { (name, count) ->
                                Key(name.ifBlank { tr("其他", "Other") } + "  $count", hot = group == name) {
                                    group = name
                                }
                            }
                        }
                    }
                    if (all.any { it.name == "CONFIG_PROCESS" && it.kind == "Switch" && it.writable }) {
                        Key(tr("驱动配置管理", "Manage driver configuration") + "   /   CONFIG_PROCESS",
                            Modifier.fillMaxWidth()) { detail = "CONFIG_PROCESS" }
                    }
                    if (filtered.isEmpty()) Label(tr("无匹配属性，请更换分组或搜索词", "No matches. Change the group or search."), dim)
                    LazyColumn(state = list, modifier = Modifier.weight(1f)) {
                        items(filtered, key = { it.key }) { p ->
                            Row(Modifier.fillMaxWidth().clickable { detail = p.name }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Column(Modifier.weight(1f)) {
                                    Label(p.label.ifBlank { p.name }, white, 16, bold = true)
                                    Label(listOf(p.group, p.name).filter { it.isNotBlank() }.joinToString(" / "), dim, 11)
                                    Label(p.summary(), if (p.editable) console.good else dim, 13, lines = 1)
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    StateTag(p)
                                    Label(when {
                                        !p.editable -> tr("只读", "Read only")
                                        p.writeOnly -> tr("只写", "Write only")
                                        else -> tr("配置 ›", "Edit ›")
                                    }, if (p.editable) accent else dim, 12)
                                }
                            }
                            HorizontalDivider(color = Edge.copy(.55f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Rig.DriverEditor(p: Prop) {
    val drafts = remember { mutableStateMapOf<String, String>() }
    var ask by remember { mutableStateOf<Map<String, String>?>(null) }
    var result by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    val ready = p.editable && !busy && !guiding && p.state != "Busy" && !sending
    val invalid = drafts.keys.any { it !in p.fields || (p.kind == "Number" &&
        !(p.numbers[it] ?: NumberSpec()).accepts(drafts.getValue(it))) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Section(p.label.ifBlank { p.name })
        Label(p.name, white, 14, lines = 4)
        Line {
            StateTag(p)
            Label(listOf(p.group, p.kind, p.rule).filter { it.isNotBlank() }.joinToString(" / "),
                dim, 12, Modifier.weight(1f))
        }
        if (p.name == "CONFIG_PROCESS")
            Label(tr("保存操作由 INDI 主机执行。载入会改变设备当前设置，清除会删除已保存的配置。",
                "The INDI host saves these settings. Loading changes the device. Purging deletes the saved configuration."),
                dim, 12, lines = 5)
        if (!p.editable) Label(tr("只读", "Read only"), dim)
        if (p.writeOnly) Label(tr("只写", "Write only"), dim)
        if (busy || guiding) Label(tr("任务进行中，暂不可修改", "Session active. Editing locked."), dim)
        p.fields.forEach { (field, value) ->
            val label = p.labels[field].orEmpty().ifBlank { field }
            val name = if (p.name != "CONFIG_PROCESS") label else when (field) {
                "CONFIG_SAVE" -> tr("保存当前配置", "Save current configuration")
                "CONFIG_LOAD" -> tr("载入已保存配置", "Load saved configuration")
                "CONFIG_DEFAULT" -> tr("恢复默认配置", "Restore defaults")
                "CONFIG_PURGE" -> tr("清除已保存配置", "Purge saved configuration")
                else -> label
            }
            val current = if (p.writeOnly) "" else value
            HorizontalDivider(color = Edge)
            if (name != field) Label(field, dim, 11, lines = 4)
            when {
                !p.editable -> {
                    Label(name, white, 14)
                    Label(current.ifBlank { "—" }, console.good, 14, lines = 10)
                }
                p.kind == "Switch" -> {
                    val on = !p.writeOnly && p.on(field)
                    val action = p.name == "CONFIG_PROCESS" || p.writeOnly
                    Key(if (action) name else "$name   /   $current", Modifier.fillMaxWidth(), on, ready,
                        danger = p.name == "CONFIG_PROCESS" && field == "CONFIG_PURGE") {
                        ask = mapOf(field to if (on && p.rule != "OneOfMany") "Off" else "On")
                    }
                }
                else -> {
                    val raw = drafts[field] ?: current
                    val spec = p.numbers[field]
                    val bad = field in drafts && p.kind == "Number" && !(spec ?: NumberSpec()).accepts(raw)
                    OutlinedTextField(raw, {
                        if (it == current) drafts.remove(field) else drafts[field] = it
                    }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(name) }, enabled = ready, isError = bad)
                    if (field in drafts && !p.writeOnly) Label(tr("当前 ", "Current ") + current, dim)
                    if (spec != null) {
                        val range = listOfNotNull(spec.min.takeIf { it.isNotBlank() }?.let { "MIN $it" },
                            spec.max.takeIf { it.isNotBlank() }?.let { "MAX $it" },
                            spec.step.takeIf { it.toDoubleOrNull()?.let { n -> n > 0 } == true }?.let { "STEP $it" })
                        if (range.isNotEmpty()) Label(range.joinToString("   "), dim, 12)
                    }
                    if (bad) Label(tr("请输入范围内的十进制数", "Enter a decimal within range"), console.warning)
                }
            }
        }
        if (p.editable && p.kind != "Switch") Line {
            Key(tr("还原", "Reset"), enabled = drafts.isNotEmpty()) { drafts.clear() }
            Key(tr("写入更改", "Apply changes"), Modifier.weight(1f), true, ready && !invalid && drafts.isNotEmpty()) {
                ask = drafts.toMap()
            }
        }
        if (sending) Label(tr("等待驱动回应…", "Waiting for driver…"), dim)
        else if (result.isNotBlank()) Label(result, if (result.startsWith("!")) console.warning else console.good, lines = 4)
        Spacer(Modifier.height(8.dp))
    }
    ask?.let { changes ->
        val link = remember { runCatching { conn() }.getOrNull() }
        AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text(tr("确认写入设备？", "Apply to device?")) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(p.device + "\n" + p.name)
                changes.forEach { (k, v) -> Text("$k → $v") }
                if (p.name == "CONFIG_PROCESS" && "CONFIG_PURGE" in changes)
                    Text(tr("这会删除主机上的已保存配置。", "This deletes the saved configuration on the host."))
                Text(tr("命令可能立即执行，请核对设备状态、限位与周边空间。",
                    "Commands may run immediately. Check equipment, limits and clearance."))
            } },
            confirmButton = { TextButton(enabled = ready && !invalid && link != null, onClick = {
                ask = null
                sending = true
                run("INDI / " + p.name) {
                    try {
                        check(online && conn() === link && !guiding)
                        val live = prop(p.device, p.name)
                        check(live.editable && live.kind == p.kind && live.rule == p.rule)
                        val args = changes.map { (field, raw) ->
                            check(field in live.fields)
                            if (live.kind == "Number") check((live.numbers[field] ?: NumberSpec()).accepts(raw))
                            field to if (live.kind == "Number") raw.trim() else raw
                        }.toTypedArray()
                        if (p.device == guider && p.name in setOf(guidePrefix+"_FRAME",guidePrefix+"_BINNING")) {
                            calibration = null
                            guideInfo = ""
                        }
                        requireNotNull(link).setAndAwait(live, 10000, *args)
                        if (online && conn() === link) props = link.props.values.sortedBy { it.key }
                        drafts.clear()
                        result = tr("驱动已回应", "Driver replied")
                    } catch (e: Exception) {
                        result = tr("! 未确认，请核对设备状态 ", "! Unconfirmed. Check device state ") + p.name
                    } finally {
                        sending = false
                        log(result)
                    }
                }
            }) { Text(tr("确认", "Confirm")) } },
            dismissButton = { TextButton({ ask = null }) { Text(tr("取消", "Cancel")) } },
        )
    }
}
