package sky.stratum

import kotlinx.coroutines.*
import kotlin.math.*

data class Setting(val property:String,val entries:Map<String,String>,val tolerance:Double=1e-5) {
    fun matches(p:Prop)=property==p.name && p.state !in setOf("Alert","Busy") && !p.writeOnly &&
        (!(p.kind=="Switch" && property in setOf("CCD_ISO","ISO","CCD_CAPTURE_FORMAT")) || p.fields.values.count {it=="On"}==1) &&
        entries.all { (key,v) ->
            val actual=p.fields[key]
            if(p.kind=="Number") actual?.toDoubleOrNull()?.let { abs(it-v.toDouble())<=tolerance }==true
            else actual==v
        }
    fun validate(p:Prop) {
        require(p.name==property && p.editable && !p.writeOnly && p.state !in setOf("Busy","Alert")) { p.key+" · "+p.state }
        entries.forEach { (key,v) ->
            require(key in p.fields && when(p.kind){
                "Number" -> (p.numbers[key]?:NumberSpec()).accepts(v)
                "Switch" -> v=="On" || v=="Off"
                else -> true
            }) { "$property · $key $v" }
        }
    }
}

fun cameraChanges(r:Recipe, props:Map<String,Prop>,device:String):List<Setting> = buildList {
    fun get(name:String) = props["$device/$name"]
    fun control(key:String) {
        val v=r.values[key]?:return
        val name="CCD_"+key.uppercase()
        val p=get(name)?:get("CCD_CONTROLS")?:error(name)
        val field=p.fields.keys.firstOrNull { it.equals(key,true) || it.equals(name,true) }
            ?:p.fields.keys.singleOrNull()?.takeIf { p.name==name }?:error(name)
        add(Setting(p.name,mapOf(field to v)))
    }
    r.sensorSetting(get("CCD_CAPTURE_FORMAT"))?.let{add(it)}
    if(get("CCD_FRAME_TYPE")!=null || !r.light)
        add(Setting("CCD_FRAME_TYPE",mapOf("FRAME_"+r.frame to "On")))
    r.values["bin"]?.let { add(Setting("CCD_BINNING",mapOf("HOR_BIN" to it,"VER_BIN" to it))) }
    r.roi?.let { add(Setting("CCD_FRAME",listOf("X","Y","WIDTH","HEIGHT").zip(it.map(Int::toString)).toMap())) }
    sensitivityChange(r,props,device)?.let { add(it) }
    control("offset")
    r.values["temp"]?.let { add(Setting("CCD_TEMPERATURE",mapOf("CCD_TEMPERATURE_VALUE" to it),.5)) }
}

suspend fun Rig.applyChecked(device:String,s:Setting,wait:Long=12000) {
    val p=prop(device,s.property)
    if(s.matches(p))return
    s.validate(p)
    val result=conn().setAndAwait(p,wait,*s.entries.toList().toTypedArray())
    check(s.matches(result)) { tr("设备回读不符","Readback mismatch")+" · "+s.property }
}

// Capture format and transfer encoding are independent. Only request
// a change when the driver advertises exactly one matching switch.
internal fun Recipe.sensorSetting(p:Prop?):Setting? {
    val expected=values["sensorFormat"]?.trim()?:return null
    val message="CCD_CAPTURE_FORMAT · $expected"
    if(p==null){
        require(!Regex("(?i)(RAW|MONO|RGB|BGR|YUV|GREY|GRAY|BAYER)[ _-]*[0-9]+").containsMatchIn(expected)){"$message ?"}
        return null
    }
    require(expected.isNotBlank() && p.kind=="Switch" && !p.writeOnly && p.state !in setOf("Busy","Alert")){message}
    val key=p.fields.keys.singleOrNull { k ->
        listOf(k,p.labels[k].orEmpty(),k.removePrefix("FORMAT_")).any{it.trim().equals(expected,true)}
    }?:throw IllegalArgumentException("$message ?")
    require(p.rule!="AnyOfMany" || p.on(key)){"$message · AnyOfMany"}
    return Setting("CCD_CAPTURE_FORMAT",mapOf(key to "On"))
}

internal fun Recipe.verifySensorFormat(p:Prop?){
    val setting=sensorSetting(p)?:return
    require(p!=null && setting.matches(p)){"CCD_CAPTURE_FORMAT · "+values["sensorFormat"]}
}

internal fun Recipe.rawSwitch(capture:Prop):String {
    val specified=sensorSetting(capture)?.entries?.keys?.singleOrNull()
    val key=if(specified==null)capture.rawOnly() else specified.takeIf(capture::isRawFormat)
    return requireNotNull(key){"CCD_CAPTURE_FORMAT · 请在相机和驱动中选择单独 RAW / Select RAW only"}
}
fun Rig.preflight(s:Step,lightChecked:Boolean=false) {
    if(!lightChecked && s.recipe().light)validateLight(s)
    pairedDevice(s)
    val r=s.recipe()
    fun checkSetting(d:String,v:Setting) {
        val p=prop(d,v.property)
        if(!v.matches(p)) v.validate(p)
    }
    cameraChanges(r,conn().props,cam).forEach { checkSetting(cam,it) }
    if(s.filter>0) checkSetting(cfg["wheel"],Setting("FILTER_SLOT",mapOf("FILTER_SLOT_VALUE" to s.filter.toString())))
    r.values["angle"]?.let { checkSetting(cfg["rotator"],Setting("ABS_ROTATOR_ANGLE",mapOf("ANGLE" to it),.1)) }
    r.values["focusPos"]?.let { checkSetting(cfg["focus"],Setting("ABS_FOCUS_POSITION",mapOf("FOCUS_ABSOLUTE_POSITION" to it),1.0)) }
    if(r["transfer"].isNotBlank() && r["transfer"]!="CLIENT") require("UPLOAD_"+r["transfer"] in prop(cam,"UPLOAD_MODE").fields){"UPLOAD_"+r["transfer"]}
    val capture=conn().props["$cam/CCD_CAPTURE_FORMAT"]
    val transfer=conn().props["$cam/CCD_TRANSFER_FORMAT"]
    if(CameraCapabilities(cam,capture,transfer).preferRaw(r.format(cfg))){
        checkSetting(cam,Setting("CCD_TRANSFER_FORMAT",mapOf("FORMAT_NATIVE" to "On")))
        if(capture!=null)checkSetting(cam,Setting("CCD_CAPTURE_FORMAT",mapOf(r.rawSwitch(capture) to "On")))
    }else if(transfer!=null && r.format(cfg)=="FITS"){
        checkSetting(cam,Setting("CCD_TRANSFER_FORMAT",mapOf("FORMAT_FITS" to "On")))
    }
    if(r.number("flatADU")!=null) require(r.format(cfg)=="FITS") { "Flat ADU · FITS" }
    prop(cam,"CCD_EXPOSURE").numbers["CCD_EXPOSURE_VALUE"]?.let {
        require(it.accepts(s.seconds.toString())) { "CCD_EXPOSURE" }
    }
}

suspend fun Rig.prepare(s:Step) {
    val r=s.recipe()
    if(s.filter>0)applyChecked(cfg["wheel"],Setting("FILTER_SLOT",mapOf("FILTER_SLOT_VALUE" to s.filter.toString())),90000)
    // Changing sensor mode can rebuild exposure, binning and gain vectors.
    r.sensorSetting(conn().props["$cam/CCD_CAPTURE_FORMAT"])?.let{applyChecked(cam,it)}
    for(setting in cameraChanges(r,conn().props,cam)) {
        val temperature=setting.property=="CCD_TEMPERATURE"
        if(temperature)log("CCD  "+r["temp"]+"°C")
        applyChecked(cam,setting,if(temperature) 900000 else 12000)
    }
    r.values["angle"]?.let {
        val setting=Setting("ABS_ROTATOR_ANGLE",mapOf("ANGLE" to it),.1)
        applyChecked(cfg["rotator"],setting,120000)
        delay(2000)
        check(setting.matches(prop(cfg["rotator"],setting.property))) { "ROT" }
    }
    r.values["focusPos"]?.let {
        applyChecked(cfg["focus"],Setting("ABS_FOCUS_POSITION",mapOf("FOCUS_ABSOLUTE_POSITION" to it),1.0),90000)
    }
}

suspend fun Rig.lightShot(seconds:Double,stamp:((java.io.File)->Unit)?=null):Frame {
    val p=conn().props["$cam/CCD_FRAME_TYPE"]
    return if(p==null || p.on("FRAME_LIGHT")) requireNotNull(shoot(seconds,keep=false,stamp=stamp))
    else {
        val original=p.fields.keys.single { p.on(it) }
        val control=conn()
        try {
            applyChecked(cam,Setting(p.name,mapOf("FRAME_LIGHT" to "On")))
            requireNotNull(shoot(seconds,keep=false,stamp=stamp))
        } finally {
            withContext(NonCancellable) {
                runCatching {
                    if (control===conn()) applyChecked(cam,Setting(p.name,mapOf(original to "On")))
                }
            }
        }
    }
}

fun nextFlat(seconds:Double,median:Double,target:Double,tolerance:Double=target*.05):Double? {
    require(median.isFinite() && median>0 && target in 1.0..65534.0) { "Flat ADU" }
    require(tolerance>0&&tolerance.isFinite())
    if(abs(median-target)<=tolerance)return null
    return (seconds*(target/median).coerceIn(.25,4.0)).also { require(it in .001..86400.0) { "Flat exposure" } }
}
suspend fun Rig.flatDuration(seconds:Double,target:Double,tolerance:Double=target*.05,row:Step?=null):Double {
    var duration=seconds
    repeat(8) {
        val frame=requireNotNull(shoot(duration,keep=false,format="FITS",beforeExposure={
            assertWeather()
            row?.let {s->
                s.copy(seconds=duration).blocked(cfg,false)?.let {error(it)}
                verifiedSlot(s.filter,conn().props[cfg["wheel"]+"/FILTER_SLOT"])
                for(change in cameraChanges(s.recipe(),conn().props,cam))check(change.matches(prop(cam,change.property))){"Δ "+change.property}
            }
        }))
        log("FLAT  "+frame.bg.f(0)+" / "+target.f(0)+" ADU  "+duration.f(3)+" s")
        duration=nextFlat(duration,frame.bg,target,tolerance)?:return duration
        require(prop(cam,"CCD_EXPOSURE").numbers["CCD_EXPOSURE_VALUE"]?.accepts(duration.toString())!=false) { "Flat range" }
    }
    error("Flat ADU · 8")
}

data class FocusPolicy(val minutes:Double?,val delta:Double?,val hfr:Double?) {
    init {
        require(listOfNotNull(minutes,delta,hfr).all { it.isFinite() && it>0 }) { "AF" }
    }
    fun due(elapsed:Long,start:Double?,now:Double?,last:Double?) =
        (minutes!=null && elapsed>=minutes*60000) ||
        (delta!=null && start!=null && now!=null && abs(now-start)>=delta) ||
        (hfr!=null && last!=null && last>hfr)
}
fun Rig.focusTemperature()=conn().props[cfg["focus"]+"/FOCUS_TEMPERATURE"]?.fields
    ?.get("TEMPERATURE")?.toDoubleOrNull()?.takeIf { it.isFinite() }

fun Rig.weatherIssue():String? {
    val d=cfg["weather"]
    if(d.isBlank())return null
    val p=conn().props["$d/WEATHER_STATUS"] ?: return "WEATHER ?"
    return if(p.state=="Ok" && p.fields.values.all { it=="Ok" }) null else "WEATHER · "+p.state
}

fun Rig.assertWeather() {
    weatherIssue()?.let { error(it) }
}

fun Rig.checkSun(t:Target,at:Long=System.currentTimeMillis()) {
    val sun=solarSystem(at)[0].date(at)
    require(t.distance(sun)>15.0) { tr("接近太阳，已拒绝指向","Too close to Sun") }
}
