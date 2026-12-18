package sky.stratum

import java.time.*
import java.time.format.DateTimeFormatter
import kotlin.math.*

fun scheduleTime(text:String, zone:ZoneId=ZoneId.systemDefault()):Long {
    val normalized=text.trim().replace(' ','T')
    val ms=try { OffsetDateTime.parse(normalized).toInstant().toEpochMilli() }
    catch(_:DateTimeException) {
        val local=LocalDateTime.parse(normalized)
        require(zone.rules.getValidOffsets(local).size==1) { "UTC offset ?" }
        local.atZone(zone).toInstant().toEpochMilli()
    }
    require(ms in 0..32503680000000L)
    return ms
}

fun culminationTime(target:Target,longitude:Double,offset:Int,now:Long):Long {
    require(longitude in -180.0..180.0 && offset in -1440..1440)
    val transit=(-target.date(now).ha(longitude,now)).mod(360.0)
    return now+(transit/360*86164091).roundToLong()+60000L*offset
}

// done is cumulative. total remains the per-pass ESQ count so a restart
// can reconstruct the next filter from the rows without a separate cursor.
fun Step.planned():Int? {
    val n=recipe()["cycles"].toIntOrNull()?:1
    return if(n==0)null else Math.multiplyExact(n,total)
}
fun Step.expired(now:Long)=recipe().values["stopAt"]?.let { now+ceil(seconds*1000).toLong()>scheduleTime(it) }==true
fun Step.remaining(now:Long=System.currentTimeMillis())=pending || (!expired(now) && done<(planned()?:Int.MAX_VALUE))
fun Step.timedOut(now:Long)=!pending && expired(now) && done<(planned()?:Int.MAX_VALUE)
fun Step.passEnd()=Math.multiplyExact(done/total+1,total)
fun Step.progress()="$done / "+(planned()?.toString()?:"∞")

fun List<Step>.nextJobs(now:Long):List<Step> {
    val jobs=filter { it.remaining(now) }
    val groups=jobs.groupBy { it.recipe()["series"] }
    val first=groups.filterKeys { it.isNotEmpty() }.values.mapNotNull { group ->
        group.minWithOrNull(compareBy<Step> { it.done/it.total }.thenBy { it.id })
    }.toSet()
    return jobs.filter { it.recipe()["series"].isEmpty() || it in first }
}

val taskNames=linkedMapOf("goto" to "Track","autoFocus" to "Focus","align" to "Align","autoGuide" to "Guide")
fun Recipe.requested(key:String):Boolean=values["pipeline"]?.split(',')?.contains(taskNames.getValue(key))?:true
fun Step.enabled(c:Settings,key:String)=recipe().let { it.light && c.yes(key) && it.requested(key) }
fun Step.eligible(c:Settings,now:Long)=blocked(c,enabled(c,"goto"),now)
fun displayScheduleTime(v:String)=Instant.ofEpochMilli(scheduleTime(v)).atZone(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss"))

fun Rig.changePriority(s:Step,delta:Int) {
    val group=s.recipe()["series"]
    val rows=if(group.isEmpty())listOf(s) else steps.filter { it.recipe()["series"]==group }
    queue { editAll(rows.map { it.copy(priority=(s.priority+delta).coerceIn(0,99)) }) }
}
