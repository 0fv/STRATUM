package sky.stratum

import android.net.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import java.time.*
import kotlin.math.*

internal data class Check(val title:String,val detail:String,val ok:Boolean,val page:Int,val alerts:List<String> = emptyList())
internal fun Rig.checks():List<Check> = buildList {
    fun row(title:String,detail:String,ok:Boolean,page:Int){add(Check(title,detail,ok,page))}
    val network=app.getSystemService(ConnectivityManager::class.java)
    val cap=network.getNetworkCapabilities(network.activeNetwork)
    val link=when{
        cap==null->tr("无网络","Offline")
        cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)->"Wi-Fi"
        cap.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)->"LAN"
        else->tr("其他网络","Other network")
    }
    row("INDI · "+link,cfg["host"]+":"+cfg["port"],online,0)
    fun device(key:String,label:String){
        val d=cfg[key]
        val status=deviceStatus(online,props.filter {it.device==d})
        val linkLabel=connectionLabel(status)
        val activity=if(status.working)tr(" · 工作中"," · Busy") else ""
        val alerts=buildList {
            if(status.connectionAlert)add(tr("连接告警","Link alert")+" · CONNECTION")
            for(name in status.propertyAlerts)add(tr("属性告警","Property alert")+" · "+name)
        }
        add(Check(label,d.ifBlank {tr("未分配","Unassigned")}+" · "+linkLabel+activity,
            status.connected && !status.connectionAlert && !status.switching,0,alerts))
    }
    device("cam",tr("主相机","Camera"))
    device("mount",tr("赤道仪","Mount"))
    if(external) row("PHD2",phd.state,phd.connected,5)
    else if(head)row("CCD2",cam,get(cam,"GUIDER_EXPOSURE")!=null,5)
    else device("guide",tr("导星相机","Guider"))
    device("focus",tr("调焦器","Focuser"))
    val calibrated=if(external)phd.connected && phd.calibrated && !phd.needsReview else calibration!=null
    val active=startBlock()==PlanBlock.GUIDING || guiding
    row(tr("导星状态","Guide status"),when {
        external && phd.needsReview -> tr("待核对","Verify")
        active -> tr("运行中 · 计划前先停止","Active · stop before plan")
        calibrated -> tr("已校准","Calibrated")
        else -> tr("待检查","Check")
    },!active && calibrated,5)
    val site=runCatching {cfg.limits()}.getOrNull()
    row(tr("地点","Site"),site?.let {it.lat.f(3)+" / "+it.lon.f(3)}?:"—",site!=null,8)
    val auto=android.provider.Settings.Global.getInt(app.contentResolver,"auto_time",0)==1
    row(tr("系统时间","Clock"),localStamp(System.currentTimeMillis())+" "+ZoneId.systemDefault().id+if(auto)" · AUTO" else " · MANUAL",auto,8)
    row(tr("焦距","Focal length"),cfg["mainFocal"]+" mm",(cfg["mainFocal"].toDoubleOrNull()?:0.0)>0,8)
    row(tr("离线索引","Index"),indexes.ready.size.toString(),indexes.ready.isNotEmpty(),8)
    val space=dir.usableSpace
    val frames=steps.filter {it.remaining()}
    val bytes=frames.sumOf { ((it.planned()?:it.passEnd())-it.done).toDouble() }*
        (cfg["width"].toDoubleOrNull()?:0.0)*(cfg["height"].toDoubleOrNull()?:0.0)*2
    row(tr("本机空间","Local disk"),(space/1e9).f(1)+" GB · "+tr("16 位估算","16-bit est.")+" "+(bytes/1e9).f(2)+" GB",space>bytes+134217728,8)
    if(cfg["weather"].isNotBlank()){
        val w=get(cfg["weather"],"WEATHER_STATUS")?.state
        row(tr("天气","Weather"),w?:"—",w=="Ok" && runCatching {weatherIssue()==null}.getOrDefault(false),0)
    }
    if(frames.isNotEmpty())row(tr("待核对曝光","Unverified"),frames.count {it.pending}.toString(),frames.none {it.pending},6)
}

@Composable internal fun Rig.CheckKey(nav:(Int)->Unit){
    var open by remember {mutableStateOf(false)}
    Key(tr("开拍检查","Preflight")+"  ›",Modifier.fillMaxWidth(),true){open=true}
    if(open)Sheet(tr("开拍检查","Preflight"),{open=false}){
        Label(tr("按本次任务核对。选配设备无需全部在线。时钟只检查自动设置，存储按本机单色未压缩估算。","Check required equipment. Auto time is not a clock accuracy test. Local disk estimate assumes mono."),dim,lines=4)
        AlertPreflight()
        checks().forEach { check->
            Key((if(check.ok)"✓ " else "· ")+check.title+"    /    "+check.detail+"  ›",Modifier.fillMaxWidth()){open=false;nav(check.page)}
            check.alerts.forEach { Label(it,console.warning) }
        }
        startBlock()?.let { Label(startHint(it),console.warning,14,lines=4) }
        val jobs=steps.filter {it.remaining()}
        if(jobs.map{it.lighting()}.distinct().size>1)Label(tr("任务需要不同照明，切换前会暂停并要求再次确认。","The plan will pause before a lighting change."),console.warning,lines=4)
        if(jobs.any{it.recipe().light} && !cfg.yes("reviewLegacyEkos324")){
            Label(tr("若队列来自 0.32.3 或更早版导入的 Ekos，请核对每行抖动和导星、重对焦限制。已丢失的值需对照原 ESQ 恢复。","For Ekos queues imported in 0.32.3 or earlier, verify dither, guide and refocus limits against the original ESQ."),console.warning,lines=5)
            Key(tr("不再提示","Dismiss reminder")){cfg["reviewLegacyEkos324"]="1"}
        }
        if(online&&!busy&&jobs.isNotEmpty()){
            val problem=runCatching {validatePlan(jobs)}.exceptionOrNull()
            if(problem!=null)Label(tr("计划未通过","Plan blocked")+" · "+problem.message,console.warning,lines=5)
            for(s in jobs){
                val message=runCatching {
                    preflight(s)
                    s.eligible(cfg,System.currentTimeMillis())?:if(problem==null)"✓" else "—"
                }.getOrElse {"! "+it.message}
                Label(s.name+" · "+message,if(message=="✓")console.good else console.warning,lines=4)
            }
        }
        if(photos.tree!=null){
            val folder by produceState("…",photos.tree){value=withContext(Dispatchers.IO){
                runCatching {photos.checkFolder(requireNotNull(photos.tree));"✓ "+photos.title()}.getOrElse {tr("请重新授权图片目录","Reauthorize photo folder")}
            }}
            Label(folder)
        }
    }
}
@Composable internal fun Rig.FieldOptions(){
    Section(tr("野外操作","FIELD CONTROLS"))
    Toggle("outdoor",tr("大按钮与大字","Larger text & buttons"))
    val density=cfg["fieldScale"].toFloatOrNull()?:1.14f
    if(cfg.yes("outdoor")){
        Label(tr("界面缩放","UI scale")+"  "+(density*100).roundToInt()+"%")
        Line {for(n in listOf(108,114,122)) Key("$n%",Modifier.weight(1f),abs(density-n/100f)<.001){cfg["fieldScale"]=(n/100f).toString()}}
    }
    Label(tr("夜视红光亮度","Night red brightness"))
    Slider(cfg["redLevel"].toFloatOrNull()?:1f,{cfg["redLevel"]=it.toString()},valueRange=.35f..1f)
    AlertOptions()
}
@Composable internal fun Rig.FieldShortcuts(names:List<String>,page:Int,nav:(Int)->Unit){
    var show by remember {mutableStateOf(false)}
    Key("★"){show=true}
    if(show)Sheet(tr("常用功能","Shortcuts"),{show=false}){
        val favorites=cfg["favorites"].split(",").mapNotNull {it.toIntOrNull()}.toSet()
        Toggle("outdoor",tr("野外大字模式","Field mode"))
        CheckKey {show=false;nav(it)}
        SimulatorKey()
        names.indices.sortedByDescending {it in favorites}.forEach {i->
            Line {
                Key(names[i],Modifier.weight(1f),i==page){show=false;nav(i)}
                Key(if(i in favorites)tr("取消收藏","Unpin") else tr("收藏","Pin")){
                    cfg["favorites"]=(if(i in favorites)favorites-i else favorites+i).joinToString(",")
                }
            }
        }
    }
}

@Composable internal fun Rig.TopMetrics(){
    var disk by remember {mutableStateOf("")}
    LaunchedEffect(Unit){while(true){disk=(dir.usableSpace/1e9).f(1)+" GB";delay(15000)}}
    val t=get(cam,"CCD_TEMPERATURE")?.fields?.get("CCD_TEMPERATURE_VALUE")?.toDoubleOrNull()
    val p=get(cam,"CCD_EXPOSURE")?.takeIf {it.state=="Busy"}
    val scale=if(external)phd.scale else guideScale
    val rms=if(guiding&&drift.isNotEmpty()) sqrt(drift.takeLast(100).map {it.len*it.len}.average()) else null
    val v=if(rms==null)"—" else if(scale>0)(scale*rms).f()+"″" else rms.f()+"px"
    var previous by remember(cam){mutableStateOf<Prop?>(null)}
    var left by remember(cam){mutableStateOf<Double?>(null)}
    LaunchedEffect(p?.rev){
        left=remainingSeconds(previous,p,System.nanoTime());previous=p
        if(left!=null){delay(3000);left=null}
    }
    val remaining=left?.let {it.f(1)+" s"}?:if(p!=null)"…" else "—"
    Label("CCD "+(t?.f(1)?:"—")+"°C    RMS $v    $disk    EXP $remaining",white,14)
}
@Composable internal fun Rig.GettingStarted(nav:(Int)->Unit,wizard:()->Unit){
    val cameraReady=online && get(cam,"CCD_EXPOSURE")!=null
    val pending=steps.count{it.pending}
    var show by remember{mutableStateOf(false)}
    var process by remember{mutableStateOf(false)}
    val action=when{
        pending>0 -> tr("核对 $pending 次曝光","Review $pending exposures")
        !online -> tr("连接设备","Connect equipment")
        !cameraReady -> tr("选择主相机","Choose a camera")
        else -> tr("试拍一张","Take a test shot")
    }
    Column(Modifier.fillMaxWidth().background(Ink).border(1.dp,Edge).padding(10.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp)){
        Line {
            Label(tr("新手入门","Getting started"),white,18,Modifier.weight(1f),true)
            Label(if(pending>0)tr("待核对","Review") else if(cameraReady)tr("相机已连接","Camera connected") else tr("从这里开始","Start here"),accent,13)
        }
        Line{
            Key(action+"  ›",Modifier.weight(1f),true){process=false;show=true}
            Key(tr("已有照片","Use photos")+"  ›",Modifier.weight(1f)){process=true;show=true}
        }
    }
    if(!show)return
    Sheet(tr("新手入门","Getting started"),{show=false}){
        Line{
            Key(tr("现场拍摄","Capture"),Modifier.weight(1f),!process){process=false}
            Key(tr("已有照片","Use photos"),Modifier.weight(1f),process){process=true}
        }
        fun open(page:Int){show=false;nav(page)}
        @Composable fun step(number:String,title:String,hint:String,hot:Boolean=false,enabled:Boolean=true,click:()->Unit){
            Column(Modifier.fillMaxWidth().background(Ink).border(1.dp,if(hot)accent else Edge).padding(12.dp),
                verticalArrangement=Arrangement.spacedBy(7.dp)){
                Label(hint,if(hot)white else dim,15,lines=6)
                Key("$number   $title  ›",Modifier.fillMaxWidth(),hot,enabled,click=click)
            }
        }
        if(process){
            step("01",tr("导入照片","Import photos"),tr("不用连接设备。选择 FITS 或相机 RAW 原片，保留原始文件。","No equipment needed. Choose FITS or camera RAW frames. Keep the originals."),true,!busy&&!guiding){
                wall.tools="import";open(7)
            }
            step("02",tr("选择亮场","Select lights"),tr("亮场就是拍到目标的照片。选中同一目标的亮场，再点「处理 → 深空处理」。","Select exposures of the same target, then choose Process → Deep sky.")){
                wall.tools="";wall.open=false;open(7)
            }
            step("03",tr("查看校准库","Review calibration"),tr("暗场减去热噪声，平场修正暗角和灰尘。可先在工程里查看匹配结果，再点「一键出片」。","Darks reduce thermal patterns. Flats correct vignetting and dust. Review matches before Auto process.")){
                wall.deskTab=0;open(9)
            }
        }else{
            if(pending>0)Key(action,Modifier.fillMaxWidth(),true){open(6)}
            step("01",tr("前往设备","Open Rig"),when{
                !online->tr("让手机或平板和 INDI 主机连上同一网络，在设备页填主机地址和端口，点「连接 INDI」。","Join the same network as the INDI server. Enter its address and port in Rig, then tap Connect INDI.")
                !cameraReady->tr("主机已连接。连接相机，在设备页指定主相机。","Server connected. Connect your camera and assign it as the main camera.")
                else->tr("主相机已连接","Camera connected")+" · "+cam
            },!cameraReady){open(0)}
            step("02",tr("极轴与对焦向导","Polar and focus wizard"),tr("架设赤道仪时，按提示对准极轴并检查星点。已完成可跳过。","Align the mount and focus on stars. Skip this if already set up."),false,!busy&&!guiding){show=false;wizard()}
            step("03",tr("前往拍摄","Open Capture"),tr("先设较短的曝光时间，点「曝光」试拍，确认星点清晰、图片能保存。","Set a short exposure and tap Shoot. Check focus and confirm the file was saved."),cameraReady&&pending==0){open(1)}
            step("04",tr("选择目标","Choose target"),tr("在目标页找天体，点「为目标建序列」，设置曝光和张数。加入队列后到计划页核对并执行。","Find an object, choose Create job and set duration and count. Review the queue in Plan before starting.")){open(2)}
        }
        Label(tr("这里只导航，不会自动曝光或移动设备。","These shortcuts never start an exposure or move equipment."),dim,lines=3)
    }
}

@Composable internal fun Rig.Home(nav:(Int)->Unit,wizard:()->Unit){
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
        val last=cfg.names().firstOrNull()
        Line {
            Label(tr("观测准备","Session setup"),white,23,Modifier.weight(1f),true)
            Label(localStamp(System.currentTimeMillis(),"yyyy-MM-dd"),dim)
        }
        GettingStarted(nav,wizard)
        ProfileKey()
        last?.let {Label(tr("最近使用","Recent")+"  ·  "+it+"    "+cfg["p.$it.cam"],dim)}
        val rows=checks()
        rows.take(6).forEach {row->
            Line {
                Label(row.title,dim,15,Modifier.weight(.38f))
                Column(Modifier.weight(.62f)) {
                    Label((if(row.ok)"✓  " else "·  ")+row.detail,if(row.ok)console.good else white,15)
                    row.alerts.forEach { Label(it,console.warning) }
                }
            }
        }
        Line {
            Box(Modifier.weight(1f)){CheckKey(nav)}
            Key(tr("极轴与对焦","Field wizard"),Modifier.weight(1f),enabled=!busy&&!guiding){wizard()}
        }
        Key(tr("查看并继续计划","Review plan")+"   /   "+steps.count {it.remaining()},Modifier.fillMaxWidth()){cfg["planImage"]="0";nav(6)}
        SimulatorKey()
        NightConditions()
    }
}

internal fun Rig.issue(page:Int):String? {
    if(page !in listOf(1,3,4,5,6))return null
    if(!online)return tr("INDI 离线 · 去连接","INDI offline · connect")
    if(page!=5&&get(cam,"CCD_EXPOSURE")==null)return tr("分配并连接主相机","Assign and connect camera")
    if(page==3&&get(cfg["focus"],"ABS_FOCUS_POSITION")==null)return tr("自动对焦需绝对调焦器","Autofocus needs absolute focuser")
    if(page==5&&!external&&get(guider,guidePrefix+"_EXPOSURE")==null)return tr("请连接导星相机","Connect the guide camera")
    if(page in listOf(4,5)&&mount.isBlank())return tr("请分配赤道仪","Assign a mount")
    if(page==5&&!external&&calibration==null)return tr("请先双轴校准","Calibrate both axes")
    if(page==4&&indexes.ready.isEmpty())return tr("自动三拍需离线索引","Install indexes for auto polar")
    return null
}
