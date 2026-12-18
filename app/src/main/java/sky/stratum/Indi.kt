package sky.stratum

import java.io.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import java.net.*
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.InflaterInputStream
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

data class NumberSpec(val min: String = "", val max: String = "", val step: String = "") {
    fun accepts(raw: String): Boolean {
        val v = raw.trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: return false
        val low = min.toDoubleOrNull()
        val high = max.toDoubleOrNull()
        return (low == null || v >= low) && (high == null || v <= high)
    }
}

data class Prop(
    val device: String,
    val name: String,
    val kind: String,
    val state: String,
    val fields: Map<String, String>,
    val writable: Boolean,
    val rule: String = "",
    val rev: Long = System.nanoTime(),
    val labels: Map<String,String> = emptyMap(),
    val group: String = "",
    val label: String = "",
    val numbers: Map<String, NumberSpec> = emptyMap(),
    val writeOnly: Boolean = false,
) {
    val key
        get() = device + "/" + name

    val editable get() = writable && kind in setOf("Text", "Number", "Switch")

    fun matches(query: String): Boolean {
        val term = query.trim()
        return term.isEmpty() || name.contains(term, true) || label.contains(term, true) ||
            group.contains(term, true) || fields.keys.any { it.contains(term, true) } ||
            labels.values.any { it.contains(term, true) }
    }

    fun on(key: String) = fields[key] == "On"
}

private fun escape(s: String) =
    s.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("'", "&apos;")
        .replace("\"", "&quot;")

internal fun Indi.tryStop(device:String,name:String,key:String="ABORT"):Boolean {
    val p=props["$device/$name"]?:return false
    if(!live || !p.writable || p.kind!="Switch" || key !in p.fields)return false
    return runCatching { set(device,name,key to "On") }.isSuccess
}

fun vector(p: Prop, args: Map<String, String>): String {
    require(p.writable) { p.key + " / RO" }
    require(args.isNotEmpty() && args.keys.all { it in p.fields }) { p.key + " / " + args.keys.joinToString() }
    val values =
        if (p.kind == "Switch" && p.rule != "AnyOfMany" && "On" in args.values)
            p.fields.mapValues { args[it.key] ?: "Off" }
        else args
    val k = p.kind
    return "<new" +
        k +
        "Vector device='" +
        escape(p.device) +
        "' name='" +
        escape(p.name) +
        "'>" +
        values.entries.joinToString("") { (key, v) ->
            "<one" + k + " name='" + escape(key) + "'>" + escape(v) + "</one" + k + ">"
        } +
        "</new" +
        k +
        "Vector>\n"
}

// Decode SAX character chunks without keeping a second copy of an exposure.
private class ImageReceiver(val dir: File, val format: String, val expected: Long,
                   var preview: ((ByteArray) -> Unit)?) : Closeable {
    private val ext=format.rawSuffix()
    private val extractor=PreviewExtractor()
    private val raf = format == ".raf" || format == ".raf.z"
    private var header: RafHeader? = null
    private var written = 0L
    val start = System.nanoTime()
    var writeNs = 0L
    var decodeNs = 0L
    var fastBytes = 0L
    private val state = IntArray(4)
    val part = File.createTempFile("rx-", ".part", dir)
    val output = part.outputStream().buffered(65536)
    private val decoded = ByteArray(131072)
    private var used = 0
    private var digits = 0
    private var acc = 0
    private var pad = 0
    private var count = 0
    private companion object {
        val alphabet = IntArray(128) { -1 }.also { values ->
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".forEachIndexed { i,c ->
                values[c.code] = i
            }
        }
    }

    private fun flushBytes() {
        val t = System.nanoTime()
        output.write(decoded,0,used)
        written += used
        if (format == ".raf" && preview != null && written >= 108) {
            val h = header ?: run {
                output.flush()
                RafHeader.read(part).also { header = it }
            }
            if (written >= h.offset.toLong() + h.length) {
                output.flush()
                h.jpeg(part)?.let { preview?.invoke(it) }
                preview = null
            }
        }
        if (!raf && ext!=null && !format.endsWith(".z") && preview!=null &&
            extractor.accept(part,decoded,used,{output.flush()},{preview?.invoke(it)})) preview=null
        writeNs += System.nanoTime()-t
        used = 0
    }

    fun add(chars: CharArray, start: Int, length: Int) {
        val table = alphabet
        var i = start
        val end = start + length
        while (i < end) {
            if (digits == 0 && pad == 0 && i + 4 <= end) {
                val a = chars[i].code
                val b = chars[i+1].code
                val c = chars[i+2].code
                val d = chars[i+3].code
                if ((a or b or c or d) < 128) {
                    val v = (table[a] shl 18) or (table[b] shl 12) or (table[c] shl 6) or table[d]
                    if (v >= 0) {
                        if (used > decoded.size - 3) flushBytes()
                        decoded[used++] = (v ushr 16).toByte()
                        decoded[used++] = (v ushr 8).toByte()
                        decoded[used++] = v.toByte()
                        count += 3
                        if (used == decoded.size) flushBytes()
                        i += 4
                        continue
                    }
                }
            }
            val ch = chars[i++]
            if (ch == ' ' || ch == '\n' || ch == '\r' || ch == '\t') continue
            if (ch == '=') {
                require(digits >= 2 && ++pad <= 4 - digits) { "Base64 padding" }
                continue
            }
            require(pad == 0 && ch.code < 128 && table[ch.code] >= 0) { "Base64" }
            acc = (acc shl 6) or table[ch.code]
            digits++
            if (digits >= 2) {
                decoded[used++] = (acc ushr (8 - 2 * digits)).toByte()
                count++
                if (used == decoded.size) flushBytes()
            }
            if (digits == 4) digits = 0
        }
        require(count <= 536870912)
    }
    // Called only for image sockets, outside SAX. Handle a possible parser read-ahead
    // by continuing the Kotlin decoder state when entering the binary fast path.
    fun addBytes(input: ByteArray, pos: Int, len: Int): Int {
        if (used != 0) flushBytes()
        state[0] = digits
        state[1] = acc
        state[2] = pad
        val before = System.nanoTime()
        val consumed = Native.unpack(input, pos, len, decoded, state)
        decodeNs += System.nanoTime() - before
        require(consumed > 0) { "Invalid INDI Base64" }
        digits = state[0]
        acc = state[1]
        pad = state[2]
        used = state[3]
        count += used
        fastBytes += consumed
        require(count <= 536870912)
        if (used > 0) flushBytes()
        return consumed
    }

    fun finish(): File {
        require(digits != 1 && (pad == 0 || digits + pad == 4)) { "Base64 length" }
        flushBytes()
        output.close()
        val file = File(dir, part.nameWithoutExtension + if (ext!=null) "."+ext else if (format.endsWith(".fz",true)) ".fits.fz" else ".fits")
        if (format.endsWith(".z")) {
            try {
                InflaterInputStream(part.inputStream().buffered()).use { src ->
                    file.outputStream().buffered().use { dst ->
                        val b = ByteArray(65536)
                        var sum = 0
                        while (true) {
                            val n = src.read(b)
                            if (n < 0) break
                            sum += n
                            require(sum <= 536870912)
                            dst.write(b, 0, n)
                        }
                    }
                }
            } catch (e: Exception) {
                file.delete()
                throw e
            }
        } else check(part.renameTo(file))
        if (ext!=null && expected>0 && file.length()!=expected) { file.delete(); error("RAW size") }
        if (raf) try {
            val h = header ?: RafHeader.read(file)
            require(file.length() >= h.end && (expected <= 0 || file.length() == expected)) { "RAF size" }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
        return file
    }

    override fun close() {
        output.close()
        part.delete()
    }
}

// SAX receives every XML tag, including oneBLOB attributes. After startElement
// accepts a FITS or RAF payload, send its ASCII bytes straight to the streaming decoder.
// Never read the next tag as payload. A partial tag is completed on the next call.
private class ImageXml(private val source: InputStream, val active: () -> ImageReceiver?) : InputStream() {
    private val input = ByteArray(131072)
    private val one = ByteArray(1)
    private var pos = 0
    private var end = 0

    override fun close() = source.close()
    override fun read(): Int = if (read(one,0,1) < 0) -1 else one[0].toInt() and 255
    override fun read(dst: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (true) {
            if (pos >= end) {
                end = source.read(input)
                pos = 0
                if (end < 0) return -1
                if (end == 0) continue
            }
            val b = active()
            if (b != null && input[pos] != '<'.code.toByte() && !inTag) {
                pos += b.addBytes(input,pos,end-pos)
                continue
            }
            val start = pos
            val limit = minOf(end,pos+length)
            while (pos < limit) {
                val c = input[pos++].toInt()
                if (c == 60) inTag = true
                if (c == 62) {
                    inTag = false
                    break
                }
            }
            input.copyInto(dst,offset,start,pos)
            return pos-start
        }
    }
    private var inTag = false
}

class Indi(
    val dir: File,
    val changed: (Prop) -> Unit,
    val received: (String, String, File) -> Unit,
) : Closeable {
    var onPreview: ((ByteArray) -> Unit)? = null
    @Volatile var transfer = ""
    val props = ConcurrentHashMap<String, Prop>()
    private val socket = Socket()
    @Volatile var live = false
    @Volatile var lastSeen = System.nanoTime()

    fun probe(): Boolean {
        val p = props.values.firstOrNull { it.name == "CONNECTION" }
        if (p != null) {
            send("<getProperties version='1.7' device='" + escape(p.device) + "' name='CONNECTION'/>\n")
            return true
        }
        val any = props.values.firstOrNull() ?: return false
        send("<getProperties version='1.7' device='" + escape(any.device) + "' name='" + escape(any.name) + "'/>\n")
        return true
    }

    fun connect(host: String, port: Int) {
        socket.connect(InetSocketAddress(host, port), 8000)
        socket.keepAlive = true
        socket.tcpNoDelay = true
        live = true
        send("<getProperties version='1.7'/>\n")
    }

    // Subscribe by device and property on a separate socket. Keep control BLOB-free.
    fun connectImage(control: Indi, device: String, blob: String = "CCD1") {
        socket.connect(control.socket.remoteSocketAddress, 8000)
        socket.keepAlive = true
        socket.tcpNoDelay = true
        live = true
        require(blob=="CCD1" || blob=="CCD2")
        val selector = " device='" + escape(device) + "' name='$blob'"
        send("<getProperties version='1.7'$selector/>\n<enableBLOB$selector>Also</enableBLOB>\n")
    }

    @Synchronized
    private fun send(s: String) {
        check(live)
        socket.getOutputStream().write(s.toByteArray())
    }

    fun set(device: String, name: String, vararg args: Pair<String, String>) {
        send(vector(requireNotNull(props["$device/$name"]) { "$device / $name" }, args.toMap()))
    }

    // Install the waiter before writing. The SAX reader only signals this exact
    // vector on this connection. A Busy transition is not a completed command.
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Prop>>()

    suspend fun setAndAwait(p: Prop, timeout: Long, vararg args: Pair<String,String>): Prop {
        val done = CompletableDeferred<Prop>()
        check(pending.putIfAbsent(p.key, done) == null) { p.key + " pending" }
        try {
            check(props[p.key]?.state != "Busy") { p.key + " BUSY" }
            set(p.device, p.name, *args)
            val result = withTimeout(timeout) { done.await() }
            check(result.state != "Alert") { p.name + " ALERT" }
            return result
        } finally {
            pending.remove(p.key, done)
            done.cancel()
        }
    }

    fun blobs(device: String, enabled: Boolean = true) =
        send(
            "<enableBLOB device='" +
                escape(device) +
                "'>" +
                (if (enabled) "Also" else "Never") +
                "</enableBLOB>\n"
        )

    override fun close() {
        live = false
        pending.values.forEach { it.completeExceptionally(IOException("INDI closed")) }
        socket.close()
    }

    fun listen(images: Boolean = false) = parse(socket.getInputStream(), images)

    fun parse(input: InputStream, images: Boolean = false) {
        var blob: ImageReceiver? = null
        val stream = if (images) ImageXml(input) { blob } else input.buffered(65536)
        val wrapped = SequenceInputStream(ByteArrayInputStream("<indi>".toByteArray()), stream)
        val handler =
            object : DefaultHandler() {
                override fun resolveEntity(publicId:String?,systemId:String?):org.xml.sax.InputSource =
                    throw org.xml.sax.SAXException("External entities disabled")
                var d = ""
                var n = ""
                var state = ""
                var kind = ""
                var rule = ""
                var group = ""
                var label = ""
                var writeOnly = false
                val numbers = mutableMapOf<String, NumberSpec>()
                var write = false
                var key = ""
                val labels = mutableMapOf<String,String>()
                val fields = linkedMapOf<String, String>()
                val value = StringBuilder()

                override fun startElement(uri: String?, local: String?, q: String, a: Attributes) {
                    lastSeen = System.nanoTime()
                    fun at(k: String) = a.getValue(k) ?: ""
                    when {
                        q == "delProperty" -> {
                            val dev = at("device")
                            val name = at("name")
                            props.values
                                .filter { it.device == dev && (name.isEmpty() || it.name == name) }
                                .forEach {
                                    props.remove(it.key)
                                    pending[it.key]?.completeExceptionally(IOException(it.key + " deleted"))
                                    changed(it.copy(state = "Deleted"))
                                }
                        }
                        q.endsWith("Vector") -> {
                            d = at("device")
                            n = at("name")
                            kind = q.drop(3).removeSuffix("Vector")
                            state = at("state")
                            val old = props["$d/$n"]?.takeIf { q.startsWith("set") }
                            write = old?.writable ?: at("perm").contains("w")
                            writeOnly = old?.writeOnly ?: (at("perm") == "wo")
                            group = old?.group ?: at("group")
                            label = old?.label ?: at("label")
                            numbers.clear()
                            old?.let { numbers.putAll(it.numbers) }
                            rule = old?.rule ?: at("rule")
                            labels.clear()
                            old?.let { labels.putAll(it.labels) }
                            fields.clear()
                            old?.let { fields.putAll(it.fields) }
                        }
                        q.startsWith("one") || q.startsWith("def") -> {
                            key = at("name")
                            if (q.startsWith("def")) labels[key] = at("label")
                            if (q == "defNumber" || q == "oneNumber") {
                                val prior = numbers[key] ?: NumberSpec()
                                numbers[key] = NumberSpec(at("min").ifBlank { prior.min },
                                    at("max").ifBlank { prior.max }, at("step").ifBlank { prior.step })
                            }
                            value.clear()
                            if (
                                q == "oneBLOB" &&
                                    (at("format").lowercase().startsWith(".fit") || at("format").rawSuffix()!=null) &&
                                    at("size") != "0"
                            )
                                blob = ImageReceiver(dir, at("format").lowercase(), at("size").toLongOrNull() ?: -1, onPreview)
                            else if (q == "oneBLOB" && images && at("size") != "0")
                                error("Unsupported image · " + at("format"))
                        }
                    }
                }

                override fun characters(ch: CharArray, start: Int, length: Int) {
                    if (key.isEmpty()) return
                    if (kind == "BLOB") {
                        lastSeen = System.nanoTime()
                        blob?.add(ch, start, length)
                    } else {
                        require(value.length + length < 1048576)
                        value.append(ch, start, length)
                    }
                }

                override fun endElement(uri: String?, local: String?, q: String) {
                    if (q.endsWith("Vector")) {
                        val p = Prop(d, n, kind, state, fields.toMap(), write, rule, labels = labels.toMap(),
                            group = group, label = label, numbers = numbers.toMap(), writeOnly = writeOnly)
                        props[p.key] = p
                        if (p.state != "Busy" && q.startsWith("set")) pending[p.key]?.complete(p)
                        changed(p)
                    } else if (key.isNotEmpty()) {
                        fields[key] = value.toString().trim()
                        blob?.let {
                            val file = it.finish()
                            transfer = "${it.format} blobMs=${(System.nanoTime()-it.start)/1000000} streamWriteMs=${it.writeNs/1000000} unpackMs=${it.decodeNs/1000000} fastBytes=${it.fastBytes}"
                            received(d, key, file)
                            it.close()
                        }
                        blob = null
                        key = ""
                    }
                }
            }
        try {
            val factory=SAXParserFactory.newInstance()
            // Android and JVM SAX providers expose different feature sets.
            for((feature,value) in listOf(
                "http://apache.org/xml/features/disallow-doctype-decl" to true,
                "http://xml.org/sax/features/external-general-entities" to false,
                "http://xml.org/sax/features/external-parameter-entities" to false,
                "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false
            ))runCatching { factory.setFeature(feature,value) }
            val parser = factory.newSAXParser()
            parser.parse(wrapped, handler)
        } finally {
            blob?.close()
        }
    }
}
