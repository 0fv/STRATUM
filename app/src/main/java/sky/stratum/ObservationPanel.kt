package sky.stratum

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.*

fun Rig.listTitle(id: String = observations.active) = id.ifEmpty { tr("收藏", "Favorites") }

@Composable
fun Rig.Bookmark(name: String, modifier: Modifier = Modifier) {
    val book = observations
    val item = book.entries[name]
    val action = if (item == null) tr("加入", "Add to") else tr("移出", "Remove from")
    val description = "$action ${listTitle()} · $name"
    var confirm by rememberSaveable(name, book.active) { mutableStateOf(false) }
    val star = if (item != null) "★" else "☆"
    Key(star,
        modifier.semantics { contentDescription = description }, hot = item != null) {
        when (item) {
            null -> book.update(name, Observation())
            Observation() -> book.update(name, null)
            else -> confirm = true
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(description) },
        text = { Text(tr("同时删除本清单内该目标的笔记和观测状态。", "Also delete its notes and status in this list.")) },
        confirmButton = { TextButton({ book.update(name, null); confirm = false }) { Text(tr("移出","Remove")) } },
        dismissButton = { TextButton({ confirm = false }) { Text(tr("取消","Cancel")) } })
}

@Composable
fun Rig.ObservationEditor(name: String, close: () -> Unit) {
    val book = observations
    val old = book.entries[name]
    var notes by rememberSaveable { mutableStateOf(old?.notes.orEmpty()) }
    var seen by rememberSaveable { mutableStateOf(old?.seen == true) }
    Sheet("$name   /   ${listTitle()}", close) {
        Line {
            Key(tr("待观测","Pending"), Modifier.weight(1f), !seen) { seen = false }
            Key(tr("已观测","Observed"), Modifier.weight(1f), seen) { seen = true }
        }
        OutlinedTextField(notes, { if (it.length <= NOTE_LIMIT) notes = it }, Modifier.fillMaxWidth(),
            minLines = 3, maxLines = 6, label = { Text(tr("观测笔记","Observing notes")) })
        Line {
            Label("${notes.length} / $NOTE_LIMIT", dim, 13, Modifier.weight(1f))
            Key(if (old == null) tr("加入清单并保存","Add & save") else tr("保存记录","Save record"), hot = true) {
                book.update(name, Observation(notes, seen))
                close()
            }
        }
    }
}

@Composable
fun Rig.ManageLists(day: LocalDate, close: () -> Unit, open: () -> Unit) {
    val book = observations
    val task = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf(false) }
    var includeNotes by rememberSaveable { mutableStateOf(false) }
    var preview by remember { mutableStateOf<ListPreview?>(null) }
    var message by rememberSaveable { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    val catalog = targets
    // Restore the URI on rotation instead of putting the entire import in the activity bundle.
    var selectedFile by rememberSaveable { mutableStateOf<android.net.Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) selectedFile = uri
    }
    LaunchedEffect(selectedFile, catalog) {
        val uri = selectedFile ?: return@LaunchedEffect
        if (catalog.isEmpty()) return@LaunchedEffect
        working = true
        message = ""
        try {
            preview = withContext(Dispatchers.IO) {
                requireNotNull(app.contentResolver.openInputStream(uri)).use { readObservations(it, catalog) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            selectedFile = null
            message = tr("读取失败，请检查格式、文件大小和笔记长度。","Check the format, file size and note length.")
        } finally { working = false }
    }
    val writer = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) task.launch {
            working = true
            val entries = book.entries
            message = try {
                withContext(Dispatchers.IO) {
                    val data = observationXml(day, entries, includeNotes)
                    requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { it.write(data) }
                }
                tr("已导出","Exported") + " · " + entries.size
            } catch (e: Exception) {
                tr("写入失败，请检查目录和 2 MB 大小限制。","Export failed. Check folder and 2 MB limit.")
            } finally { working = false }
        }
    }
    Sheet(tr("观测清单","Observing lists"), close) {
        if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (message.isNotBlank()) Label(message, white, lines = 3)
        Columns({
            Section(tr("选择清单","SELECT LIST"))
            for (id in listOf("") + book.lists) {
                Key(listTitle(id) + "   /   " + book.members(id).size, Modifier.fillMaxWidth(),
                    id == book.active, !working) { book.select(id); open() }
            }
            if (book.active.isNotEmpty()) {
                Key(tr("删除当前清单","Delete current list"), enabled = !working) { confirm = true }
            }
        }, {
            Section(tr("新建或导入","NEW OR IMPORT"))
            val id = name.trim()
            val valid = id.isNotEmpty() && id !in book.lists && id !in listOf("收藏","Favorites")
            OutlinedTextField(name, { if (it.length <= 32) name = it }, Modifier.fillMaxWidth(),
                isError = id.isNotEmpty() && !valid, singleLine = true,
                label = { Text(tr("新清单名称","New list name")) })
            val imported = preview
            if (imported != null) {
                Label(tr("已匹配","Matched") + " ${imported.matched.size}   /   " +
                    tr("未知或重复","Unknown or duplicate") + " ${imported.skipped.size}", white)
                if (imported.skipped.isNotEmpty()) Label(imported.skipped.take(5).joinToString(), console.warning)
                Label(imported.matched.keys.take(8).joinToString(), dim, lines = 3)
            }
            Line {
                Key(if (imported == null) tr("选文件","Choose file") else tr("取消导入","Cancel import"),
                    Modifier.weight(1f), enabled = !working && catalog.isNotEmpty()) {
                    if (imported != null) { preview = null; selectedFile = null } else picker.launch(arrayOf("*/*"))
                }
                Key(if (imported == null) tr("新建","Create") else tr("确认导入","Import"),
                    Modifier.weight(1f), true, valid && !working && (selectedFile == null || !imported?.matched.isNullOrEmpty())) {
                    book.create(id, imported?.matched.orEmpty())
                    open()
                }
            }
            Label(tr("支持 KStars 会话与收藏 .obslist，最大 2 MB。按星表名称匹配，保留笔记，沿用本机日期和站点。",
                "KStars session or wishlist .obslist up to 2 MB. Matches catalog names and keeps notes. Uses local date and site."), dim, lines = 5)
            Section(tr("导出当前清单","EXPORT CURRENT LIST"))
            Label("${listTitle()}   /   $day", white)
            Line {
                Key(tr("包含笔记","Include notes"), Modifier.weight(1f), includeNotes, !working) { includeNotes = !includeNotes }
                Key(tr("导出","Export") + " .obslist", Modifier.weight(1f), enabled = !working && book.entries.isNotEmpty()) {
                    writer.launch("STRATUM-$day.obslist")
                }
            }
            if (includeNotes) Label(tr("在 KStars 打开时，随文件导出的笔记会更新桌面同名天体的日志。",
                "Opening in KStars updates desktop logs for targets with exported notes."), console.warning, lines = 4)
        })
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(tr("删除清单","Delete list") + " · " + listTitle()) },
        text = { Text(tr("此清单中的所有笔记和观测状态将一并删除。","All records in this list will be deleted.")) },
        confirmButton = { TextButton({ book.delete(); open() }) { Text(tr("删除","Delete")) } },
        dismissButton = { TextButton({ confirm = false }) { Text(tr("取消","Cancel")) } })
}
