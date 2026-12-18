package sky.stratum

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType

private val commonIso=listOf("100","160","200","400","800","1600","3200","6400","12800")
private fun Rig.sensor(key:String):Prop? = sensitivityProp(cam,key){id->props.firstOrNull {it.key==id}}
private fun Rig.sensitivityKey(cfg:CaptureFields) = when {
    cfg["iso"].isNotBlank()->"iso"
    cfg["gain"].isNotBlank()->"gain"
    sensor("iso")==null && sensor("gain")!=null -> "gain"
    else -> "iso"
}

internal fun Rig.sensitivityTitle(cfg:CaptureFields=this.cfg):String {
    val k=sensitivityKey(cfg)
    val name=if(k=="iso")"ISO" else "Gain"
    val value=cfg[k].trim().ifBlank {tr("沿用","Keep")}
    return "$name  $value"
}

@Composable internal fun Rig.ExposureSensitivity(cfg:CaptureFields=this.cfg){
    var open by remember {mutableStateOf(false)}
    val k=sensitivityKey(cfg)
    val p=sensor(k)
    val raw=cfg[k].trim()
    val current=p?.sensitivityValue(k)
    val unsupported=online && raw.isNotEmpty() && runCatching {
        val prop=requireNotNull(p)
        val setting=prop.sensitivitySetting(k,raw)
        if(!setting.matches(prop))setting.validate(prop)
    }.isFailure
    Line {
        Field("exp",tr("曝光 · 秒","Exposure · s"),Modifier.weight(1f),cfg=cfg)
        Key(sensitivityTitle(cfg)+"  ▾",Modifier.weight(1.12f),hot=raw.isNotEmpty(),enabled=!busy&&!guiding){open=true}
    }
    val title=if(k=="iso")"ISO" else "Gain"
    val hint=when {
        !online -> tr("离线可预设，连接主相机后核对档位","Offline draft · verify after connecting")
        cam.isBlank() -> tr("请先分配主相机","Assign the main camera")
        p==null -> tr("驱动未提供 $title，请沿用机身设置","No $title control. Keep camera value.")
        unsupported -> tr("$title $raw 不可用，请重选或沿用机身","$title $raw unavailable. Choose again or keep camera value.")
        !p.editable -> tr("只读","Read only")+" · $title "+(current?:"—")
        else -> tr("当前","Current")+" $title "+(current?:"—")+if(raw.isNotEmpty()&&raw!=current)tr("  →  $raw · 拍摄时应用","  →  $raw at capture") else ""
    }
    Label(hint,if(unsupported)console.warning else dim,13,lines=2)
    if(open)SensitivityPicker(k,cfg){open=false}
}

@Composable private fun Rig.SensitivityPicker(initial:String,cfg:CaptureFields,close:()->Unit){
    var mode by remember {mutableStateOf(initial)}
    val iso=sensor("iso")
    val gain=sensor("gain")
    val p=if(mode=="iso")iso else gain
    val name=if(mode=="iso")"ISO" else "Gain"
    val free=!busy&&!guiding
    val editable=free && (!online || p?.let {it.editable&&!it.writeOnly}==true)
    val current=p?.sensitivityValue(mode)
    val spec=p?.numbers?.get(p.controlField(mode))
    val switch=p?.kind=="Switch"
    val options=when{
        switch -> p.isoOptions().keys.sortedBy {it.toIntOrNull()?:0}
        mode=="gain" -> emptyList()
        else -> commonIso.filter { spec?.accepts(it)!=false }
    }
    fun choose(v:String){
        cfg.batch(mapOf("iso" to if(mode=="iso")v else "", "gain" to if(mode=="gain")v else ""))
        close()
    }
    Sheet(tr("感光度与增益","Sensitivity and gain"),close){
        if(!online || iso!=null && gain!=null || initial=="iso"&&gain!=null || initial=="gain"&&iso!=null){
            Line {
                Key(tr("感光度 ISO","ISO"),Modifier.weight(1f),mode=="iso"){mode="iso"}
                Key(tr("增益 Gain","Gain"),Modifier.weight(1f),mode=="gain"){mode="gain"}
            }
        }
        Key(tr("沿用相机当前值","Keep camera setting")+(current?.let {" · $name $it"}?:""),
            Modifier.fillMaxWidth(),cfg["iso"].isBlank()&&cfg["gain"].isBlank(),free){choose("")}
        Label(when {
            !online -> tr("离线预设。连接后将核对驱动实际支持的档位。","Offline preset. Check available values when connected.")
            p==null -> tr("主相机未提供 $name，请在机身设置或检查驱动。","No $name control. Check camera or driver.")
            !editable -> tr("暂不可写入，检查相机状态及驱动权限。","Cannot write now. Check camera and driver.")
            switch && options.isEmpty() -> tr("无法识别驱动档位，请使用设备页的 INDI 属性。","Unknown values. Use INDI properties.")
            else -> tr("拍摄时写入并核对。选择沿用时不改相机参数。","Applied and verified at capture. Keep leaves the camera unchanged.")
        },dim,lines=4)
        if(editable){
            for(row in options.chunked(3))Line {
                row.forEach {v->
                    Key(if(v=="AUTO")tr("自动 ISO","Auto ISO") else "$name $v",Modifier.weight(1f),cfg[mode]==v){choose(v)}
                }
                repeat(3-row.size){Spacer(Modifier.weight(1f))}
            }
            if(!switch){
                var value by remember(mode){mutableStateOf(cfg[mode].trim().takeUnless {it=="AUTO"}.orEmpty())}
                val valid=if(mode=="iso")validIso(value)&&value!="AUTO" else value.toDoubleOrNull()?.let {it.isFinite()&&kotlin.math.abs(it)<1e8&&value.length<=25}==true
                val ok=valid && spec?.accepts(value)!=false
                Line {
                    OutlinedTextField(value,{value=it.trim()},Modifier.weight(1f),label={Text(name)},
                        keyboardOptions=KeyboardOptions(keyboardType=if(mode=="iso")KeyboardType.Number else KeyboardType.Decimal),
                        singleLine=true,isError=value.isNotEmpty()&&!ok)
                    Key(tr("使用","Set"),hot=true,enabled=ok){choose(value)}
                }
                if(spec!=null && spec.min.isNotBlank()&&spec.max.isNotBlank())Label(name+"  "+spec.min+" – "+spec.max,dim)
            }
        }
    }
}
