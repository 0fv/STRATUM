package sky.stratum

import java.io.File
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

// Sequential, bounded files. Keep disk I/O off the reader and UI threads.
class Journal(private val dir:File,scope:CoroutineScope) {
    private val messages=Channel<String>(512)
    private val file get()=File(dir,"night.tsv")
    private val previous get()=File(dir,"night-1.tsv")
    init {
        scope.launch(Dispatchers.IO) {
            for(line in messages) runCatching {
                if(file.length()>4_000_000) file.renameTo(previous)
                file.appendText(line+"\n")
            }
        }
    }
    fun record(message:String) {
        messages.trySend(Instant.now().toString()+"\t"+message.replace(Regex("[\r\n\t]")," ").take(1000))
    }
    fun content() = listOf(previous,file).filter { it.isFile }.joinToString("") { it.readText() }
    fun recent(): List<String> {
        val clock=DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
        return content().lineSequence().filter { '\t' in it }.toList().takeLast(500).asReversed().map {
            runCatching { clock.format(Instant.parse(it.substringBefore('\t')))+"  "+it.substringAfter('\t') }.getOrDefault(it)
        }
    }
}

data class FrameStat(val time:String,val target:String,val kind:String,val slot:Int,val seconds:Double,
                     val hfr:Double?,val stars:Int?,val flagged:Boolean,val rms:Double?=null,val sky:Double?=null,val noise:Double?=null,val name:String="",val accepted:Boolean?=null)
private val frameText=Regex("""FRAME  (.*?)  (LIGHT|DARK|BIAS|FLAT|DARKFLAT)  F(\d+)  ([0-9.]+)s  HFR ([0-9.]+|—)  ★ (\d+|—)  """)
fun frameStats(lines:List<String>):List<FrameStat> = lines.mapNotNull { line ->
    val match=frameText.find(line)?:return@mapNotNull null
    val (target,kind,slot,seconds,hfr,stars)=match.destructured
    val extra=line.substring(match.range.last+1).split("  ·  ")
    fun metric(key:String)=extra.firstOrNull {it.startsWith(key+" ")}?.substringAfter(" ")?.toDoubleOrNull()?.takeIf {it.isFinite()}
    FrameStat(line.take(14),target,kind,slot.toIntOrNull()?:return@mapNotNull null,
        seconds.toDoubleOrNull()?:return@mapNotNull null,hfr.toDoubleOrNull(),stars.toIntOrNull(),
        line.substringBefore("FRAME  ").contains("!"),metric("RMS"),metric("BG"),metric("SIG"),extra.first(),when { "OK" in extra->true;"REVIEW" in extra->false;else->null })
}
