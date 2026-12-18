package sky.stratum

// Store photographic values, never the driver's switch index (e.g. ISO3).
internal fun validIso(raw:String) = raw=="AUTO" ||
    (raw.matches(Regex("[1-9][0-9]{0,8}")) && raw.toIntOrNull()!=null)

private fun isoLabel(label:String):String? {
    val text=label.trim().uppercase().replace(Regex("^ISO[ _:-]*"),"")
    if(text=="AUTO" || text=="自动")return "AUTO"
    return text.removeSuffix(".0").takeIf(::validIso)
}

internal fun Prop.isoOptions():Map<String,String> {
    if(kind!="Switch")return emptyMap()
    // Some drivers use unlabelled ISO0, ISO1, ... ISO10. These are not ISO values.
    val indexed=fields.keys.any {it.matches(Regex("(?i)(ISO[ _:-]*)?[0-9]")) && labels[it].orEmpty().let { v->v.isBlank() || v.equals(it,true) }}
    val choices=fields.keys.mapNotNull { key ->
        val label=labels[key].orEmpty().trim()
        val v=when {
            label.isNotBlank() && !label.equals(key,true) -> isoLabel(label)
            isoLabel(key)=="AUTO" -> "AUTO"
            !indexed && key.matches(Regex("(?i)(ISO[ _:-]*)?[1-9][0-9]{1,8}")) -> isoLabel(key)
            else -> null
        }
        v?.let { it to key }
    }
    return choices.groupBy({it.first},{it.second}).mapNotNull { (v,keys)->
        keys.singleOrNull()?.let {v to it}
    }.toMap()
}

internal fun Prop.controlField(parameter:String):String? =
    fields.keys.firstOrNull {it.equals(parameter,true)||it.equals("CCD_"+parameter,true)}
        ?: fields.keys.singleOrNull()?.takeIf { name.equals("CCD_"+parameter,true)||name.equals(parameter,true) }

internal fun sensitivityProp(device:String,key:String,get:(String)->Prop?):Prop? {
    for(name in listOf("CCD_"+key.uppercase(),key.uppercase(),"CCD_CONTROLS")){
        val p=get("$device/$name")?:continue
        if(key=="iso" && name!="CCD_CONTROLS" && p.kind=="Switch")return p
        if((p.kind=="Number" || key=="iso" && p.kind=="Text") && p.controlField(key)!=null)return p
    }
    return null
}

internal fun Prop.sensitivityValue(key:String):String? {
    if(writeOnly)return null
    if(kind=="Switch")return isoOptions().entries.singleOrNull {on(it.value)}?.key
    val raw=fields[controlField(key)]?:return null
    return if(kind=="Number")raw.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString() else raw
}

internal fun Prop.sensitivitySetting(key:String,value:String):Setting {
    val desc=key.uppercase()+" "+value
    if(key=="iso")require(validIso(value)){ desc }
    if(kind=="Switch"){
        val field=requireNotNull(isoOptions()[value]) { "$desc · $name ?" }
        return Setting(name,mapOf(field to "On"))
    }
    val field=requireNotNull(controlField(key)){desc}
    require(kind=="Number" || (key=="iso" && kind=="Text" && value!="AUTO")) {desc}
    if(kind=="Number") require((numbers[field]?:NumberSpec()).accepts(value)){ "$desc · $name" }
    return Setting(name,mapOf(field to value))
}

internal fun sensitivityChange(r:Recipe,props:Map<String,Prop>,device:String):Setting? {
    val key=when {
        "iso" in r.values -> "iso"
        "gain" in r.values -> "gain"
        else -> return null
    }
    val p=requireNotNull(sensitivityProp(device,key,props::get)) { "$device · "+key.uppercase()+" "+r[key]+" ?" }
    return p.sensitivitySetting(key,r[key])
}

internal suspend fun Rig.manualShot() {
    val duration=cfg.num("exp")
    require(duration in .001..86400.0){"Exposure"}
    val recipe=Recipe(listOf("iso","gain").associateWith {cfg[it].trim()}.filterValues {it.isNotEmpty()})
    val setting=sensitivityChange(recipe,conn().props,cam)
    if(setting!=null)applyChecked(cam,setting)
    shoot(duration,mode=cfg["upload"],sensitivity=recipe)
}
