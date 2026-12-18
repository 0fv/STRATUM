package sky.stratum

import android.content.res.AssetManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.zip.ZipInputStream

// Entries are read from packaged assets only. Keep large NDK texts off the UI thread.
private fun AssetManager.documents(group: String): List<String> {
    if (!group.endsWith(".zip")) {
        return list(group).orEmpty().filterNot { it.endsWith(".zip") }
    }
    return ZipInputStream(open(group)).use { zip ->
        buildList {
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory && !entry.name.endsWith(".sha256")) add(entry.name)
            }
        }
    }
}

private fun AssetManager.document(group: String, name: String): String {
    val bytes = if (!group.endsWith(".zip")) open("$group/$name").use { it.readBytes() }
    else ZipInputStream(open(group)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: error(name)
            if (entry.name == name) break
        }
        zip.readBytes()
    }
    val text = bytes.toString(Charsets.UTF_8)
    return if ('\uFFFD' in text) bytes.toString(Charsets.ISO_8859_1) else text
}

internal fun licensePages(text: String, size: Int = 3000): List<String> {
    require(size > 1)
    return buildList {
        var start = 0
        while (start < text.length) {
            var end = minOf(text.length, start + size)
            if (end < text.length) {
                val line = text.lastIndexOf('\n', end - 1)
                if (line >= start + size / 2) end = line + 1
                if (text[end - 1].isHighSurrogate()) end--
            }
            add(text.substring(start, end))
            start = end
        }
    }
}

@Composable
internal fun Rig.LicenseBrowser() {
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    var file by rememberSaveable { mutableStateOf<String?>(null) }
    var page by rememberSaveable { mutableIntStateOf(0) }
    val title = tr("开源许可与署名", "Open source licenses")
    Key(title, Modifier.fillMaxWidth()) { group = "" }
    val folder = group ?: return
    val name = file
    val categories = linkedMapOf(
        "notices" to tr("项目、星表与许可证", "Project, catalogs and licenses"),
        "notices/static-notices.zip" to tr("内置算法与星表来源", "Algorithms and catalog sources"),
        "siril/notices.zip" to tr("Siril 与运行库", "Siril and runtime libraries"),
        "notices/native-notices.zip" to tr("NDK 与 GNU libc", "NDK and GNU libc"),
        "notices/android-notices.zip" to tr("Android 依赖", "Android dependencies"),
        "licenses" to tr("字体", "Fonts")
    )
    fun back() {
        page = 0
        if (name != null) file = null else group = if (folder.isEmpty()) null else ""
    }
    key(folder, name) {
        val items by produceState<Result<List<String>>?>(null, folder, name) {
            value = null
            if (folder.isNotEmpty()) value = withContext(Dispatchers.IO) {
                runCatching {
                    if (name == null) app.assets.documents(folder).sorted()
                    else licensePages(app.assets.document(folder, name))
                }
            }
        }
        // Reset the sheet scroll on navigation, including between long licence pages.
        key(folder, name, page) {
            Sheet(title, { group = null; file = null; page = 0 }) {
                if (folder.isEmpty()) {
                    Label("STRATUM · GPL-3.0-or-later", white, 18, bold = true)
                    Text(tr("本软件不提供担保。你可按许可修改、再分发，并为调试修改过的库进行逆向工程。第三方代码和数据各有许可。完整包仅供本地核验。",
                        "No warranty. The license permits modification and redistribution, including reverse engineering to debug modified libraries. Third-party terms apply. Full build for local review only."), color = white)
                    Text(tr("对应源码和补丁见同版 source-local.zip 与 third-party-local.zip。重新链接及自行签名步骤见工程 docs/development/redistribution.md。",
                        "See the matching source-local.zip and third-party-local.zip for sources and patches. Relinking and signing instructions are in docs/development/redistribution.md."), color = white)
                    for (doc in listOf("NOTICE.md", "Siril-artwork.txt", "COPYING", "LICENSE.LGPL")) {
                        Key(when (doc) {
                            "Siril-artwork.txt" -> tr("Siril 图形与 ICC 色彩配置", "Siril artwork and ICC profiles")
                            "COPYING" -> "GPL v3"
                            "LICENSE.LGPL" -> "LGPL v2.1"
                            else -> tr("第三方声明", "Third-party notices")
                        }, Modifier.fillMaxWidth()) { group = "notices"; file = doc }
                    }
                    categories.forEach { (path, label) ->
                        Key(label, Modifier.fillMaxWidth()) { group = path }
                    }
                } else {
                    val content = items?.getOrNull()
                    val count = content?.let { if (name == null) (it.size + 9) / 10 else it.size } ?: 0
                    Line {
                        Key(tr("返回", "Back")) { back() }
                        if (count > 1) {
                            Key("‹", enabled = page > 0) { page-- }
                            Label("${page + 1} / $count", white, 14, Modifier.weight(1f))
                            Key("›", enabled = page + 1 < count) { page++ }
                        }
                    }
                    Text(name ?: categories.getValue(folder), color = accent)
                    when {
                        items == null -> Label("…", white)
                        content == null || count == 0 -> Label(tr("读取失败", "Read failed"), accent)
                        name == null -> content.drop(page * 10).take(10).forEach { path ->
                            val label = when {
                                "/usr/share/doc/" in path -> path.substringBefore('/')
                                path.endsWith("/copyright") -> path.substringBeforeLast('/')
                                else -> path.substringAfterLast('/')
                            }
                            Key(label, Modifier.fillMaxWidth()) { file = path; page = 0 }
                        }
                        else -> SelectionContainer {
                            Text(content.getOrNull(page).orEmpty(), fontSize = 14.sp, color = white)
                        }
                    }
                }
            }
        }
    }
}
