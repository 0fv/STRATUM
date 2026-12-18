package sky.stratum

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import java.util.Base64

// Keep a camera pair tied to its original server, mount and main instrument.
// The companion uses its own preconfigured settings and host-side storage.
internal fun CaptureFields.trainIdentity()=listOf("host","port","mount","cam","wheel","focus","rotator","guide","profile").joinToString("."){
    Base64.getUrlEncoder().withoutPadding().encodeToString(get(it).toByteArray())
}
internal fun CaptureFields.cameraPair(device:String)=trainIdentity()+"."+Base64.getUrlEncoder().withoutPadding().encodeToString(device.toByteArray())
internal fun String.companionName()=Base64.getUrlDecoder().decode(substringAfterLast('.')).decodeToString()

internal fun Rig.pairedDevice(s:Step):String? {
    val text=s.recipe()["pair"].ifBlank {return null}
    val device=text.companionName()
    require(s.recipe().light && text==cfg.cameraPair(device) && device.isNotBlank() && device!=cam && device!=cfg["guide"]){"INDI · "+tr("光路不匹配","Train mismatch")}
    require(!cfg.yes("guideAbort")||!s.enabled(cfg,"autoGuide")){tr("双机请关闭超差中止重拍","Disable guide abort for dual capture")}
    fun requireMode(name:String,key:String){
        val p=prop(device,name)
        require(!p.writeOnly&&p.state in setOf("Idle","Ok")&&p.on(key)&&p.fields.values.count {it=="On"}==1){"$device · $key"}
    }
    requireMode("UPLOAD_MODE","UPLOAD_LOCAL")
    requireMode("CCD_FRAME_TYPE","FRAME_LIGHT")
    val exp=prop(device,"CCD_EXPOSURE")
    require(exp.writable && !exp.writeOnly && exp.state in setOf("Idle","Ok") &&
        "CCD_EXPOSURE_VALUE" in exp.fields && exp.numbers["CCD_EXPOSURE_VALUE"]?.accepts(s.seconds.toString())!=false){"$device · CCD_EXPOSURE"}
    return device
}

@Composable internal fun Rig.PairKey(s:Step,enabled:Boolean){
    val r=s.recipe()
    if(!r.light)return
    val pair=r["pair"]
    val devices=props.filter {it.name=="CCD_EXPOSURE" && it.device!=cam && it.device!=cfg["guide"]}.map {it.device}.distinct()
    if(devices.isEmpty()&&pair.isBlank())return
    var show by remember {mutableStateOf(false)}
    val available=enabled&&!s.pending&&s.done==0
    Key(if(pair.isNotBlank())"Ⅱ · "+pair.companionName() else tr("双机同步曝光","Pair cameras"),Modifier.fillMaxWidth(),pair.isNotBlank(),available){show=true}
    if(show)Sheet(tr("双机同步曝光","Concurrent capture"),{show=false}){
        Label(tr("每张亮场同时向两台相机发送相同时长的曝光。副机须设 LIGHT 和 LOCAL，使用独立目录，沿用其当前滤镜与增益。先确认副机不在导星或其他任务中。","Both cameras receive the same duration. Preconfigure the companion for LIGHT and LOCAL with a separate folder. It retains its filter and gain. Check it is free and is not guiding."),lines=9)
        Label(tr("仅主机回传图像。两机回报成功后才计数。中断时必须核对两端文件。双机行不支持导出。","Only the primary transfers images. Both must acknowledge. Review both destinations after interruptions. Paired rows cannot be exported."),console.warning,lines=7)
        fun bind(pair:String){
            val settings=if(pair.isBlank())r.values-"pair" else r.values+("pair" to pair)
            val row=s.copy(settings=Recipe(settings).pack())
            queue {edit(row)}
            show=false
        }
        Key(tr("仅主机","Primary only"),enabled=available){bind("")}
        for(name in devices){
            val binding=cfg.cameraPair(name)
            val test=runCatching{pairedDevice(s.copy(settings=Recipe(r.values+("pair" to binding)).pack()))}
            Key(cam+" + "+name,Modifier.fillMaxWidth(),pair==binding,available&&test.isSuccess){bind(binding)}
            test.exceptionOrNull()?.let {Label(it.message.orEmpty(),lines=3)}
        }
    }
}
