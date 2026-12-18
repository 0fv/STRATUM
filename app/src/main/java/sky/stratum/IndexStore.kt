package sky.stratum

import androidx.compose.runtime.*
import java.io.*
import java.net.*
import java.security.MessageDigest
import kotlin.math.*
import kotlinx.coroutines.*

data class IndexFile(val name: String, val size: Long, val checksum: String) {
    val band
        get() = name.substring(6, 10).toInt()

    val url
        get() = "https://data.astrometry.net/" + (band / 100 * 100) + "/" + name
}

data class IndexBand(val id: Int, val parts: List<IndexFile>) {
    val bytes = parts.sumOf { it.size }
    private val scales =
        doubleArrayOf(
            2.0,
            2.8,
            4.0,
            5.6,
            8.0,
            11.0,
            16.0,
            22.0,
            30.0,
            42.0,
            60.0,
            85.0,
            120.0,
            170.0,
            240.0,
            340.0,
            480.0,
            680.0,
            1000.0,
            1400.0,
            2000.0,
        )
    val lo = scales[id % 100]
    val hi = scales[id % 100 + 1]

    // The scale is the diameter of a quad, not the full camera field.
    fun priority(widthMinutes: Double) = abs(ln(sqrt(lo * hi) / (widthMinutes * .45)))
}

fun loadBands(input: InputStream): List<IndexBand> =
    input.bufferedReader().useLines { lines ->
        lines
            .map { line ->
                val (file, bytes, md5) = line.split('\t')
                require(file.matches(Regex("index-[0-9]{4}(-[0-9]{2})?\\.fits")))
                IndexFile(file, bytes.toLong(), md5)
            }
            .groupBy { it.band }
            .map { IndexBand(it.key, it.value) }
    }

fun Long.disk() = if (this >= 1000000000) (this / 1e9).f(2) + " GB" else (this / 1e6).f(1) + " MB"

fun verified(file: File, spec: IndexFile): Boolean {
    if (file.length() != spec.size) return false
    val md = MessageDigest.getInstance("MD5")
    file.inputStream().use { src ->
        val buf = ByteArray(256 * 1024)
        while (true) {
            val n = src.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
    }
    return md.digest().joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') } ==
        spec.checksum
}

suspend fun receiveIndex(
    dir: File,
    spec: IndexFile,
    progress: (Long) -> Unit,
    open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    val temp = File(dir, spec.name + ".part")
    val dest = File(dir, spec.name)
    if (dest.length() == spec.size) return
    if (temp.length() > spec.size) check(temp.delete())
    var start = temp.length()
    if (start < spec.size) {
        val conn = open(URL(spec.url))
        try {
            conn.connectTimeout = 15000
            conn.readTimeout = 25000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Accept-Encoding", "identity")
            if (start > 0) conn.setRequestProperty("Range", "bytes=$start-")
            when (val code = conn.responseCode) {
                206 ->
                    check(
                        conn.getHeaderField("Content-Range") ==
                            "bytes $start-${spec.size-1}/${spec.size}"
                    ) {
                        "Content-Range"
                    }
                200 -> start = 0
                else -> error("HTTP $code")
            }
            conn.inputStream.use { src ->
                FileOutputStream(temp, start > 0).use { dst ->
                    val buf = ByteArray(128 * 1024)
                    var total = start
                    var last = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = src.read(buf)
                        if (count < 0) break
                        total += count
                        check(total <= spec.size) { "FITS size" }
                        dst.write(buf, 0, count)
                        if (System.nanoTime() - last > 200000000L) {
                            last = System.nanoTime()
                            progress(total)
                        }
                    }
                    dst.fd.sync()
                    check(total == spec.size) { "EOF" }
                }
            }
        } finally {
            conn.disconnect()
        }
    }
    currentCoroutineContext().ensureActive()
    if (!verified(temp, spec)) {
        temp.delete()
        error("MD5 · " + spec.name)
    }
    check(temp.renameTo(dest)) { "FITS rename" }
    progress(spec.size)
}

class IndexStore(private val rig: Rig) {
    val dir = File(rig.app.noBackupFilesDir, "astrometry").apply { mkdirs() }
    val bands = loadBands(rig.app.assets.open("indexes.tsv"))
    var saved by mutableStateOf<Map<Int, Long>>(emptyMap())
    var ready by mutableStateOf(setOf<Int>())
    var free by mutableLongStateOf(0L)
    var active by mutableIntStateOf(0)
    var received by mutableLongStateOf(0L)
    var message by mutableStateOf("")
    private var download: Job? = null

    init {
        rig.scope.launch { scan() }
    }

    private fun scan() {
        val complete = mutableSetOf<Int>()
        saved =
            bands.associate { b ->
                val stored =
                    b.parts.sumOf { p -> if (File(dir, p.name).length() == p.size) p.size else 0L }
                if (stored == b.bytes) complete.add(b.id)
                b.id to
                    (stored + b.parts.sumOf { File(dir, it.name + ".part").length() }).coerceAtMost(
                        b.bytes
                    )
            }
        ready = complete
        free = dir.usableSpace
    }

    fun pause() {
        download?.cancel()
    }

    fun delete(b: IndexBand) {
        if (active != 0 || rig.busy) return
        active = -1
        rig.scope.launch {
            try {
                b.parts.forEach { p ->
                    listOf(p.name, p.name + ".part").forEach {
                        val f = File(dir, it)
                        if (f.exists()) check(f.delete())
                    }
                }
                message = rig.tr("已删除 ", "Removed ") + b.id
            } catch (e: Exception) {
                message = rig.tr("删除失败", "Remove failed")
            } finally {
                scan()
                active = 0
            }
        }
    }

    fun importFiles(uris: List<android.net.Uri>) {
        if (active != 0 || rig.busy) return
        active = -1
        rig.scope.launch {
            try {
                val resolver = rig.app.contentResolver
                for ((i, uri) in uris.withIndex()) {
                    val name =
                        resolver
                            .query(
                                uri,
                                arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                                null,
                                null,
                                null,
                            )
                            ?.use { if (it.moveToFirst()) it.getString(0) else null }
                    val entry =
                        bands.flatMap { it.parts }.firstOrNull { it.name == name }
                            ?: error(rig.tr("不支持的索引", "Unsupported index"))
                    message = rig.tr("导入中 ", "Importing ") + " ${i+1}/${uris.size}"
                    val tmp = File(dir, entry.name + ".import")
                    try {
                        check(dir.usableSpace > entry.size + 160000000) { "Storage" }
                        requireNotNull(resolver.openInputStream(uri)).use { src ->
                            tmp.outputStream().use { dst ->
                                val buf = ByteArray(131072)
                                var size = 0L
                                while (true) {
                                    val n = src.read(buf)
                                    if (n < 0) break
                                    size += n
                                    require(size <= entry.size) { "FITS size" }
                                    dst.write(buf, 0, n)
                                }
                            }
                        }
                        check(verified(tmp, entry)) { "MD5 " + entry.name }
                        check(tmp.renameTo(File(dir, entry.name)))
                        File(dir, entry.name + ".part").delete()
                    } finally {
                        tmp.delete()
                    }
                }
                message = rig.tr("导入完成，整组齐全后可用", "Imported. Complete bands are ready.")
            } catch (e: Exception) {
                message = rig.tr("导入失败 ", "Import failed ") + e.message
            } finally {
                scan()
                active = 0
            }
        }
    }

    fun fetch(b: IndexBand) {
        if (active != 0 || rig.busy) return
        active = b.id
        received = saved[b.id] ?: 0L
        message = ""
        download =
            rig.scope.launch {
                try {
                    require(dir.usableSpace > b.bytes - received + 160000000L) {
                        rig.tr("可用空间不足", "Not enough space")
                    }
                    var finished = 0L
                    for ((i, p) in b.parts.withIndex()) {
                        ensureActive()
                        message = "${b.id}   ·   ${i+1} / ${b.parts.size}"
                        receiveIndex(dir, p, { received = finished + it })
                        finished += p.size
                    }
                    message = rig.tr("已校验，可离线使用 ", "Verified for offline use ") + b.id
                } catch (e: CancellationException) {
                    message = rig.tr("下载已暂停", "Download paused")
                } catch (e: Exception) {
                    message =
                        rig.tr("下载失败，可重试 ", "Retry download ") +
                            (e.message ?: e.javaClass.simpleName)
                } finally {
                    scan()
                    active = 0
                }
            }
    }
}
