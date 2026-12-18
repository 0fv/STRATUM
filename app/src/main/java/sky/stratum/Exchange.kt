package sky.stratum

import java.io.InputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

private fun Element.all(tag:String):List<Element> = buildList {
    for(i in 0 until childNodes.length) {
        val e=childNodes.item(i) as? Element ?: continue
        if(e.tagName==tag)add(e)
    }
}
private fun Element.child(tag:String)=all(tag).firstOrNull()
private fun Element.value(tag:String)=child(tag)?.textContent?.trim().orEmpty()

private fun xml(source:InputStream):Element {
    val data=source.readNBytesCompat(2_000_001)
    require(data.size<=2_000_000)
    val raw=data.toString(Charsets.UTF_8)
    require('\u0000' !in raw && !raw.contains("<!",true)) { "Only plain UTF-8 Ekos XML" }
    val parser=DocumentBuilderFactory.newInstance().also { it.isExpandEntityReferences=false }.newDocumentBuilder()
    return parser.parse(org.xml.sax.InputSource(raw.reader())).documentElement
}
fun InputStream.readNBytesCompat(limit:Int):ByteArray {
    val buf=ByteArray(limit)
    var n=0
    while(n<limit) {
        val length=read(buf,n,limit-n)
        if(length<0)break
        check(length>0)
        n+=length
    }
    return buf.copyOf(n)
}

data class ScheduleEntry(val target:Target,val sequence:String,val constraints:Map<String,String>,val rank:Int)
fun readSchedule(source:InputStream,longitude:Double?=null,now:Long=System.currentTimeMillis(),references:Map<String,Target> = emptyMap()):List<ScheduleEntry> {
    val root=xml(source)
    require(root.tagName=="SchedulerList")
    return root.all("Job").also { require(it.size in 1..200) }.map { job ->
        require(job.child("JobType")?.getAttribute("lead")!="false") { "Parallel optical trains" }
        val reference=job.value("FITS").replace('\\','/').substringAfterLast('/')
        val name=job.value("Name").also { require(it.isNotBlank() && it.length<=100) }
        val solved=if(reference.isEmpty())null else requireNotNull(references[reference]){"FITS · $reference · J2000 TAN"}
        val c=job.child("Coordinates")
        val ra=solved?.ra?:requireNotNull(c){name+" · J2000"}.value("J2000RA").toDouble()*15
        val dec=solved?.dec?:requireNotNull(c){name+" · J2000"}.value("J2000DE").toDouble()
        require(ra in 0.0..360.0 && dec in -90.0..90.0)
        val rules=mutableMapOf<String,String>()
        for(p in job.child("Constraints")?.all("Constraint").orEmpty()) {
            when(val type=p.textContent.trim()) {
                "MinimumAltitude" -> rules["altFloor"]=p.getAttribute("value")
                "MoonSeparation","MinimumMoonSeparation" -> rules["moonMin"]=p.getAttribute("value")
                "MoonMaxAltitude" -> rules["moonMax"]=p.getAttribute("value")
                "EnforceArtificialHorizon" -> rules["maskRequired"]="1"
                "EnforceTwilight" -> rules["sunMax"]="-18"
                else -> error("Constraint · "+type)
            }
        }
        fun condition(key:String):Element? {
            val elements=job.child(key)?.all("Condition").orEmpty()
            require(elements.size<=1)
            return elements.firstOrNull()
        }
        condition("StartupCondition")?.let {
            val value=it.getAttribute("value")
            when(it.textContent.trim()) {
                "ASAP" -> Unit
                "At" -> rules["startAt"]=java.time.Instant.ofEpochMilli(scheduleTime(value)).toString()
                "Culmination" -> rules["startAt"]=java.time.Instant.ofEpochMilli(
                    culminationTime(Target(name,ra,dec),requireNotNull(longitude) { "Longitude" },value.toInt(),now)).toString()
                else -> error("StartupCondition")
            }
        }
        condition("CompletionCondition")?.let {
            val value=it.getAttribute("value")
            when(it.textContent.trim()) {
                "Sequence" -> Unit
                "Repeat" -> rules["cycles"]=value.toInt().also { n -> require(n in 1..9999) }.toString()
                "Loop" -> rules["cycles"]="0"
                "At" -> {
                    rules["cycles"]="0"
                    rules["stopAt"]=java.time.Instant.ofEpochMilli(scheduleTime(value)).toString()
                }
                else -> error("CompletionCondition")
            }
        }
        job.child("Steps")?.let { list ->
            val names=list.all("Step").map { it.textContent.trim() }
            require(names.all { it in taskNames.values }) { "Steps" }
            rules["pipeline"]=names.distinct().joinToString(",").ifEmpty { "None" }
        }
        job.value("PositionAngle").toDoubleOrNull()?.let {
            if(it != -1000000.0)rules["skyPA"]=it.toString()
        }
        job.child("Stratum")?.let { ext ->
            for(k in listOf("after","before","sunMax","cycles","stopAt"))if(ext.hasAttribute(k))rules[k]=ext.getAttribute(k)
        }
        rules["series"]=java.util.UUID.randomUUID().toString()
        Recipe(rules)
        val seq=job.value("Sequence").replace('\\','/').substringAfterLast('/')
        require(seq.endsWith(".esq",true))
        ScheduleEntry(Target(name,ra,dec),seq,rules,(job.value("Priority").toIntOrNull()?:0).coerceIn(0,99))
    }
}

internal val ekosHfrFields=listOf("HFRDeviation","HFRCheckAlgorithm","HFRCheckThreshold","HFRCheckFrames")
internal val ekosLimitFields=listOf("GuideDeviation","GuideStartDeviation","RefocusEveryN",
    "RefocusOnTemperatureDelta","RefocusOnMeridianFlip")+ekosHfrFields

private fun Element.sequenceLimits()=buildMap<String,String>{
    for(key in ekosLimitFields-ekosHfrFields.toSet()){
        val node=child(key)?:continue
        if(node.getAttribute("enabled")=="true")put(key,if(key=="RefocusOnMeridianFlip")"1" else value(key))
    }
    child("HFRCheck")?.takeIf{it.getAttribute("enabled")=="true"}?.let { h->
        val defaults=listOf("0","0","10","1")
        ekosHfrFields.forEachIndexed { i,key->put(key,h.value(key).ifBlank{defaults[i]}) }
    }
}

internal fun Recipe.limitsXml()=buildString {
    for(key in ekosLimitFields-ekosHfrFields.toSet())values[key]?.let {
        appendLine(if(key=="RefocusOnMeridianFlip")"<$key enabled='true'/>" else "<$key enabled='true'>$it</$key>")
    }
    if("HFRCheckAlgorithm" in values){
        appendLine("<HFRCheck enabled='true'>")
        for(key in ekosHfrFields)appendLine("<$key>${values.getValue(key)}</$key>")
        appendLine("</HFRCheck>")
    }
}

fun readSequence(source:InputStream,target:Target,filters:Map<Int,String>,
                 constraints:Map<String,String> = emptyMap(),rank:Int=0,isoByIndex:Map<Int,String> = emptyMap()):List<Step> {
    val root=xml(source)
    require(root.tagName=="SequenceQueue") { "ESQ" }
    val limits=root.sequenceLimits()
    return root.all("Job").also { require(it.size in 1..500) }.map { job ->
        val kind=job.value("Type").uppercase()
        val settings=mutableMapOf("frameType" to kind)
        job.value("Format").takeIf{it.isNotBlank()}?.let{settings["sensorFormat"]=it}
        settings.putAll(constraints.filterKeys { kind=="LIGHT" || it in setOf("series","startAt","stopAt","cycles","pipeline","after","before") })
        if(kind=="LIGHT") {
            job.value("Rotation").takeIf { it.isNotEmpty() }?.let { settings["skyPA"]=it }
            settings.putAll(limits)
            // Ekos uses -1 for disabled and 0 for inherit. Older STRATUM exports wrote Android's 0.
            val legacy=job.child("Stratum")?.hasAttribute("inheritBin")==true && !root.hasAttribute("stratumDither")
            job.value("GuideDitherPerJob").takeIf { it.isNotEmpty() }?.toInt()?.let { n->
                require(n in -1..9999){"GuideDitherPerJob"}
                if(n!=0 || legacy)settings["ditherN"]=n.coerceAtLeast(0).toString()
            }
        }
        val ext=job.child("Stratum")
        if(ext?.getAttribute("inheritEncoding")!="1")when(val enc=job.value("Encoding").uppercase()) {
            "FITS"->settings["encoding"]="FITS"
            "NATIVE","RAW"->settings["encoding"]="RAW"
            ""->Unit
            else->error("Encoding · $enc")
        }
        val upload=job.value("UploadMode")
        if(upload.isNotBlank()&&ext?.getAttribute("inheritUpload")!="1")
            settings["transfer"]=requireNotNull(listOf("CLIENT","LOCAL","BOTH").getOrNull(upload.toInt())){"UploadMode · $upload"}
        val idx=job.value("ISOIndex").ifBlank {"-1"}.toInt()
        if(idx!=-1){
            val mapped=isoByIndex[idx]
            val saved=ext?.getAttribute("iso").orEmpty()
            require(mapped!=null || saved.isNotBlank()){"ISOIndex $idx · 请连接原相机并确认 ISO 列表 / connect original camera"}
            require(mapped==null || saved.isBlank() || saved==mapped){"ISOIndex $idx ≠ ISO $saved"}
            settings["iso"]=mapped?:saved
        }
        val b=job.child("Binning")
        if(b!=null) {
            require(b.value("X")==b.value("Y")) { "BIN X ≠ Y" }
            settings["bin"]=b.value("X")
        }
        job.child("Frame")?.let {
            if(it.value("W")!="0" || it.value("H")!="0")
                settings["roi"]=listOf("X","Y","W","H").joinToString(",") { k -> it.value(k) }
        }
        if(job.child("Temperature")?.getAttribute("force")=="true")settings["temp"]=job.value("Temperature")
        if(job.value("Delay").isNotEmpty())settings["gap"]=job.value("Delay")
        job.child("Stratum")?.let { ext ->
            for(k in listOf("gap","focusPos","angle","iso"))if(ext.hasAttribute(k))settings[k]=ext.getAttribute(k)
            if(ext.getAttribute("inheritGap")=="1")settings.remove("gap")
            if(ext.getAttribute("inheritBin")=="1")settings.remove("bin")
        }
        val name=job.value("Filter")
        val slot=if(name.isEmpty())0 else filters.filterValues { it.equals(name,true) }.keys.singleOrNull()
            ?:error("FILTER_NAME · $name")
        val seconds=job.value("Exposure").toDouble()
        val count=job.value("Count").toInt()
        require(seconds in .001..86400.0 && count in 1..9999)
        for(p in job.child("Properties")?.all("PropertyVector").orEmpty()) {
            if(p.getAttribute("name") !in listOf("CCD_GAIN","CCD_OFFSET","CCD_CONTROLS"))continue
            for(el in p.all("OneElement")) {
                val key=el.getAttribute("name").uppercase().removePrefix("CCD_").lowercase()
                if(key=="gain" || key=="offset")settings[key]=el.textContent.trim()
            }
        }
        job.child("Calibration")?.child("FlatDuration")?.let {
            if(it.getAttribute("dark")=="true") {
                require(kind in listOf("DARK","FLAT")){"Dark flat"}
                settings["frameType"]="DARK"
                settings["darkFlat"]="1"
            } else if(it.value("Type")=="ADU") {
                settings["flatADU"]=it.value("Value")
                it.value("Tolerance").takeIf {v->v.isNotEmpty() && ext?.getAttribute("defaultTol")!="1"}?.let {v->settings["flatTol"]=v}
                if(it.value("SkyFlat")=="true")settings["skyFlat"]="1"
            }
        }
        job.child("Calibration")?.let { cal->
            val wall=cal.child("FlatSource")?.value("Type").equals("Wall",true)
            val actions=listOf("PreMountPark","PreDomePark").filter{cal.value(it).lowercase() in setOf("true","1")} +
                if(wall)listOf("Wall") else emptyList()
            require(actions.isEmpty()){"Ekos · "+actions.joinToString()+" · 需先在桌面处理设备联动 / unsupported device action"}
        }
        job.child("Calibration")?.child("PreAction")?.value("Type")?.let {
            require(it in listOf("","0","1")){"Ekos · PreAction $it · 需先在桌面处理设备联动 / unsupported device action"}
        }
        Step(name=target.name,ra=target.ra,dec=target.dec,seconds=seconds,total=count,filter=slot,
            priority=rank,settings=Recipe(settings).pack())
    }
}

fun sequenceXml(rows:List<Step>,filters:Map<Int,String>,folder:String?=null,isoByIndex:Map<Int,String> = emptyMap()):String=buildString {
    require(rows.isNotEmpty() && rows.map { it.target() }.distinct().size==1) { "Single target" }
    require(rows.none {"pair" in it.recipe().values}){"Dual camera · ESQ"}
    appendLine("<?xml version='1.0' encoding='UTF-8'?>")
    appendLine("<SequenceQueue version='2.6' stratumDither='ekos'>")
    val limits=rows.map {it.recipe()}.filter {it.light}.map {it.limitsXml()}.distinct()
    require(limits.size<=1){"ESQ · mixed guide / focus limits · export separate sequences"}
    append(limits.singleOrNull().orEmpty())
    for(row in rows) {
        val r=row.recipe()
        val b=r["bin"].ifEmpty { "1" }
        val roi=r.roi?:listOf(0,0,0,0)
        appendLine("<Job><Exposure>${row.seconds}</Exposure><Encoding>${if(r["encoding"]=="RAW")"Native" else "FITS"}</Encoding>")
        r.values["sensorFormat"]?.let{appendLine("<Format>"+escapeXml(it)+"</Format>")}
        appendLine("<Binning><X>$b</X><Y>$b</Y></Binning>")
        appendLine("<Frame><X>${roi[0]}</X><Y>${roi[1]}</Y><W>${roi[2]}</W><H>${roi[3]}</H></Frame>")
        if(row.filter>0) {
            val filter=requireNotNull(filters[row.filter]?.takeIf { it.isNotBlank() }) { "FILTER_NAME · "+row.filter }
            appendLine("<Filter>"+filter.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")+"</Filter>")
        }
        r.number("temp")?.let { appendLine("<Temperature force='true'>$it</Temperature>") }
        appendLine("<Type>"+r.frame.lowercase().replaceFirstChar { it.uppercase() }+"</Type><Count>"+row.total+"</Count>")
        // Ekos loads Delay with toInt even though its writer accepts a double.
        appendLine("<Delay>"+kotlin.math.ceil(r.number("gap")?:0.0).toInt()+"</Delay><UploadMode>"+listOf("CLIENT","LOCAL","BOTH").indexOf(r["transfer"]).coerceAtLeast(0)+"</UploadMode>")
        isoByIndex.entries.singleOrNull {it.value==r["iso"]}?.let { appendLine("<ISOIndex>"+it.key+"</ISOIndex>") }
        val meta=listOf("gap","focusPos","angle","iso").mapNotNull { key -> r.values[key]?.let { "$key='$it'" } }
        val inherit=mapOf("inheritGap" to "gap","inheritEncoding" to "encoding","inheritUpload" to "transfer","defaultTol" to "flatTol").filterValues { it !in r.values }.keys.joinToString(" "){"$it='1'"}
        appendLine("<Stratum $inherit inheritBin='"+(if("bin" in r.values)"0" else "1")+"' "+meta.joinToString(" ")+"/>")
        if(folder!=null)appendLine("<FITSDirectory>"+escapeXml(folder)+"</FITSDirectory>")
        if("skyPA" in r.values)appendLine("<Rotation>"+r["skyPA"]+"</Rotation>")
        if(r.light){
            val n=r["ditherN"].toIntOrNull()
            appendLine("<GuideDitherPerJob>"+(if(n==0)-1 else n?:0)+"</GuideDitherPerJob>")
        }
        appendLine("<PlaceholderFormat>/%t/%T/%t_%T_</PlaceholderFormat><PlaceholderSuffix>3</PlaceholderSuffix>")
        appendLine("<Properties>")
        for(key in listOf("gain","offset"))r.number(key)?.let {
            val k=key.uppercase()
            appendLine("<PropertyVector name='CCD_$k'><OneElement name='$k'>$it</OneElement></PropertyVector>")
        }
        appendLine("</Properties>")
        if(r["darkFlat"]=="1")appendLine("<Calibration><FlatDuration dark='true'><Type>Manual</Type></FlatDuration></Calibration>")
        r.number("flatADU")?.let {
            appendLine("<Calibration><FlatDuration dark='false'><Type>ADU</Type><Value>$it</Value><Tolerance>"+(r.values["flatTol"]?:it*.05)+"</Tolerance><SkyFlat>"+(r["skyFlat"]=="1")+"</SkyFlat></FlatDuration></Calibration>")
        }
        appendLine("</Job>")
    }
    appendLine("</SequenceQueue>")
}
