package sky.stratum

import android.graphics.BitmapFactory
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

internal data class RafHeader(val offset: Int, val length: Int, val end: Long) {
    fun jpeg(file: File): ByteArray? {
        if (offset !in 108..1048576 || length !in 4..12582912) return null
        return RandomAccessFile(file, "r").use {
            it.seek(offset.toLong())
            ByteArray(length).also { bytes -> it.readFully(bytes) }
        }
    }

    companion object {
        fun read(file: File): RafHeader {
            val b = ByteArray(108)
            file.inputStream().use { java.io.DataInputStream(it).readFully(b) }
            require(String(b,0,16,Charsets.US_ASCII) == "FUJIFILMCCD-RAW " &&
                b[28].toInt() != 0) { "RAF header" }
            val buf = ByteBuffer.wrap(b)
            val start = buf.getInt(100)
            val size = buf.getInt(104)
            require(start >= 108 && size > 0 && start.toLong()+size <= 536870912) { "RAF mosaic" }
            return RafHeader(buf.getInt(84), buf.getInt(88), start.toLong()+size)
        }
    }
}

internal fun quickBitmap(bytes: ByteArray): android.graphics.Bitmap? {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
    val side = maxOf(opts.outWidth,opts.outHeight)
    if (opts.outMimeType != "image/jpeg" || side !in 1..8192) return null
    opts.inJustDecodeBounds = false
    while (side / opts.inSampleSize.coerceAtLeast(1) > 1600)
        opts.inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
    return BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
}

internal fun Prop.isRawFormat(key:String):Boolean {
    val label = labels[key]?.takeIf { it.isNotBlank() } ?: key.removePrefix("FORMAT_")
    return Regex("""(?i)\b(RAW(?:[ _-]*[0-9]+)?|RAF)\b""").containsMatchIn(label) &&
        !Regex("""(?i)\+|JPE?G|HEIF|FINE|NORMAL""").containsMatchIn(label)
}
internal fun Prop.rawOnly():String? = fields.keys.filter(::isRawFormat).let { choices ->
    choices.find { on(it) } ?: choices.firstOrNull()
}
