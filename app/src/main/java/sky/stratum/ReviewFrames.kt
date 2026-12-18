package sky.stratum

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal fun needsReview(quality:String)=quality=="! REVIEW" || quality=="! REJECTED"
// Bulk selection never reinstates rejected files. Manual single-frame restore is explicit.
internal fun recommendFrames(group:List<Shot>,percent:Int,index:Map<String,Entry31>):List<Shot>{
    val usable=group.filter { s->
        val entry=index[s.id]
        !needsReview(s.guide) && entry?.review!=true && entry?.mark!=-1
    }
    val keep=when {
        usable.isEmpty()->emptyList()
        percent>0->usable.sortedByDescending {it.score}.take(kotlin.math.ceil(usable.size*percent/100.0).toInt())
        usable.size==1->usable
        else->{
            val baseline=referenceQuality(usable)
            usable.filter {qualityFlags(it,baseline).isEmpty()}
        }
    }.mapTo(hashSetOf()){it.id}
    return group.map {it.copy(selected=it.id in keep)}
}
internal data class ReferenceQuality(val stars:Double,val hfr:Double,val sky:Double,val noise:Double)
internal fun referenceQuality(group:List<Shot>)=ReferenceQuality(group.map {it.stars.size.toDouble()}.median(),
    group.map {it.hfr}.median(),group.map {it.bg}.median(),group.map {it.noise}.median())
internal fun qualityFlags(s:Shot,r:ReferenceQuality)=buildList {
    if(s.kind!=0)return@buildList
    if(needsReview(s.guide))add("待核对或已拒收" to "Unconfirmed or rejected") else if("!" in s.guide)add("导星异常" to "Guide flag")
    if(s.round<=.47)add("疑似拖线" to "Elongated")
    if(s.hfr>maxOf(1.0,r.hfr*1.6))add("星点过大" to "High HFR")
    if(s.bg>r.sky+8*r.noise)add("背景偏亮" to "Bright sky")
    if(s.stars.size<maxOf(5.0,r.stars*.45))add("星数过少，检查云雾" to "Few stars · check cloud")
    if(s.noise>=r.noise*2.5)add("噪声偏高" to "Noisy")
}
@Composable internal fun DeepProject.MasterKey(){
    var show by remember {mutableStateOf(false)}
    var query by remember {mutableStateOf("")}
    Key(tr("管理校准库","Master library")+"  ·  "+masterFiles.size,Modifier.fillMaxWidth()){show=true}
    if(!show)return
    rig.Sheet(tr("跨工程主帧","Reusable masters"),{show=false}){
        androidx.compose.material3.OutlinedTextField(query,{query=it},Modifier.fillMaxWidth(),label={androidx.compose.material3.Text(tr("相机、类型、温度、增益、曝光或滤镜","Camera, type, temperature, gain, time or filter"))})
        Label(tr("本次选片优先。暗场取温差较小的匹配组。旧版三通道主平场请重建。停用保留原文件。","Current inputs first. Prefer nearby temperatures. Rebuild old RGB master flats. Disabling preserves files."),dim,lines=4)
        if(masterFiles.isEmpty())Label(tr("选中校准组，点「生成主校准帧」加入库。","Select a calibration group and create a master."))
        val plan=ref?.let{plan31(it)}
        val records=catalog.associateBy{it.file}
        for((s,f) in masterFiles){
            val m=records[f]?:continue
            val label=deepTypes[s.kind]+" · "+s.camera+"  "+s.meta[0]+"×"+s.meta[1]+"   O"+s.offset.ifBlank{"?"}+"   G"+s.meta[8]+"   "+s.meta[9]+"°C  "+s.seconds.f(3)+"s   "+s.meta[10]
            if(!label.contains(query,true))continue
            val key="skipMaster."+f.name
            Line {
                Label(label+"\n"+(if(f.exists())localStamp(f.lastModified())else m.source.night),white,14,Modifier.weight(1f),lines=4)
                Key(if(rig.cfg.yes(key))tr("启用","Enable") else tr("停用","Disable"),enabled=m.problem==null&&!rig.busy&&!rig.guiding){
                    rig.cfg[key]=if(rig.cfg.yes(key))"0" else "1"
                }
                rig.DeleteMasterButton(f,s.kind)
            }
            rig.MasterStatus(m,plan)
        }
    }
}

internal fun Shot.cycleKind()=copy(kind=(kind+1)%5,fit=null,failure="",thermalBatch=null)
