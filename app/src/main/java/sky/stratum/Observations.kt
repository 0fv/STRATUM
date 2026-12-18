package sky.stratum

import java.io.InputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import kotlin.math.*

enum class EventKind { RISE, TRANSIT, SET }
data class SkyEvent(val kind: EventKind, val ms: Long)
data class DailyEvents(val events: List<SkyEvent>, val alwaysUp: Boolean, val alwaysDown: Boolean)

// Geometric horizon. Use the same fixed equinox and sidereal clock as the plotted track.
// Walk the full local noon-to-noon interval, including 23/25-hour nights.
fun NightSky.eventsFor(target: Target): DailyEvents {
    val t = target.date(midnight)
    val start = ticks.first().ms
    val end = ticks.last().ms
    val initial = t.ha(site.lon, start)
    val baseline = sin(site.lat * rad) * sin(t.dec * rad)
    val amplitude = cos(site.lat * rad) * cos(t.dec * rad)
    val events = mutableListOf<SkyEvent>()
    fun crossings(kind: EventKind, angle: Double) {
        var arc = (angle - initial).mod(360.0)
        while (true) {
            val ms = start + (arc * 86400000 / 360.98564736629).roundToLong()
            if (ms >= end) break
            events.add(SkyEvent(kind, ms))
            arc += 360
        }
    }
    if (abs(t.dec) < 90) crossings(EventKind.TRANSIT, 0.0)
    if (amplitude > abs(baseline) + 1e-12) {
        val hour = acos(-baseline / amplitude) / rad
        crossings(EventKind.RISE, -hour)
        crossings(EventKind.SET, hour)
    }
    return DailyEvents(events.sortedBy { it.ms }, baseline - amplitude > 1e-12, baseline + amplitude < -1e-12)
}

data class Observation(val notes: String = "", val seen: Boolean = false)
data class ListPreview(val matched: Map<String, Observation>, val skipped: List<String>)

private const val MAX_BYTES = 2_000_000
const val NOTE_LIMIT = 2000
private fun String.catalogKey() = trim().replace(" ", "").uppercase()

fun readObservations(source: InputStream, catalog: List<Target>): ListPreview {
    val data = source.readNBytesCompat(MAX_BYTES + 1)
    require(data.size <= MAX_BYTES)
    val raw = data.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF").trim()
    require('\u0000' !in raw && !raw.contains("<!DOCTYPE", true) && !raw.contains("<!ENTITY", true))
    val names = catalog.groupBy { it.name.catalogKey() }
    val matched = linkedMapOf<String, Observation>()
    val skipped = mutableListOf<String>()
    fun accept(name: String, entry: Observation) {
        require(matched.size + skipped.size < 20000 && name.length <= 256 && entry.notes.length <= NOTE_LIMIT)
        val id = names[name.catalogKey()]?.singleOrNull()?.name
        if (id == null || id in matched) skipped.add(name.ifBlank { "?" })
        else matched[id] = entry
    }
    if (!raw.startsWith('<')) {
        raw.lineSequence().filter { it.isNotBlank() }.forEach { accept(it.trim(), Observation()) }
    } else {
        // KStars writes CDATA in both name and notes. Only read direct children of a target.
        val handler = object : DefaultHandler() {
            val path = mutableListOf<String>()
            val text = StringBuilder()
            var name = ""
            var notes = ""
            var seen = false
            override fun resolveEntity(publicId: String?, systemId: String?): InputSource = error("External entity")
            override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
                require(path.size < 32)
                path.add(localName)
                if (path.size == 1) require(localName == "observations")
                if (path.size == 3) {
                    name = ""
                    notes = ""
                    seen = false
                }
                text.clear()
            }
            override fun characters(ch: CharArray, start: Int, length: Int) { text.append(ch, start, length) }
            override fun endElement(uri: String, localName: String, qName: String) {
                if (path.size in 3..4 && path[1] == "targets" && path[2] == "target") {
                    if (path.size == 3) accept(name, Observation(notes, seen))
                    else when (localName) {
                        "name" -> name = text.toString().trim()
                        "notes" -> notes = text.toString()
                        "stratumSeen" -> seen = text.toString() == "1"
                    }
                }
                path.removeAt(path.lastIndex)
            }
        }
        SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
            .parse(InputSource(raw.reader()), handler)
    }
    require(matched.isNotEmpty() || skipped.isNotEmpty())
    return ListPreview(matched, skipped)
}

fun observationXml(day: LocalDate, entries: Map<String, Observation>, includeNotes: Boolean): ByteArray {
    require(entries.isNotEmpty())
    val xml = buildString {
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine("""<oal:observations xmlns:oal="http://observation.sourceforge.net/openastronomylog" version="2.0">""")
        // Unknown location makes KStars use its current site. Never guess the desktop site name.
        append("<geodate><name>STRATUM</name><province/><country/><date>")
        append(day.format(DateTimeFormatter.ofPattern("ddMMyyyy", java.util.Locale.ROOT)))
        appendLine("</date></geodate><targets>")
        for ((name, entry) in entries) {
            append("<target id=\"").append(escapeXml(name.replace(" ", ""))).append("\"><name>")
            append(escapeXml(name)).append("</name>")
            if (includeNotes && entry.notes.isNotBlank()) {
                require(entry.notes.none { it < ' ' && it !in "\t\r\n" })
                append("<notes>").append(escapeXml(entry.notes)).append("</notes>")
            }
            if (entry.seen) append("<stratumSeen>1</stratumSeen>")
            appendLine("</target>")
            require(length <= MAX_BYTES)
        }
        appendLine("</targets></oal:observations>")
    }
    return xml.toByteArray().also { require(it.size <= MAX_BYTES) }
}

// Cycle through the catalog in its existing order, skipping the current object and finished entries.
fun nextUnseen(catalog: List<Target>, entries: Map<String, Observation>, current: String): Target? {
    val start = catalog.indexOfFirst { it.name == current }
    for (offset in 1..catalog.size) {
        val t = catalog[(start + offset) % catalog.size]
        if (t.name != current && entries[t.name]?.seen == false) return t
    }
    return null
}
