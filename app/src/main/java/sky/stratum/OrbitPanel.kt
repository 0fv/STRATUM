package sky.stratum

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.File
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import org.json.JSONArray

data class Orbit(val name:String,val body:SmallBody?=null,val satellite:OrbitalElements?=null,val planet:Int?=null) {
    fun j2000(ms:Long,lat:Double,lon:Double,elevation:Double):Target=when {
        body!=null -> body.position(ms)
        satellite!=null -> satellite.topocentric(ms,lat,lon,elevation).date(ms,true)
        else -> solarSystem(ms)[requireNotNull(planet)]
    }
}
fun orbitFile(bytes:ByteArray):List<Orbit> {
    val input=if(bytes.take(2)==listOf(31.toByte(),139.toByte()))GZIPInputStream(bytes.inputStream()).use { it.readNBytesCompat(12000001) } else bytes
    require(input.size<=12000000)
    val text=input.toString(Charsets.UTF_8).trim()
    if(!text.startsWith("["))return readTle(text).map { Orbit(it.name,satellite=it) }
    val rows=JSONArray(text)
    require(rows.length() in 1..30000)
    return List(rows.length()) { i ->
        val entry=rows.getJSONObject(i)
        fun n(key:String)=entry.getDouble(key)
        fun date(q:String):Double {
            val suffix=if(q.isEmpty())"_of_perihelion" else ""
            val day=n(if(q.isEmpty())"Day$suffix" else "Epoch_day")
            val year=entry.getInt(if(q.isEmpty())"Year$suffix" else "Epoch_year")
            val month=entry.getInt(if(q.isEmpty())"Month$suffix" else "Epoch_month")
            return 2440587.5+LocalDate.of(year,month,1).toEpochDay()+day-1
        }
        if(entry.has("MEAN_MOTION")) {
            val name=entry.getString("OBJECT_NAME")
            val epoch=scheduleTime(entry.getString("EPOCH"),ZoneOffset.UTC)
            Orbit(name,satellite=OrbitalElements(name,doubleArrayOf(jd(epoch),entry.optDouble("BSTAR",0.0),
                n("INCLINATION"),n("RA_OF_ASC_NODE"),n("ECCENTRICITY"),n("ARG_OF_PERICENTER"),n("MEAN_ANOMALY"),n("MEAN_MOTION")),null))
        } else {
            val name=entry.getString("Designation_and_name")
            val tp=date("")
            Orbit(name,body=SmallBody(name,if(entry.has("Epoch_year"))date("epoch") else tp,n("Perihelion_dist"),n("e"),n("i"),n("Peri"),n("Node"),tp))
        }
    }
}

fun Rig.trackProperties()=listOf("SAT_TLE_TEXT","SAT_PASS_WINDOW","SAT_TRACKING_STAT","TELESCOPE_ABORT_MOTION")
    .all { get(mount,it)?.editable==true }

suspend fun Rig.startPass(sat:OrbitalElements,window:Pass,height:Double) {
    val link=conn()
    val device=mount
    check(trackProperties() && !guiding)
    val site=cfg.limits()
    val actual=requireNotNull(mountLocation()) { "GEOGRAPHIC_COORD" }
    check(abs(site.lat-actual.first)<.05 && abs((site.lon-actual.second).wrap())<.05) { "GPS · INDI" }
    val fresh=requireNotNull(sat.safeWindow(window,site,height,System.currentTimeMillis())) { "SAT · time / limits" }
    fun guard() {
        assertWeather()
        check(link===conn() && mount==device && !guiding && fresh.start>System.currentTimeMillis())
        check(prop(device,"TELESCOPE_PARK").let { !it.on("PARK") && it.state !in setOf("Busy","Alert") })
        position()
    }
    guard()
    applyChecked(device,Setting("SAT_TLE_TEXT",mapOf("TLE" to requireNotNull(sat.tle))))
    guard()
    val start=Instant.ofEpochMilli(fresh.start).plusSeconds(1).truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
    val end=Instant.ofEpochMilli(fresh.end).truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
    applyChecked(device,Setting("SAT_PASS_WINDOW",mapOf("SAT_PASS_WINDOW_START" to start.toString(),"SAT_PASS_WINDOW_END" to end.toString())))
    guard()
    val key="SAT_TRACKING_STAT"
    val before=prop(device,key)
    check("SAT_TRACK" in before.fields && before.state !in setOf("Alert","Busy") && !before.on("SAT_TRACK"))
    try {
        link.set(device,key,"SAT_TRACK" to "On")
        withTimeout(8000) {
            while(prop(device,key).rev==before.rev)delay(100)
            val reply=prop(device,key)
            check(reply.on("SAT_TRACK") && reply.state in setOf("Busy","Ok"))
        }
        log("SAT   "+sat.name+"   "+start+" → "+end)
        while(System.currentTimeMillis()<end.toEpochMilli()) {
            delay(1000)
            check(link===conn())
            assertWeather()
            val state=prop(device,key)
            check(state.state!="Alert")
            if(!state.on("SAT_TRACK"))break
        }
    } catch(e:Exception) {
        if(link.live)runCatching { link.set(device,"TELESCOPE_ABORT_MOTION","ABORT" to "On") }
        throw e
    }
    log(tr("过境窗口结束，请核对跟踪状态","Pass ended · verify tracking"))
}

@Composable
fun Rig.OrbitKey() {
    var open by remember { mutableStateOf(false) }
    Key(tr("太阳系与卫星过境","Solar system & passes")+"  ›",Modifier.fillMaxWidth()) { open=true }
    if(!open)return
    val local=remember { File(app.filesDir,"orbits.import") }
    val jobs=rememberCoroutineScope()
    var imported by remember { mutableStateOf(emptyList<Orbit>()) }
    val builtin by produceState(emptyList<Orbit>()) {
        value=withContext(Dispatchers.IO) {
            app.assets.open("orbits.tsv").bufferedReader().useLines { lines ->
                lines.map { SmallBody.parse(it) }.map { Orbit(it.name,body=it) }.toList()
            }
        }
        if(local.isFile)imported=withContext(Dispatchers.IO) { runCatching { orbitFile(local.readBytes()) }.getOrDefault(emptyList()) }
    }
    var page by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Orbit?>(null) }
    var status by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf<Pass?>(null) }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null)jobs.launch {
            runCatching { withContext(Dispatchers.IO) {
                val bytes=requireNotNull(app.contentResolver.openInputStream(uri)).use { it.readNBytesCompat(8000001) }
                require(bytes.size<=8000000)
                val records=orbitFile(bytes)
                val temp=File.createTempFile("orbit-",".tmp",app.filesDir)
                try { temp.writeBytes(bytes);check(temp.renameTo(local)) } finally { temp.delete() }
                records
            } }.onSuccess { imported=it;selected=null;query="";page=2;status="✓ "+it.size }
                .onFailure { status="! "+it.message }
        }
    }
    val objects=remember(builtin,imported,page,cfg["lang"]) {
        when(page) {
            0 -> bodies.indices.map { Orbit(tr(bodiesZh[it],bodies[it]),planet=it) }
            1 -> builtin
            else -> imported
        }
    }
    val result=remember(query,objects) { objects.filter { it.name.contains(query.trim(),true) } }
    val lat=cfg["lat"].toDoubleOrNull()?.takeIf { it in -90.0..90.0 }
    val lon=cfg["lon"].toDoubleOrNull()?.takeIf { it in -180.0..180.0 }
    val height=cfg["elevation"].ifBlank { "0" }.toDoubleOrNull()?.takeIf { it in -500.0..9000.0 }
    val free=!busy && !guiding
    Sheet(tr("轨道与过境","Orbits & passes"),{open=false}) {
        Columns({
            Line {
                for((i,label) in listOf(tr("行星","Solar"),tr("小天体","Minor"),tr("导入库","Imported")).withIndex())
                    Key(label,Modifier.weight(1f),i==page) { page=i;query="";selected=null }
            }
            OutlinedTextField(query,{ query=it },Modifier.fillMaxWidth(),singleLine=true,
                label={ Text(tr("名称或编号","Name / ID")+" · "+result.size) })
            LazyColumn(Modifier.fillMaxWidth().height(255.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                items(result) { o -> Key(o.name,Modifier.fillMaxWidth(),o==selected) { selected=o } }
            }
            Key(tr("替换导入库 · TLE / OMM / MPC","Replace import · TLE / OMM / MPC"),Modifier.fillMaxWidth(),enabled=free) {
                picker.launch(arrayOf("*/*"))
            }
            Label(status.ifEmpty { tr("接受 TLE、OMM JSON 数组和 MPC 彗星 JSON。保留上次导入的文件。","TLE, OMM JSON arrays or MPC comet JSON. Last import retained.") },dim,13,lines=4)
        },{
            Section(selected?.name?:tr("选择天体","SELECT OBJECT"))
            val o=selected
            if(lat==null || lon==null || height==null)Label(tr("请在设备中核对经纬度和海拔","Check site and elevation"),console.warning)
            Field("elevation",tr("海拔 m · 默认 0","Elevation m · default 0"))
            if(o!=null && lat!=null && lon!=null && height!=null) {
                val sat=o.satellite
                val now by produceState(System.currentTimeMillis(),o) {
                    while(isActive) { value=System.currentTimeMillis();delay(if(sat!=null)1000 else 10000) }
                }
                val pos=runCatching { o.j2000(now,lat,lon,height) }.getOrNull()
                if(pos==null)Label("SGP4 / ERFA · epoch ?",console.warning)
                else {
                    val hor=pos.date(now).horizontal(lat,lon,now)
                    Label("ALT "+hor.alt.f(1)+"°    AZ "+hor.az.mod(360.0).f(1)+"°",console.good,18)
                    Label("J2000  "+pos.ra.f(4)+"°   "+pos.dec.f(4)+"°")
                    val age=sat?.age(now)?:o.body?.let { jd(now)-it.epoch }
                    if(age!=null)Label(tr("距历元 ","Epoch age ")+age.f(1)+" d",if(abs(age)>(if(sat==null)90 else 7))console.warning else dim)
                    Key(tr("星图跟随","Follow on map")+"  ›",Modifier.fillMaxWidth(),enabled=free) {
                        moving=o;cfg["hideMap"]="0";open=false
                    }
                    if(sat==null && o.planet!=0)Key(tr("取此刻坐标为固定目标","Use fixed coordinates now"),Modifier.fillMaxWidth(),enabled=free) {
                        target=pos.copy(name=o.name);solution=null;blindResult=null;moving=null;cfg["hideMap"]="0";open=false
                    }
                    if(sat!=null) {
                        val windows by produceState<List<Pass>?>(null,o,lat,lon,height) {
                            value=null
                            val start=System.currentTimeMillis()
                            value=withContext(Dispatchers.Default) {
                                runCatching { passes(start) { t -> sat.topocentric(t,lat,lon,height).alt(lat,lon,t) } }.getOrDefault(emptyList())
                            }
                        }
                        Label(tr("未来 24 h 地平线上方 · 当地时间，未判断照明","24 h above horizon · local time, no illumination check"),dim,13,lines=3)
                        val fmt=DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
                        if(windows==null)Label("…") else if(windows!!.isEmpty())Label("—")
                        for(w in windows.orEmpty()) {
                            val eligible by produceState<Pass?>(null,w,o,lat,lon,height,now/15000L) {
                                value=withContext(Dispatchers.Default) {
                                    runCatching { sat.safeWindow(w,cfg.limits(),height,System.currentTimeMillis()) }.getOrNull()
                                }
                            }
                            Label(fmt.format(Instant.ofEpochMilli(w.start))+" – "+fmt.format(Instant.ofEpochMilli(w.end)).takeLast(8)+" · "+w.peak.f(1)+"°")
                            if(eligible!=null && trackProperties()) Key("INDI   /   SAT_TRACK",Modifier.fillMaxWidth(),enabled=free && online && now<(eligible?.end?:0L)) { confirm=eligible }
                        }
                        Label(tr("驱动支持 SAT_TRACK 且近期 TLE 满足限位时，才会出现跟踪按钮。","Tracking requires SAT_TRACK, recent TLE and an eligible pass."),dim,13,lines=4)
                        confirm?.let { w ->
                            AlertDialog(onDismissRequest={confirm=null},title={Text("SAT_TRACK · "+o.name)},
                                text={Text(fmt.format(Instant.ofEpochMilli(w.start))+" – "+fmt.format(Instant.ofEpochMilli(w.end))+"\n"+
                                    tr("核对主机 UTC、站点和全程机械空间。驱动可能高速转动，断线后仍可能继续。","Check UTC, site and full mechanical travel. High-speed motion may continue on link loss."))},
                                confirmButton={TextButton({ confirm=null;open=false;run("SAT"){ startPass(sat,w,height) } },enabled=free) { Text(tr("确认","Confirm")) }},
                                dismissButton={TextButton({confirm=null}) { Text(tr("取消","Cancel")) }})
                        }
                    } else Label(tr("星图跟随只改变显示。固定目标不会随时间更新。小天体使用二体轨道估算，远离历元时请先更新轨道。","Follow changes the chart only. Fixed targets do not update. Refresh old elements before using two-body estimates."),dim,lines=6)
                }
            }
        })
    }
}
