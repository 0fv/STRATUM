package sky.stratum

import java.io.*
import java.time.Instant
import java.util.zip.*

fun escapeXml(text:String)=text.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
    .replace("'","&apos;").replace("\"","&quot;")

// Files are generated in memory. Paths inside desktop XML are never opened.
enum class DeadlineExport { REQUIRE_CHOICE, KEEP_COUNT, KEEP_TIME }
fun Step.deadlineConflict()=planned()!=null && "stopAt" in recipe().values
fun schedulePack(rows:List<Step>,filters:Map<Int,String>,directory:String,defaults:Set<String>,
                 deadline:DeadlineExport=DeadlineExport.REQUIRE_CHOICE,isoByIndex:Map<Int,String> = emptyMap()):ByteArray {
    require(deadline!=DeadlineExport.REQUIRE_CHOICE || rows.none { it.deadlineConflict() }){"Ekos · stopAt / Count"}
    val folder=directory.trim().replace('\\','/').trimEnd('/')
    require((folder.startsWith("/") || Regex("^[A-Za-z]:/.*").matches(folder)) &&
        folder.length<=512 && folder.none { it.isISOControl() } && ".." !in folder.split('/')) { "Desktop path · /…/STRATUM" }
    require(rows.size in 1..500 && rows.none { it.pending }) { "Queue · 1–500" }
    val groups=rows.withIndex().groupBy { it.value.recipe()["series"].ifEmpty { "#"+it.index } }.values
    require(groups.size<=200) { "ESL · 200" }
    val xml=StringBuilder("<?xml version='1.0' encoding='UTF-8'?>\n<SchedulerList version='2.2'>\n<Profile>Default</Profile>\n")
    val bytes=ByteArrayOutputStream()
    ZipOutputStream(bytes).use { zip ->
        fun put(name:String,text:String) {
            val data=text.toByteArray()
            require(data.size<=2000000)
            zip.putNextEntry(ZipEntry(name))
            zip.write(data)
            zip.closeEntry()
        }
        for((i,group) in groups.withIndex()) {
            val jobs=group.map { it.value }.sortedBy { it.id }
            val row=jobs.first()
            require(jobs.all { it.priority==row.priority && it.target()==row.target() })
            val recipe=jobs.firstOrNull { it.recipe().light }?.recipe()?:row.recipe()
            val filename="Sequence-"+(i+1).toString().padStart(3,'0')+".esq"
            put(filename,sequenceXml(jobs,filters,folder,isoByIndex))
            fun iso(key:String)=Instant.ofEpochMilli(scheduleTime(recipe[key])).toString()
            with(xml) {
                appendLine("<Job><JobType lead='true'/><Name>"+escapeXml(row.name)+"</Name><Priority>"+row.priority+"</Priority>")
                appendLine("<Coordinates><J2000RA>"+row.ra/15+"</J2000RA><J2000DE>"+row.dec+"</J2000DE></Coordinates>")
                appendLine("<Sequence>"+escapeXml(folder+"/"+filename)+"</Sequence>")
                appendLine("<PositionAngle>"+(recipe.number("skyPA")?:-1000000.0)+"</PositionAngle>")
                append("<StartupCondition>")
                if("startAt" in recipe.values)append("<Condition value='"+iso("startAt")+"'>At</Condition>")
                else append("<Condition>ASAP</Condition>")
                appendLine("</StartupCondition><Constraints>")
                for((key,name) in mapOf("altFloor" to "MinimumAltitude","moonMin" to "MoonSeparation","moonMax" to "MoonMaxAltitude"))
                    recipe.number(key)?.let { appendLine("<Constraint value='$it'>$name</Constraint>") }
                if("sunMax" in recipe.values)appendLine("<Constraint>EnforceTwilight</Constraint>")
                if("maskRequired" in recipe.values)appendLine("<Constraint>EnforceArtificialHorizon</Constraint>")
                appendLine("</Constraints><CompletionCondition>")
                val n=recipe["cycles"].toIntOrNull()?:1
                appendLine(when {
                    "stopAt" in recipe.values && (n==0||deadline==DeadlineExport.KEEP_TIME) -> "<Condition value='"+iso("stopAt")+"'>At</Condition>"
                    n==0 -> "<Condition>Loop</Condition>"
                    n>1 -> "<Condition value='$n'>Repeat</Condition>"
                    else -> "<Condition>Sequence</Condition>"
                })
                appendLine("</CompletionCondition><Steps>")
                val names=recipe.values["pipeline"]?.split(',')?:defaults
                if(recipe.light)for(name in taskNames.values)if(name in names)appendLine("<Step>$name</Step>")
                appendLine("</Steps>")
                val extras=listOf("after","before","sunMax","cycles","stopAt").mapNotNull { key ->
                    recipe.values[key]?.let { "$key='"+escapeXml(it)+"'" }
                }
                val original=if(n==1 && "cycles" !in recipe.values && "stopAt" in recipe.values && deadline==DeadlineExport.KEEP_TIME)"cycles='1' " else ""
                appendLine("<Stratum "+original+extras.joinToString(" ")+"/></Job>")
            }
        }
        xml.appendLine("<StartupProcedure enabled='false'/><ShutdownProcedure enabled='false'/></SchedulerList>")
        put("STRATUM.esl",xml.toString())
    }
    return bytes.toByteArray()
}

fun unpackSchedule(input:InputStream):Map<String,ByteArray> {
    val files=linkedMapOf<String,ByteArray>()
    var free=16_000_000
    ZipInputStream(input.buffered()).use { zip ->
        while(true) {
            val e=zip.nextEntry?:break
            require(files.size<201 && !e.isDirectory && e.name.length in 1..255 && e.name.none { it=='/' || it=='\\' || it.isISOControl() })
            require(e.name !in files && e.name.substringAfterLast('.').lowercase() in setOf("esq","esl")) { e.name }
            val max=minOf(free,2000000)
            val data=zip.readNBytesCompat(max+1)
            require(data.size in 1..max) { "ZIP size" }
            free-=data.size
            files[e.name]=data
        }
    }
    return files
}

fun readPlan(files:Map<String,ByteArray>,target:Target,filters:Map<Int,String>,longitude:Double?=null,isoByIndex:Map<Int,String> = emptyMap(),references:Map<String,Target> = emptyMap()):List<Step> {
    require(files.size in 1..201)
    val esl=files.keys.filter { it.endsWith(".esl",true) }
    val entries=if(esl.isEmpty())files.keys.map { ScheduleEntry(target,it,emptyMap(),0) }
    else {
        val name=esl.single()
        readSchedule(files.getValue(name).inputStream(),longitude,references=references).also { list ->
            val needed=list.map { it.sequence }.toSet()
            require(files.keys-name==needed) { "ESQ · "+(needed-files.keys).joinToString().ifEmpty { (files.keys-name-needed).joinToString() } }
        }
    }
    return buildList {
        for(e in entries) {
            addAll(readSequence(files.getValue(e.sequence).inputStream(),e.target,filters,e.constraints,e.rank,isoByIndex))
            require(size<=500) { "ESQ · 500" }
        }
    }
}
