package sky.stratum

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.provider.DocumentsContract.Document as Doc
import androidx.compose.runtime.*
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.DigestOutputStream
import java.security.MessageDigest

internal data class Photo(val name: String, val time: Long, val bytes: Long, val uri: Uri? = null)

internal fun photoName(name: String): Boolean {
    if (name.isBlank() || '/' in name || '\\' in name || '\u0000' in name) return false
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext in rawTypes || ext in setOf("fit", "fits") || name.endsWith(".fits.fz", true)
}

// Providers may signal a short write only on close. Verify the stored bytes before
// moving the original into the bounded working area used by the native decoders.
internal fun copyVerified(file: File, output: OutputStream, readBack: () -> InputStream) {
    val hash = MessageDigest.getInstance("SHA-256")
    DigestOutputStream(output, hash).use { out ->
        file.inputStream().use { check(it.copyTo(out, 131072) == file.length()) }
    }
    val expected = hash.digest()
    val buffer = ByteArray(131072)
    readBack().use { input ->
        var left = file.length()
        while (left > 0) {
            val n = input.read(buffer)
            check(n > 0 && n <= left)
            hash.update(buffer, 0, n)
            left -= n
        }
        check(input.read() == -1 && hash.digest().contentEquals(expected))
    }
}

internal class PhotoStorage(private val rig: Rig) {
    private val resolver = rig.app.contentResolver
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val work = File(rig.dir, ".working")
    var revision by mutableIntStateOf(0)
        private set
    val tree get() = rig.cfg["photoTree"].takeIf { it.isNotBlank() }?.let(Uri::parse)

    fun title(): String = tree?.let { Docs.getTreeDocumentId(it) } ?: rig.dir.absolutePath

    private fun parent(uri: Uri) = Docs.buildDocumentUriUsingTree(uri, Docs.getTreeDocumentId(uri))

    fun checkFolder(uri: Uri) {
        check(resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission && it.isWritePermission })
        resolver.query(parent(uri), arrayOf(Doc.COLUMN_FLAGS), null, null, null).use { row ->
            check(row != null && row.moveToFirst() && row.getInt(0) and Doc.FLAG_DIR_SUPPORTS_CREATE != 0)
        }
    }

    fun choose(uri: Uri?) {
        val old = tree
        if (uri != null) {
            resolver.takePersistableUriPermission(uri, flags)
            try {
                checkFolder(uri)
            } catch (e: Exception) {
                if (old != uri) runCatching { resolver.releasePersistableUriPermission(uri, flags) }
                throw e
            }
        }
        rig.cfg["photoTree"] = uri?.toString().orEmpty()
        if (old != null && old != uri) runCatching { resolver.releasePersistableUriPermission(old, flags) }
    }

    fun list(uri: Uri): List<Photo> {
        val folder = Docs.buildChildDocumentsUriUsingTree(uri, Docs.getTreeDocumentId(uri))
        val cols = arrayOf(Doc.COLUMN_DISPLAY_NAME, Doc.COLUMN_LAST_MODIFIED, Doc.COLUMN_SIZE,
            Doc.COLUMN_DOCUMENT_ID, Doc.COLUMN_MIME_TYPE)
        return requireNotNull(resolver.query(folder, cols, null, null, null)).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val name = rows.getString(0) ?: continue
                    if (photoName(name) && rows.getString(4) != Doc.MIME_TYPE_DIR)
                        add(Photo(name, rows.getLong(1), rows.getLong(2),
                            Docs.buildDocumentUriUsingTree(uri, rows.getString(3))))
                }
            }
        }
    }

    private fun workingFile(name: String): File {
        require(photoName(name))
        work.mkdirs()
        return File(Files.createTempDirectory(work.toPath(), "frame-").toFile(), name)
    }

    // The previous frame can still be in use by the plan's overlapping plate solve.
    fun trim() {
        val active = rig.selected?.parentFile
        work.listFiles()?.filter { it != active && it.name.startsWith("frame-") }
            ?.sortedByDescending { it.lastModified() }?.drop(1)?.forEach { it.deleteRecursively() }
    }

    fun open(photo: Photo): File {
        if (photo.uri == null) return File(rig.dir, photo.name)
        val file = workingFile(photo.name)
        try {
            requireNotNull(resolver.openInputStream(photo.uri)).use { input ->
                file.outputStream().use { input.copyTo(it, 131072) }
            }
            check(photo.bytes <= 0 || file.length() == photo.bytes)
            return file
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    var savedId=""
    fun save(file: File, folder: Uri): File {
        val uri = requireNotNull(Docs.createDocument(resolver, parent(folder), file.mime(), file.name))
        try {
            copyVerified(file, requireNotNull(resolver.openOutputStream(uri, "w"))) {
                requireNotNull(resolver.openInputStream(uri))
            }
        } catch (e: Exception) {
            runCatching { Docs.deleteDocument(resolver, uri) }
            throw e
        }
        savedId=uri.toString()
        revision++
        val cached = workingFile(file.name)
        return if (file.renameTo(cached)) cached else file
    }
}
