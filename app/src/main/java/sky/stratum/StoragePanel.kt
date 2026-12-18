package sky.stratum

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun Rig.StoragePanel(open: (String, String) -> Unit) {
    val free = !busy && !guiding
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && !busy && !guiding) run("FITS + RAW") {
            try {
                photos.choose(uri)
                log(tr("已更新图片目录", "Photo folder updated"))
            } catch (e: Exception) {
                error(tr("目录不可写，请选择其他文件夹", "Cannot write here. Choose another folder."))
            }
        }
    }
    Section(tr("图片存储", "PHOTO STORAGE"))
    Pick("upload", tr("保存到", "Save to"), listOf("BOTH", "CLIENT", "LOCAL"))
    Label(tr("本机目录  /  FITS + RAW", "DEVICE FOLDER  /  FITS + RAW"), dim, 12)
    Label(photos.title(), white, 13, lines = 4)
    Line {
        Key(tr("选择文件夹", "Choose folder"), Modifier.weight(1f), enabled = free) {
            runCatching { picker.launch(photos.tree) }
                .onFailure { log(tr("无法打开文件选择器", "No system picker available")) }
        }
        if (photos.tree != null) Key(tr("恢复默认", "Default"), enabled = free) {
            run("FITS + RAW") { photos.choose(null) }
        }
    }
    if (cfg["upload"] == "LOCAL") Label(tr("仅主机模式下，本机不接收拍摄原片。", "Host only. No original is sent here."), dim)
    if (cfg["upload"] != "CLIENT") {
        val upload = get(cam, "UPLOAD_SETTINGS")
        Label(tr("主机目录  /  INDI", "HOST FOLDER  /  INDI"), dim, 12)
        if (upload != null) {
            Label(upload.fields["UPLOAD_DIR"].orEmpty().ifBlank { "—" }, lines = 4)
            Key(tr("目录与文件名前缀", "Folder and prefix"), Modifier.fillMaxWidth()) { open(cam, upload.name) }
        } else Label(tr("连接主相机后由驱动提供目录设置。", "Connect a camera that provides UPLOAD_SETTINGS."), dim, lines = 3)
    }
}

