package sky.stratum

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

data class StationMode(val roof:Boolean=false,val cover:Boolean=false,val flats:Boolean=false) {
    val active get()=roof || cover || flats
    fun describe()=listOfNotNull(if(roof)"DOME" else null,if(cover)"CAP" else null,if(flats)"FLAT" else null).joinToString(" + ")
}

data class StationCommand(val device:String,val property:String,val key:String) {
    fun setting()=Setting(property,mapOf(key to "On"))
}

// Determine the exact commands before any movements. Modes are armed only
// in memory for the current connection and consumed on the next plan run.
class Observatory(val mode:StationMode,val dome:String,val cover:String,val lamp:String) {
    val opening=buildList {
        if(lamp.isNotBlank())add(StationCommand(lamp,"FLAT_LIGHT_CONTROL","FLAT_LIGHT_OFF"))
        if(mode.roof) {
            add(StationCommand(dome,"DOME_PARK","UNPARK"))
            add(StationCommand(dome,"DOME_SHUTTER","SHUTTER_OPEN"))
        }
        if(mode.cover)add(StationCommand(cover,"CAP_PARK",if(mode.flats)"PARK" else "UNPARK"))
        if(mode.flats)add(StationCommand(lamp,"FLAT_LIGHT_CONTROL","FLAT_LIGHT_ON"))
    }
    val closing=buildList {
        if(lamp.isNotBlank())add(StationCommand(lamp,"FLAT_LIGHT_CONTROL","FLAT_LIGHT_OFF"))
        if(mode.cover)add(StationCommand(cover,"CAP_PARK","PARK"))
        if(mode.roof) {
            add(StationCommand(dome,"DOME_SHUTTER","SHUTTER_CLOSE"))
            add(StationCommand(dome,"DOME_PARK","PARK"))
        }
    }
    fun validate(rows:List<Step>,go:Boolean,park:Boolean,unpark:Boolean,weather:String) {
        if(mode.flats) {
            require(!mode.roof && mode.cover && lamp.isNotEmpty() && rows.all { it.recipe().frame=="FLAT" }) { "FLAT + CAP only" }
        } else {
            require(go && park && unpark && rows.all { it.recipe().light }) { "LIGHT + GoTo + UNPARK + PARK" }
        }
        if(mode.roof)require(weather.isNotBlank()) { "DOME · WEATHER" }
        require((opening+closing).all { it.device.isNotBlank() }) { "DOME / CAP / FLAT" }
    }
}

private fun Rig.confirmStationPark() {
    val p=prop(mount,"TELESCOPE_PARK")
    check(p.state=="Ok" && p.on("PARK")) { "Station · PARK ?" }
    check(prop(cam,"CCD_EXPOSURE").state !in setOf("Busy","Alert")) { "CCD ?" }
}

fun Rig.stationPreflight(mode:StationMode,rows:List<Step>,go:Boolean):Observatory? {
    if(!mode.active)return null
    val station=Observatory(mode,cfg["dome"],cfg["cover"],cfg["lamp"])
    station.validate(rows,go,cfg.yes("park"),cfg.yes("unpark"),cfg["weather"])
    confirmStationPark()
    for(action in station.opening+station.closing)
        action.setting().validate(prop(action.device,action.property))
    return station
}

suspend fun Rig.sequenceStation(actions:List<StationCommand>,opening:Boolean) {
    val link=conn()
    for(a in actions) {
        currentCoroutineContext().ensureActive()
        check(link===conn() && !guiding)
        if(opening)assertWeather()
        confirmStationPark()
        log(a.device+" · "+a.key)
        applyChecked(a.device,a.setting(),240000)
        check(a.setting().matches(prop(a.device,a.property))) { a.key }
    }
}

fun Rig.stationStatus(station:Observatory):String? {
    for(action in station.opening.distinctByLast()) {
        val p=conn().props[action.device+"/"+action.property]?:return action.property+" ?"
        if(!action.setting().matches(p))return action.property+" · "+p.state
    }
    return null
}
private fun List<StationCommand>.distinctByLast()=asReversed().distinctBy { it.device to it.property }

@Composable
fun Rig.StationKey() {
    var open by remember { mutableStateOf(false) }
    val selected=stationMode
    Key(tr("观测站联动","Observatory")+"  /  "+selected.describe().ifBlank { "OFF" }+"   ›",
        Modifier.fillMaxWidth(),selected.active,!busy && !guiding) { open=true }
    if(!open)return
    var mode by remember { mutableStateOf(selected) }
    val free=online && !busy && !guiding
    Sheet(tr("单次计划授权","Arm for one run"),{open=false}) {
        Columns({
            Section(tr("设备","DEVICES"))
            Pick("weather",tr("天气","Weather"),props.filter { it.name=="WEATHER_STATUS" }.map { it.device })
            Pick("dome",tr("圆顶","Dome"),props.filter { it.name=="DOME_SHUTTER" }.map { it.device })
            Pick("cover",tr("镜盖","Cover"),props.filter { it.name=="CAP_PARK" }.map { it.device })
            Pick("lamp",tr("平场板","Lamp"),props.filter { it.name=="FLAT_LIGHT_CONTROL" }.map { it.device })
            Label(tr("亮场须启用自动指向、解除停放与结束停放。开始前须已停放。圆顶需天气设备。","Lights require GoTo, unpark and park at end. Start parked. A dome needs a weather driver."),dim,lines=5)
        },{
            Section(tr("下一次执行","NEXT RUN"))
            Line {
                Key(tr("圆顶","Dome"),Modifier.weight(1f),mode.roof,free && !mode.flats) { mode=mode.copy(roof=!mode.roof) }
                Key(tr("镜盖","Cover"),Modifier.weight(1f),mode.cover,free && !mode.flats) { mode=mode.copy(cover=!mode.cover) }
                Key(tr("仅平场","Flats"),Modifier.weight(1f),mode.flats,free) { mode=if(mode.flats)StationMode() else StationMode(cover=true,flats=true) }
            }
            val check=runCatching { stationPreflight(mode,steps.filter { it.remaining() },cfg.yes("goto")) }
            check.getOrNull()?.let {
                Label(it.opening.joinToString(" → ") { a->a.key },console.good,lines=5)
                Label(tr("正常结束","Finish")+"  /  "+it.closing.joinToString(" → ") { a->a.key },accent,lines=5)
            }
            if(check.isFailure)Label("! "+check.exceptionOrNull()?.message,console.warning,lines=3)
            Label(tr("现场核对开合空间和驱动停放策略。中断或告警不会强行关顶，需立即人工接管。","Verify clearance and driver park policy on site. Interruptions or alarms require manual intervention. No forced roof closure."),console.warning,lines=6)
            Line {
                Key(tr("解除授权","Disarm"),Modifier.weight(1f)) { stationMode=StationMode();open=false }
                Key(tr("仅本次","Arm once"),Modifier.weight(1f),true,free && mode.active && check.isSuccess) {
                    stationMode=mode;open=false
                }
            }
        })
    }
}
