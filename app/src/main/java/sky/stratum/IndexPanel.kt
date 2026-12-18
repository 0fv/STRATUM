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
import androidx.compose.ui.window.Dialog

@Composable
fun Rig.BlindTools(showSolve: Boolean = true) {
    var open by remember { mutableStateOf(false) }
    val store = indexes
    val available = store.ready.size
    if (showSolve) {
        Key(
            tr("全天盲解", "Blind solve"),
            Modifier.fillMaxWidth(),
            true,
            image != null && !busy && !guiding && store.active != -1,
        ) {
            if (available == 0) open = true else run("WCS") { blindSolve() }
        }
        blindResult?.let { r ->
            Label(r.coordinates(), accent, 13)
            Label(
                "${r.scale.f(3)}″/px   PA ${r.angle.f(2)}°   " +
                    tr("匹配", "Matches") +
                    " ${r.count}",
                white,
                12,
            )
            Label("INDEX ${r.band}    ln(O) ${r.logOdds.f(1)}", dim, 11)
        }
    }
    Key(
        tr("离线索引", "Offline indexes") +
            "    /    " +
            if (store.active > 0) ("${store.active}  " + store.received.disk())
            else tr("已安装 $available 组", "$available installed"),
        Modifier.fillMaxWidth(),
    ) {
        open = true
    }
    if (open) IndexDialog { open = false }
}

@Composable
fun Rig.IndexDialog(close: () -> Unit) {
    val store = indexes
    val width = recommendedWidth()
    val ordered = remember(width) { store.bands.sortedBy { it.priority(width) } }
    var remove by remember { mutableStateOf<IndexBand?>(null) }
    val importer =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) store.importFiles(uris)
        }
    Dialog(onDismissRequest = close) {
        Surface(Modifier.border(1.dp, Edge), color = console.panel) {
            Column(
                Modifier.fillMaxWidth().fillMaxHeight(.89f).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Line {
                    Label(tr("全天盲解索引", "Blind indexes"), white, 17, Modifier.weight(1f), true)
                    Key(tr("关闭", "Close")) { close() }
                }
                Label("Astrometry.net    /    " + tr("剩余 ", "Free ") + store.free.disk(), dim, 12)
                Label(
                    tr(
                        "按视场宽 ${width.f(1)}′ 排序。先下载推荐组，失败时再补邻近尺度。",
                        "Sorted for ${width.f(1)}′ width. Start with the suggested band and add neighbors if needed.",
                    ),
                    white,
                    12,
                )
                if (store.message.isNotBlank()) Label(store.message, accent, 12)
                if (store.active > 0) {
                    val b = store.bands.first { it.id == store.active }
                    Line {
                        Label(
                            store.received.disk() + " / " + b.bytes.disk(),
                            white,
                            12,
                            Modifier.weight(1f),
                        )
                        Key(tr("暂停", "Pause")) { store.pause() }
                    }
                    Gauge(store.received.toFloat() / b.bytes.coerceAtLeast(1))
                }
                HorizontalDivider(color = Edge)
                LazyColumn(Modifier.weight(1f)) {
                    items(ordered, key = { it.id }) { b ->
                        val ready = b.id in store.ready
                        val exists = (store.saved[b.id] ?: 0) > 0L
                        val enabled = store.active == 0 && !busy
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Line {
                                Label(
                                    b.id.toString(),
                                    if (ready) console.good else if (b == ordered.first()) accent else white,
                                    15,
                                    bold = true,
                                )
                                Label("${b.lo}–${b.hi}′", dim, 11, Modifier.weight(1f))
                                Label(b.bytes.disk(), white, 12)
                            }
                            Line {
                                Label(
                                    if (ready) tr("已校验", "Verified")
                                    else if (b == ordered.first()) tr("推荐", "Suggested")
                                    else if (exists) store.saved.getValue(b.id).disk()
                                    else tr("${b.parts.size} 个文件", "${b.parts.size} files"),
                                    dim,
                                    12,
                                    Modifier.weight(1f),
                                )
                                if (exists)
                                    Key(tr("删除", "Delete"), enabled = enabled) { remove = b }
                                if (!ready)
                                    Key(
                                        if (exists) tr("续传", "Resume") else tr("下载", "Get"),
                                        hot = b == ordered.first(),
                                        enabled = enabled,
                                    ) {
                                        store.fetch(b)
                                    }
                            }
                        }
                        HorizontalDivider(color = Edge)
                    }
                }
                Key(
                    tr("导入官方索引文件", "Import official indexes"),
                    Modifier.fillMaxWidth(),
                    enabled = store.active == 0 && !busy,
                ) {
                    importer.launch(arrayOf("*/*"))
                }
            }
        }
    }
    remove?.let { b ->
        AlertDialog(
            modifier = Modifier.border(1.dp, console.warning),
            titleContentColor = console.warning,
            onDismissRequest = { remove = null },
            title = { Text(tr("删除索引 ${b.id}？", "Delete index ${b.id}?")) },
            text = {
                Text(
                    tr(
                        "将删除本组全部文件和下载进度。",
                        "All files and partial downloads in this band will be removed.",
                    )
                )
            },
            confirmButton = {
                TextButton({
                    store.delete(b)
                    remove = null
                }) {
                    Text(tr("删除", "Delete"))
                }
            },
            dismissButton = { TextButton({ remove = null }) { Text(tr("取消", "Cancel")) } },
        )
    }
}
