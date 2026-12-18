package sky.stratum

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.time.*
import java.time.format.DateTimeFormatter

fun validName(s:String) = s.isNotBlank() && s==s.trim() && s.length<=60 && s.none {it.isISOControl() || it in "/\\"}
fun localStamp(ms:Long,fmt:String="MM-dd HH:mm")=Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern(fmt))
internal fun Settings.presets(group:String)=prefs.all.keys.filter {it.startsWith("$group/")}.map {it.substringAfter("/")}.sorted()
@Composable internal fun Rig.ProfileKey(){
    var open by remember {mutableStateOf(false)}
    Key(tr("设备方案","Equipment")+"  /  "+cfg["profile"]+"  ›",Modifier.fillMaxWidth()){open=true}
    if(open)ProfileManager {open=false}
}
@Composable private fun Rig.ProfileManager(close:()->Unit){
    val c=cfg
    val names=c.names()
    var name by remember {mutableStateOf(c["profile"])}
    var selected by remember {mutableStateOf(names.firstOrNull().orEmpty())}
    var imported by remember {mutableStateOf<Map<String,String>?>(null)}
    var message by remember {mutableStateOf("")}
    var confirm by remember {mutableStateOf(false)}
    val free=!trying&&!online&&!busy&&!guiding&&!phd.connected
    val valid=validName(name)
    val data=imported?:c.snapshot(selected)
    val exporter=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri->
        if(uri!=null)scope.launch {
            message=withContext(Dispatchers.IO){
                runCatching {
                    val body=JSONObject().put("format","STRATUM-1").put("name",selected).put("values",JSONObject(data))
                    requireNotNull(app.contentResolver.openOutputStream(uri)).bufferedWriter().use {it.write(body.toString(2))}
                    tr("已导出","Exported")
                }.getOrElse {tr("导出失败","Export failed")}
            }
        }
    }
    val importer=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)scope.launch {
            val loaded=withContext(Dispatchers.IO){
                runCatching {
                    val raw=requireNotNull(app.contentResolver.openInputStream(uri)).bufferedReader().use {reader->
                        val buf=CharArray(65536)
                        var size=0
                        while(size<buf.size){ val n=reader.read(buf,size,buf.size-size);if(n<0)break;size+=n }
                        require(size<buf.size);String(buf,0,size)
                    }
                    val obj=JSONObject(raw)
                    require(obj.getString("format")=="STRATUM-1")
                    val values=obj.getJSONObject("values")
                    val map=c.profileKeys.associateWith { k->
                        when(k) {
                            "ditherPx" -> values.optString(k,DEFAULT_DITHER_PX)
                            "focusSlope","setupSeconds","flipSeconds","retrySolve","optimizeNight" -> values.optString(k,"")
                            else -> values.getString(k)
                        }.also {v->require(v.length<=1024 && v.none {it.isISOControl()})}
                    }
                    require(parseDitherPx(map.getValue("ditherPx")) != null)
                    require(map["port"]?.toIntOrNull() in 1..65535 && map["engine"] in listOf("PHD2","INTERNAL"))
                    require(map["upload"] in listOf("CLIENT","BOTH","LOCAL"))
                    obj.getString("name") to map
                }.getOrNull()
            }
            if(loaded!=null){
                name=loaded.first;imported=loaded.second
                message=tr("核对导入内容，另存后可手动载入","Review and save a copy before loading")
            }else message=tr("文件格式不正确","Invalid profile")
        }
    }
    fun save(){
        c.saveAs(name,imported?:c.profileKeys.associateWith {c[it]})
        if(imported==null)c["profile"]=name
        imported=null;selected=name;message=tr("已保存","Saved")+" · "+name
    }
    Sheet(tr("设备方案","Equipment profiles"),close){
        if(!free)Label(tr("离线且停止任务后才能载入或管理方案","Disconnect and stop tasks before changing profiles"),console.warning)
        if(names.isEmpty())Label(tr("还没有方案。填写名称，保存当前配置。","Enter a name to save the current setup."))
        names.forEach { id ->
            val time=c["used.$id"].toLongOrNull()?.let {localStamp(it)}?:""
            Key("$id   $time   "+c["p.$id.cam"],Modifier.fillMaxWidth(),id==selected&&imported==null){selected=id;name=id;imported=null;message=""}
        }
        if(data.isNotEmpty()){
            Section(tr("当前 → 所选","CURRENT → SELECTED"))
            listOf("host","port","cam","mount","guide","engine","lat","lon").forEach { k ->
                val old=c[k];val next=data[k].orEmpty()
                Label("$k   "+old.ifBlank{"—"}+"   →   "+next.ifBlank{"—"},if(old!=next)accent else white)
            }
            if(imported==null) Key(tr("载入所选方案","Load selected")+"  ·  $selected",Modifier.fillMaxWidth(),true,free && selected in names){
                if(selected in c.names()){
                    c["profile"]=selected
                    if(c.profile(false)){calibration=null;drift=emptyList();log(tr("已载入方案","Loaded")+" · "+selected);close()}
                }
            }
        }
        OutlinedTextField(name,{name=it},Modifier.fillMaxWidth(),singleLine=true,label={Text(tr("方案名称","Profile name"))})
        Key(if(imported==null)tr("保存当前设备配置","Save current setup") else tr("另存导入方案","Save imported profile"),Modifier.fillMaxWidth(),enabled=valid&&free){
            if(name in names)confirm=true else save()
        }
        if(imported==null&&selected in names) Line {
            val newName=valid&&name !in names && free
            Key(tr("复制","Duplicate"),Modifier.weight(1f),enabled=newName){c.saveAs(name,data);selected=name}
            Key(tr("重命名","Rename"),Modifier.weight(1f),enabled=newName){c.saveAs(name,data,selected);selected=name}
        }
        Label(tr("复制或重命名时先填写新名称。文件含设备地址和地点。","Enter a new name to copy or rename. Exports include addresses and site."),dim,lines=3)
        Line {
            Key(tr("导入","Import"),Modifier.weight(1f),enabled=free){ importer.launch(arrayOf("*/*")) }
            Key(tr("导出","Export"),Modifier.weight(1f),enabled=selected in names && imported==null){exporter.launch("STRATUM-$selected.json")}
        }
        Label(message,accent)
        if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text(tr("覆盖方案？","Overwrite profile?")+" "+name)},
            confirmButton={TextButton({confirm=false;save()},enabled=free){Text(tr("覆盖","Overwrite"))}},
            dismissButton={TextButton({confirm=false}){Text(tr("取消","Cancel"))}})
    }
}

@Composable internal fun Rig.Exposures(){
    val last=cfg["lastExp"]
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
        (listOf(last)+listOf("1","2","5","10","30","60","120","180","300")).filter(String::isNotBlank).distinct().forEach {v->
            Key(v+"s",hot=cfg["exp"]==v,enabled=!busy&&!guiding){cfg["exp"]=v}
        }
    }
}
@Composable internal fun Rig.NamedPresets(group:String,save:()->String,load:(String)->Unit){
    var name by remember {mutableStateOf("")}
    var names by remember {mutableStateOf(cfg.presets(group))}
    var feedback by remember {mutableStateOf("")}
    Line {
        OutlinedTextField(name,{name=it},Modifier.weight(1f),label={Text(tr("预设名称","Preset"))},singleLine=true)
        Key(tr("另存","Save"),enabled=validName(name)&&name !in names){
            feedback=runCatching {cfg["$group/$name"]=save();names=cfg.presets(group);name="";tr("已保存","Saved")}.getOrElse {it.message?:"!"}
        }
    }
    names.forEach {id->
        Line {
            val raw=cfg["$group/$id"]
            val title=if(group!="capture")id else runCatching {
                val saved=JSONObject(raw)
                val detail=when {
                    saved.optString("iso").isNotBlank()->"ISO "+saved.getString("iso")
                    saved.optString("gain").isNotBlank()->"Gain "+saved.getString("gain")
                    else->tr("沿用机身","Keep camera")
                }
                id+"  ·  "+saved.getString("exp")+" s × "+saved.getString("count")+"  ·  "+detail
            }.getOrDefault(id)
            Key(title,Modifier.weight(1f)){feedback=runCatching {load(raw);tr("已应用","Applied")+" · "+id}.getOrElse {it.message?:"!"}}
            Key(tr("移除","Remove")){cfg.batch(emptyMap(),setOf("$group/$id"));names=cfg.presets(group)}
        }
    }
    if(feedback.isNotBlank())Label(feedback,accent)
}

@Composable internal fun Rig.Templates(cfg:CaptureFields=this.cfg,target:Target=this.target){
    var open by remember {mutableStateOf(false)}
    Key(tr("拍摄模板","Capture templates")+"  ›",Modifier.fillMaxWidth(),enabled=!busy&&!guiding){open=true}
    if(!open)return
    Sheet(tr("应用到当前草稿","Apply to draft"),{open=false}){
        ExposureSensitivity(cfg)
        Label(tr("内置模板只改类型、曝光和张数，保留滤镜和感光度。切换类型会移除不兼容的条件。","Built-ins set type, time and count. Filter and sensitivity stay. Incompatible fields are cleared."),dim,lines=4)
        listOf(tr("星云","Nebula"),tr("星系","Galaxy"),tr("星团","Cluster"),tr("窄带","Narrowband"),tr("暗场","Dark"),tr("平场","Flat"),tr("偏置","Bias")).forEachIndexed {i,label->
            val exp=listOf("120","60","15","300","120","1","0.001")[i]
            val n=if(i<4)"20" else "30"
            Key("$label  ·  $exp s × $n   ·   "+sensitivityTitle(cfg),Modifier.fillMaxWidth()){
                cfg.applyBuiltin(listOf("LIGHT","LIGHT","LIGHT","LIGHT","DARK","FLAT","BIAS")[i],exp,n)
                open=false
            }
        }
        NamedPresets("capture",{cfg.capturePreset(target)}) {raw->
            cfg.loadCapturePreset(raw);open=false
        }
    }
}

@Composable internal fun Rig.QuickPlan(nav:(Int)->Unit){
    var open by remember {mutableStateOf(false)}
    val free=!guiding&&!busy
    Key(tr("为目标建序列","Create job")+"  ·  "+target.name,Modifier.fillMaxWidth(),true,free){queueEditor=null;open=true}
    if(open)Sheet(tr("拍摄草稿","Draft")+"  /  "+target.name,{open=false}){
        Templates()
        ExposureSensitivity()
        Exposures()
        PairFields("count",tr("张数","Frames"),"slot",tr("滤镜槽","Filter slot"))
        val row=runCatching {cfg.draft(target)}
        Label(row.getOrNull()?.recipe()?.summary()?:("! "+row.exceptionOrNull()?.message),lines=6)
        Key(tr("加入队列","Add to queue")+"  ·  "+cfg["exp"]+" s × "+cfg["count"],Modifier.fillMaxWidth(),true,free&&row.isSuccess){
            if(add()){cfg["planImage"]="0";open=false;nav(6)}
        }
        Key(tr("带入草稿 · 高级参数","Draft · advanced"),Modifier.fillMaxWidth()){open=false;editOpen=true;nav(6)}
    }
}

private val captureKeys=listOf("frameType","exp","count","slot","iso","gain","offset","temp","bin","roi","gap","flatADU","flatTol","skyFlat","darkFlat","transfer","encoding")

internal fun CaptureFields.capturePreset(target:Target):String {
    draft(target)
    return JSONObject(captureKeys.associateWith {get(it)}).toString()
}
internal fun CaptureFields.loadCapturePreset(raw:String){
    val j=JSONObject(raw)
    val changes=captureKeys.associateWith {j.optString(it,"")}.toMutableMap()
    Recipe(changes.filterKeys { it in fields }.filterValues {it.isNotBlank()})
    if(changes["frameType"]!="LIGHT")lightOnly.forEach {changes[it]=""}
    batch(changes)
}
