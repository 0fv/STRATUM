package sky.stratum

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import java.time.*

fun mountGeo(lat:Double,lon:Double):Map<String,String> {
    require(lat in -90.0..90.0 && lon in -180.0..180.0)
    return mapOf("LAT" to lat.toString(),"LONG" to lon.mod(360.0).toString())
}

fun Rig.mountLocation():Pair<Double,Double>? {
    val p=get(mount,"GEOGRAPHIC_COORD")?:return null
    val lat=p.fields["LAT"]?.toDoubleOrNull()?.takeIf { it in -90.0..90.0 }?:return null
    val lon=p.fields["LONG"]?.toDoubleOrNull()?.takeIf { it in -180.0..360.0 }?:return null
    return lat to lon.wrap()
}

suspend fun Rig.writeUtc() {
    val time=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
    val p=prop(mount,"TIME_UTC")
    check(p.editable && !p.writeOnly && p.state !in setOf("Busy","Alert"))
    val hours=ZoneId.systemDefault().rules.getOffset(time).totalSeconds/3600.0
    val reply=conn().setAndAwait(p,12000,"UTC" to time.toString().removeSuffix("Z"),"OFFSET" to hours.toString())
    val actual=Instant.parse(reply.fields.getValue("UTC").trim().removeSuffix("Z")+"Z")
    check(Duration.between(time,actual).abs().seconds<15 &&
        reply.fields["OFFSET"]?.toDoubleOrNull()==hours) { "TIME_UTC ?" }
}

suspend fun Rig.nudge(x:Int,y:Int,arcmin:Double) {
    require(arcmin in .1..30.0)
    val start=position()
    require(kotlin.math.abs(start.dec)<85) { "DEC" }
    val v=Chart(start).offset(x*arcmin*rad/60,y*arcmin*rad/60,"Δ")
    require(start.ha(cfg.num("lon"))*v.ha(cfg.num("lon"))>0) { "HA" }
    slewOfDate(v)
}

private data class MountAction(
    val label: String, val nudge: Boolean, val execute: suspend Rig.() -> Unit
)

@Composable
fun Rig.MountKey() {
    var open by remember { mutableStateOf(false) }
    val coord=get(mount,"EQUATORIAL_EOD_COORD")
    val title=tr("赤道仪控制","Mount control")
    val park=get(mount,"TELESCOPE_PARK")
    val state=if(park?.on("PARK")==true)tr("停放","Parked") else coord?.state?:"—"
    Key("$title   /   $state   ›",Modifier.fillMaxWidth()) { open=true }
    if(!open)return
    var manual by remember { mutableStateOf(true) }
    val now by produceState(System.currentTimeMillis()) {
        while (true) { delay(1000); value = System.currentTimeMillis() }
    }
    val ready=online && !busy && !guiding && mount.isNotBlank()
    val link=runCatching { conn() }.getOrNull()
    val pos=runCatching { position() }.getOrNull()
    val shown=pos ?: if(manual && coord?.state=="Busy") runCatching {
        Target(mount,coord.fields.getValue("RA").toDouble()*15,coord.fields.getValue("DEC").toDouble())
    }.getOrNull() else null
    val limits=runCatching { cfg.limits() }.getOrNull()
    val displayLimits=if(manual)runCatching { manualLimits() }.getOrNull() else limits
    val geo=mountLocation()
    val clock=get(mount,"TIME_UTC")
    var ask by remember(mount,link) { mutableStateOf<MountAction?>(null) }
    fun action(label:String,nudge:Boolean=false,block:suspend Rig.()->Unit) { ask=MountAction(label,nudge,block) }
    Sheet(title+"  /  "+mount,{mountPress?.release();open=false}) {
        if(online)Line {
            Label(note,dim,13,Modifier.weight(1f),lines=1)
            Key(tr("全部中止","Abort all"),danger=true) { abort() }
        }
        Columns({
            Section(tr("指向与跟踪","POINTING"))
            Label(if(shown==null) state else "RA "+(shown.ra/15).f(5)+" h   DEC "+shown.dec.f(4)+"°",console.good,16)
            if(shown!=null && displayLimits!=null) {
                val hor=shown.horizontal(displayLimits.lat,displayLimits.lon,now)
                Label("ALT "+hor.alt.f(2)+"°    AZ "+hor.az.mod(360.0).f(2)+"°    HA "+(shown.ha(displayLimits.lon,now)/15).f(2)+" h")
                if(!manual) displayLimits.reject(shown,now)?.let { Label("! "+it,console.warning) }
            }
            val move=ready && pos!=null && park?.on("PARK")!=true && limits!=null
            Line {
                Key(tr("手控器","Handset"),Modifier.weight(1f),manual,!busy){ manual=true }
                Key(tr("角分微调","Nudge (′)"),Modifier.weight(1f),!manual,!busy){ manual=false }
            }
            if(manual) HandController(ready && pos!=null && park?.on("PARK")!=true,displayLimits,shown,now)
            else {
                var size by remember { mutableDoubleStateOf(1.0) }
                Line {
                    listOf(1.0,5.0,15.0,30.0).forEach { value ->
                        Key(value.toInt().toString()+"′",Modifier.weight(1f),size==value,!busy) { size=value }
                    }
                }
                @Composable fun RowScope.arrow(n:String,x:Int,y:Int) {
                    Key(n,Modifier.weight(1f),enabled=move) {
                        val a=size
                        action("$n  $a′ · GoTo",nudge=true) { nudge(x,y,a) }
                    }
                }
                Line { Spacer(Modifier.weight(1f));arrow("N  ↑",0,1);Spacer(Modifier.weight(1f)) }
                Line {
                    arrow("E  ←",1,0)
                    Key(tr("停止","STOP"),Modifier.weight(1f),enabled=online,danger=true){ stopMount() }
                    arrow("→  W",-1,0)
                }
                Line { Spacer(Modifier.weight(1f));arrow("S  ↓",0,-1);Spacer(Modifier.weight(1f)) }
                Label(tr("按角分微调指向，每次只发送一次 GoTo。","Each nudge is one GoTo in arcminutes."),dim)
            }
            Line {
                for(on in listOf(true,false)) {
                    val key=if(on)"TRACK_ON" else "TRACK_OFF"
                    val p=get(mount,"TELESCOPE_TRACK_STATE")
                    val label=if(on)tr("跟踪","Track") else tr("停跟","Track off")
                    Key(label,Modifier.weight(1f),p?.on(key)==true,(if(on)move else ready) && p?.editable==true) {
                        action(label) {
                            if(on) { assertWeather();checkSun(position());check(cfg.limits().reject(position(),System.currentTimeMillis())==null) }
                            applyChecked(mount,Setting("TELESCOPE_TRACK_STATE",mapOf(key to "On")))
                        }
                    }
                }
            }
            val mode=get(mount,"ON_COORD_SET")
            Key(tr("现场拍摄解算并同步","Capture, solve & sync")+"  /  SYNC",Modifier.fillMaxWidth(),
                enabled=move && mode?.on("TRACK")==true && "SYNC" in mode.fields && cam.isNotBlank()) {
                action(tr("将现场解算结果写入赤道仪模型 · 最大 1°","Sync fresh solution to mount · max 1°")) { syncFresh() }
            }
            get(mount,"TELESCOPE_TRACK_MODE")?.let { p ->
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    for(k in p.fields.keys.filter { it!="TRACK_SOLAR" }) {
                        Key(k.removePrefix("TRACK_"),hot=p.on(k),enabled=ready && p.editable) {
                            action(k) { applyChecked(mount,Setting(p.name,mapOf(k to "On"))) }
                        }
                    }
                }
            }
            Line {
                Key(tr("停放","Park"),Modifier.weight(1f),enabled=ready && park?.editable==true) {
                    action("PARK") { park() }
                }
                Key(tr("解除停放","Unpark"),Modifier.weight(1f),enabled=ready && park?.on("PARK")==true) {
                    action("UNPARK") { assertWeather();applyChecked(mount,Setting("TELESCOPE_PARK",mapOf("UNPARK" to "On")),90000) }
                }
            }
        },{
            Section(tr("时间与站点","TIME & SITE"))
            Label("INDI   "+(geo?.let { it.first.f(5)+"°   "+it.second.f(5)+"°" }?:"—"))
            Label("UTC   "+(clock?.fields?.get("UTC")?:"—")+"  "+(clock?.fields?.get("OFFSET")?:""),dim)
            Label(tr("平板","Tablet")+"   "+cfg["lat"]+"°   "+cfg["lon"]+"°   "+ZoneId.systemDefault().id)
            Line {
                Key(tr("读取站点","Use INDI"),Modifier.weight(1f),enabled=ready && geo!=null) {
                    if(geo!=null)action(tr("覆盖本机站点","Replace tablet site")) { cfg.setSite(geo.first.toString(),geo.second.toString()) }
                }
                Key(tr("写入站点","Send site"),Modifier.weight(1f),enabled=ready && limits!=null && get(mount,"GEOGRAPHIC_COORD")?.editable==true) {
                    if(limits!=null)action("INDI ← "+limits.lat+"°, "+limits.lon+"°") {
                        applyChecked(mount,Setting("GEOGRAPHIC_COORD",mountGeo(limits.lat,limits.lon),.0001))
                    }
                }
            }
            Key(tr("写入平板时间与时区","Send clock and zone"),Modifier.fillMaxWidth(),enabled=ready && clock?.editable==true) {
                action("UTC · "+ZoneId.systemDefault().id) { writeUtc() }
            }
            Section(tr("观测限位","LIMITS"))
            PairFields("minAlt",tr("最低 °","Min ALT °"),"maxAlt",tr("最高 °","Max ALT °"))
            Field("haLimit",tr("最大绝对时角 h · 可留空","Max |HA| h · optional"))
            Field("horizon",tr("遮挡高度 ° · 北起顺时针八个值","Horizon ° · N NE E SE S SW W NW"))
            Label(tr("示例 15,20,25,15,10,12,15,20。计划监测依赖在线连接，无法预测转动轨迹。","Example 15,20,25,15,10,12,15,20. Plan limits require an active link and cannot predict the slew path."),dim,lines=5)
            if(limits==null)Label(if(manual && displayLimits!=null)
                tr("手控器使用 INDI 站点。角分微调需先读取站点。","Handset uses INDI site. Import site before nudging.")
                else tr("请检查地点和限位","Check site and limits"),console.warning)
            Section(tr("附件与天气","ACCESSORIES"))
            val dev=props.map { it.device }.distinct()
            Pick("rotator",tr("旋转器","Rotator"),dev)
            Pick("weather",tr("天气联动","Weather guard"),dev)
            if(cfg["weather"].isNotBlank()) Label(get(cfg["weather"],"WEATHER_STATUS")?.state?:"WEATHER ?",console.warning)
        })
    }
    ask?.let { (label,isNudge,block) ->
        AlertDialog(onDismissRequest={ask=null},title={Text(label)},
            text={Text(mount+"\n"+tr("请现场核对站点、时间、限位和线缆。断线后设备可能继续动作。","Check site, time, travel and cables. Motion may continue on link loss."))},
            confirmButton={TextButton({
                ask=null
                val checked:suspend Rig.()->Unit={ check(link===conn()&&!guiding);block() }
                if(isNudge) runNudge(label,checked) else run(label,checked)
            },enabled=ready && link!=null) { Text(tr("确认","Confirm")) }},
            dismissButton={TextButton({ask=null}) { Text(tr("取消","Cancel")) }})
    }
}

// SYNC can change the pointing model. Never accept a solution from a saved
// file. Verify both the physical pointing and the link again before writing.
suspend fun Rig.syncFresh() {
    survey.clear()
    val link=conn()
    val d=mount
    val mode=prop(d,"ON_COORD_SET")
    val original=mode.fields.keys.single { mode.on(it) }
    check("SYNC" in mode.fields && mode.editable && original=="TRACK") { "TRACK / SYNC" }
    val start=position()
    fun verify(p:Target) {
        check(d==mount && link===conn() && !guiding)
        assertWeather()
        checkSun(p)
        check(cfg.limits().reject(p,System.currentTimeMillis())==null) { "ALT / HA" }
        check(link.props["$d/TELESCOPE_PARK"]?.on("PARK")!=true) { "PARK" }
    }
    verify(start)
    image=lightShot(cfg.num("alignExp"))
    selected=null
    val solved=resolve(start.date(back=true))
    val p=solved.center.date()
    val separation=p.distance(start)
    check(solved.markers.size>=8 && separation<1 && position().distance(start)<.01) { "WCS / Δ > 1°" }
    verify(p)
    check(prop(d,mode.name).on(original))
    try {
        applyChecked(d,Setting(mode.name,mapOf("SYNC" to "On")))
        check(prop(d,mode.name).on("SYNC") && position().distance(start)<.01)
        verify(p)
        command(d,"EQUATORIAL_EOD_COORD","RA" to (p.ra/15).toString(),"DEC" to p.dec.toString(),timeout=15000)
        check(position().distance(p)<.02) { "SYNC ?" }
    } finally {
        withContext(NonCancellable) {
            runCatching {
                if(link===conn())applyChecked(d,Setting(mode.name,mapOf(original to "On")))
            }
        }
    }
    calibration=null
    log("SYNC · "+(separation*60).f(2)+"′")
}

@Composable
fun Rig.AccessoryKey() {
    var show by remember { mutableStateOf(false) }
    Key(tr("圆顶、镜盖与平场板","Dome, cover & flat panel")+"  ›",Modifier.fillMaxWidth()) { show=true }
    if(!show)return
    val link=remember(online) { runCatching { conn() }.getOrNull() }
    val free=online && !busy && !guiding
    var action by remember { mutableStateOf<Pair<String,Setting>?>(null) }
    @Composable fun selector(key:String,title:String,propName:String) {
        Pick(key,title,props.filter { it.name==propName || (key=="dome" && it.name=="DOME_SHUTTER") }.map { it.device }.distinct())
    }
    @Composable fun switches(key:String,name:String,a:String,b:String,on:String,off:String) {
        val device=cfg[key]
        val p=get(device,name)?:return
        Label(p.name+"  /  "+p.state,dim,13)
        Line {
            for((k,v) in listOf(a to on,b to off)) {
                Key(v,Modifier.weight(1f),p.on(k),free && p.editable && k in p.fields && !p.on(k) && p.state!="Busy") {
                    action=device to Setting(name,mapOf(k to "On"))
                }
            }
        }
    }
    Sheet(tr("观测站","Observatory"),{show=false}) {
        Label(note,accent,lines=3)
        Columns({
            Section(tr("圆顶","DOME"))
            selector("dome",tr("圆顶","Dome"),"DOME_PARK")
            switches("dome","DOME_PARK","PARK","UNPARK",tr("停放","Park"),tr("解除","Unpark"))
            switches("dome","DOME_SHUTTER","SHUTTER_OPEN","SHUTTER_CLOSE",tr("开顶","Open"),tr("关顶","Close"))
            Label(tr("操作圆顶需赤道仪确认停放。请现场确认活动空间，断线不能保证停止。","Dome controls require a parked mount. Verify clearance. Link loss may not stop movement."),console.warning,lines=5)
            Section(tr("天气","WEATHER"))
            selector("weather",tr("天气联动","Weather guard"),"WEATHER_STATUS")
            get(cfg["weather"],"WEATHER_STATUS")?.let { p ->
                p.fields.forEach { (k,v) -> Label("$k  ·  $v",if(v=="Ok")console.good else console.warning) }
            }
        },{
            Section(tr("镜盖","DUST COVER"))
            selector("cover",tr("镜盖","Cover"),"CAP_PARK")
            switches("cover","CAP_PARK","PARK","UNPARK",tr("盖上","Close"),tr("打开","Open"))
            Section(tr("平场板","FLAT PANEL"))
            selector("lamp",tr("光源","Lamp"),"FLAT_LIGHT_CONTROL")
            switches("lamp","FLAT_LIGHT_CONTROL","FLAT_LIGHT_ON","FLAT_LIGHT_OFF",tr("开启","On"),tr("关闭光源","Off"))
            get(cfg["lamp"],"FLAT_LIGHT_INTENSITY")?.let { p ->
                val k=p.fields.keys.singleOrNull()?:return@let
                Field("brightness",tr("亮度","Brightness")+" · "+p.fields[k])
                val v=cfg["brightness"]
                Key(tr("设置亮度","Apply brightness"),Modifier.fillMaxWidth(),enabled=free && p.editable && v.toDoubleOrNull()?.isFinite()==true) {
                    action=p.device to Setting(p.name,mapOf(k to v))
                }
            }
        })
    }
    action?.let { (d,s) ->
        val label=s.entries.toList().joinToString { it.first+" "+it.second }
        AlertDialog(onDismissRequest={action=null},title={Text(d+" · "+label)},
            text={Text(tr("请在设备旁确认可安全操作。","Verify clearance on site before operating."))},
            confirmButton={TextButton({
                action=null
                run(label) {
                    check(!guiding && link===conn())
                    if(s.property.startsWith("DOME_")) {
                        val park=prop(mount,"TELESCOPE_PARK")
                        check(park.state=="Ok" && park.on("PARK")) { "PARK" }
                    }
                    if("SHUTTER_OPEN" in s.entries || "UNPARK" in s.entries)assertWeather()
                    applyChecked(d,s,180000)
                    log("$d · $label ✓")
                }
            },enabled=free) { Text(tr("确认","Confirm")) }},
            dismissButton={TextButton({action=null}) { Text(tr("取消","Cancel")) }})
    }
}
