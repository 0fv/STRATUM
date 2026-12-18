package sky.stratum

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.File

internal suspend fun DeepProject.refreshAsync31()=withContext(Dispatchers.IO){refresh()}
internal fun Rig.modeText(m:FlatMode)=when(m){
    FlatMode.AUTO->tr("自动","Auto")
    FlatMode.DARK_FLAT->tr("暗平场","Dark flat")
    FlatMode.BIAS->tr("偏置场","Bias")
    FlatMode.NONE->tr("不校正","None")
}
internal fun Rig.describe(e:Entry31)=listOf(e.device.ifBlank{e.camera.ifBlank{"ID ?"}},e.night,e.filter,
    "${e.exposure}s",(if(e.iso)"ISO " else "G")+e.gain.ifBlank{"?"},"O"+e.offset.ifBlank{"?"},
    (e.temp?.toString()?:"?")+"°C",if(e.setpoint!="")"SET "+e.setpoint+"°C" else "",e.shape,if(e.bin!="")"BIN "+e.bin else "",e.roi,
    if(e.optical.isNotBlank())"OPT "+e.optical.take(13)else "",e.angle?.let{"$it°"}.orEmpty()).filter{it.isNotBlank()}.joinToString(" · ")
internal fun Rig.reason31(s:String)=when(s){
    "MISSING"->tr("主帧文件缺失","Missing FITS")
    "HEADER"->tr("FITS 格式异常","Invalid FITS header")
    "SHORT"->tr("FITS 数据不完整","Truncated FITS")
    "GEOMETRY"->tr("尺寸或通道与记录不符","Image geometry differs from record")
    "RECORD"->tr("类型或合成张数与记录不符","Type or frame count differs from record")
    "RGB30"->tr("旧版三通道平场，请重制","Rebuild this legacy RGB flat")
    "READ"->tr("文件无法安全读取","Cannot read file safely")
    "DATE?"->tr("拍摄日期未知","Date unknown")
    "BIN?"->tr("合并像素未知","Binning unknown")
    "CAM?"->tr("相机未知","Camera unknown")
    "SIZE?"->tr("画幅未知","Size unknown")
    "FILTER?"->tr("滤镜未知","Filter unknown")
    "RENEW"->tr("建议重拍","Renew")
    "REVIEW"->tr("到期提醒","Review age")
    "ID?"->tr("设备编号未知","Device ID?")
    "COOL?"->tr("制冷状态未知","Cooling?")
    "OPTICS?"->tr("光路未绑定","Optics?")
    "PA?"->tr("角度未知","Angle?")
    "TEMP?"->tr("温度未知","Temperature?")
    "DUST"->tr("确认灰尘及光路未变","Verify optics and dust")
    "NIGHT"->tr("观测夜不同","Other night")
    "TEMP!"->tr("核对传感器温度","Check temperature")
    "LEGACY?"->tr("旧主帧，来源不完整","Legacy · unknown inputs")
    "FLAT?"->tr("无校正或方式未知","Correction unknown or none")
    else->if(cfg["lang"]!="zh")s else when(val tag=s.substringBefore(' ')){
        "EXP","CAM","SIZE","FILTER","OPTICS","ID","PA","COOL","FLAT","ΔT"->mapOf(
            "EXP" to "曝光 (s)","CAM" to "相机","SIZE" to "画幅","FILTER" to "滤镜","OPTICS" to "光路",
            "ID" to "设备","PA" to "角度","COOL" to "制冷","FLAT" to "校正方式","ΔT" to "温差").getValue(tag)+s.removePrefix(tag)
        else->s
    }
}

@Composable internal fun Rig.Edit31(rows:List<Entry31>){
    var show by remember{mutableStateOf(false)}
    val ids=rows.map{it.id}.toSet()
    Key(tr("修正类型与设备","Classify / device")+" × "+ids.size,enabled=ids.isNotEmpty()&&!busy&&!guiding){show=true}
    if(show)Sheet(tr("修正索引，不改写原片","Edit index only"),{show=false}){
        Strip31{for(k in -1..4)Key(type31(k)){archive.edit(ids){it.copy(kind=k)};show=false}}
        val dev=archive.device()
        if(dev.isNotBlank()){
            val optics=archive.setting("optics."+dev)
            Key(tr("绑定设备","Assign device")+" · "+dev){
                archive.edit(ids){it.copy(device=dev,cooling=archive.setting("cool."+dev))};show=false
            }
            if(optics!="")Key(tr("确认属于当前光路","Confirm current optical train")+" · "+dev){
                archive.edit(ids){it.copy(device=dev,cooling=archive.setting("cool."+dev),optical=optics)};show=false
            }
        }else Label(tr("可在校准总览建立设备档案","Create a device profile in Calibration"),dim)
        var exposure by remember{mutableStateOf("")}
        var temp by remember{mutableStateOf("")}
        var gain by remember{mutableStateOf("")}
        var iso by remember{mutableStateOf(false)}
        var off by remember{mutableStateOf("")}
        var filter by remember{mutableStateOf("")}
        Label(tr("仅填写要更新的字段","Leave unchanged fields blank"))
        OutlinedTextField(exposure,{exposure=it},label={Text(tr("实测曝光 s","Exposure s"))})
        OutlinedTextField(temp,{temp=it},label={Text(tr("传感器 °C","Sensor °C"))})
        Line{OutlinedTextField(gain,{gain=it},Modifier.weight(1f),label={Text(if(iso)"ISO" else "Gain")});Key("ISO",hot=iso){iso=!iso}}
        OutlinedTextField(off,{off=it},label={Text("Offset")})
        OutlinedTextField(filter,{filter=it},label={Text(tr("滤镜","Filter"))})
        Key(tr("应用","Apply"),hot=true,enabled=listOf(exposure,temp,gain,off).all{it.isBlank()||it.toDoubleOrNull()?.isFinite()==true}&&(exposure.isBlank()||exposure.toDouble()>0)){
            archive.edit(ids){it.copy(exposure=exposure.toDoubleOrNull()?:it.exposure,temp=temp.toDoubleOrNull()?:it.temp,
                gain=gain.ifBlank{it.gain},iso=if(gain.isBlank())it.iso else iso,offset=off.ifBlank{it.offset},filter=filter.ifBlank{it.filter})}
            show=false
        }
    }
}
@Composable private fun Rig.Profile31(){
    var dev by remember(cam){mutableStateOf(archive.device())}
    var cool by remember(cam){mutableStateOf(archive.setting("cool."+dev))}
    var bias by remember{mutableStateOf(archive.life().bias.toString())}
    var dark by remember{mutableStateOf(archive.life().dark.toString())}
    var change by remember{mutableStateOf(false)}
    Section(tr("相机档案","CAMERA")+" · "+cam)
    OutlinedTextField(dev,{dev=it.trim();cool=archive.setting("cool."+dev)},Modifier.fillMaxWidth(),label={Text(tr("序列号或唯一设备编号","Serial or unique camera ID"))})
    Strip31{
        Key(tr("冷冻","Cooled"),hot=cool=="C"){cool="C"}
        Key(tr("非冷冻","Uncooled"),hot=cool=="U"){cool="U"}
    }
    Line{
        OutlinedTextField(bias,{bias=it},Modifier.weight(1f),label={Text(tr("偏置更新月数","Bias months"))})
        OutlinedTextField(dark,{dark=it},Modifier.weight(1f),label={Text(tr("暗场更新月数","Dark months"))})
    }
    Key(tr("保存档案","Save profile"),hot=true,enabled=dev.isNotBlank()&&cool!=""&&bias.toIntOrNull() in 1..120&&dark.toIntOrNull() in 1..120&&!busy&&!guiding){
        archive.set("id."+cam,dev);archive.set("cool."+dev,cool)
        archive.set("biasMonths",bias);archive.set("darkMonths",dark)
        if(archive.setting("optics."+dev)=="")archive.opticsChange(tr("建立光路","Initial optical train"))
        log(tr("档案已保存","Profile saved")+" · "+dev)
    }
    archive.revision
    if(archive.device()!=""){
        Label(tr("当前设备","Camera")+" · "+archive.device())
        Key(tr("光路发生变化","Record optical change"),enabled=!busy&&!guiding){change=true}
        if(change)Sheet(tr("变更后旧平场不再默认匹配","Old flats no longer match"),{change=false}){
            for(label in listOf(tr("相机拆装","Camera remounted"),tr("旋转构图","Rotation"),tr("光学附件 / 滤镜","Optics / filters"),tr("清洁 / 灰尘变化","Dust / cleaning")))
                Key(label){archive.opticsChange(label);change=false}
        }
        archive.history.filter{it.device==archive.device()}.take(4).forEach{Label(localStamp(it.at)+" · "+it.reason,dim)}
    }
}
@Composable internal fun Rig.Match31(plan:CalPlan,choose:((Int,String)->Unit)?=null){
    if(plan.unavailable.isNotEmpty())Label(tr("原先手选的校准素材不可用，请重新匹配","Previously selected calibration unavailable. Match again.")+
        " · "+plan.unavailable.joinToString{type31(it)},console.danger,lines=4)
    Label(type31(plan.base.kind)+" · "+describe(plan.base),white,14,lines=5)
    if(plan.makingFlat||plan.flat!=null)Label(tr("平场校正","Flat correction")+" · "+modeText(plan.mode)+" → "+plan.flatUse,accent)
    for(k in listOf(1,3,4,2)){
        if(plan.base.kind!=0&&k in listOf(1,3))continue
        val pick=plan.picks[k]
        val list=plan.options[k].orEmpty()
        val needed=plan.needs(k)
        val text=when{
            k in plan.blocked->tr("关闭","Off")
            !needed->tr("无需拍摄","Not needed")
            pick==null->tr("缺失","Missing")
            pick.master!=null->tr("主帧","Master")+" · "+pick.master.file.name.take(10)+" × "+(pick.master.count.takeIf{it>0}?:"?")
            else->(if(pick.origin=="LIB")tr("图库","Files")else tr("已选择","Selected"))+" × "+pick.rows.size
        }
        Column(Modifier.fillMaxWidth().background(Ink).padding(7.dp)){
            Line{
                Label(type31(k)+"   /   "+text,if(needed&&pick==null)console.warning else white,15,Modifier.weight(1f),true)
                if(needed&&(list.size>1||k in plan.unavailable&&list.isNotEmpty())&&choose!=null)Key("${list.indexOf(pick)+1}/${list.size}  ›"){
                    choose(k,list[(list.indexOf(pick)+1)%list.size].key)
                }
            }
            if(needed&&pick!=null){
                Label(describe(pick.first),dim,12,lines=5)
                if(k==1||k==4){
                    val lo=pick.master?.minTemp?:pick.rows.mapNotNull{it.temp}.minOrNull()
                    val hi=pick.master?.maxTemp?:pick.rows.mapNotNull{it.temp}.maxOrNull()
                    if(lo!=null && hi!=null && lo!=hi)Label("$lo … $hi °C",dim,12)
                }
                if(pick.warnings.isNotEmpty())Label(tr("请核对","Check")+" · "+pick.warnings.joinToString{reason31(it)},console.warning,lines=6)
            }else if(needed)Label(plan.reasons[k].orEmpty().joinToString{reason31(it)},dim,lines=3)
        }
    }
    if(plan.missing.isNotEmpty())Label(tr("缺少指定的平场校正素材，请补拍或修改方式","Required flat correction missing"),console.warning,lines=3)
}
@Composable internal fun Rig.Mode31(e:Entry31,mode:FlatMode,change:(FlatMode)->Unit){
    Section(tr("平场校正方式","FLAT CORRECTION"))
    Strip31{for(m in FlatMode.entries)Key(modeText(m),hot=m==mode){change(m)}}
    val id=e.device.ifBlank{e.camera}
    Key(tr("记为相机默认","Save camera default")+" · "+id,enabled=id.isNotBlank()){archive.set("mode."+id,mode.name);log(modeText(mode))}
}
@Composable internal fun Rig.Approval31(plan:CalPlan,enabled:Boolean,label:String,action:()->Unit){
    var consent by remember(plan){mutableStateOf(false)}
    val unverified=plan.uncorrected||plan.picks.any{(k,v)->plan.needs(k)&&v.warnings.isNotEmpty()}
    if(unverified)Key(if(plan.uncorrected)tr("确认使用未经校正的平场","Accept uncorrected flat") else tr("已核对上述警告和光路","Reviewed warnings and optics"),hot=consent){consent=!consent}
    Key(label,Modifier.fillMaxWidth(),true,enabled&&plan.unavailable.isEmpty()&&plan.missing.isEmpty()&&(!unverified||consent)){action()}
}
@Composable internal fun DeepProject.ResetUnavailable(plan:CalPlan){
    if(plan.unavailable.isNotEmpty())Key(tr("清除失效选择并重新匹配","Clear unavailable choices and match again"),Modifier.fillMaxWidth()){
        preferences31=preferences31-plan.unavailable
        saveLater()
    }
}
@Composable internal fun DeepProject.Review31(done:()->Unit,auto:ProcessingRecipe?=null){
    val s=ref?:return
    val plan=plan31(s,script=auto)
    val absent=auto?.missing(plan).orEmpty()
    rig.Sheet(tr("确认校准方案","Review calibration"),done){
        Label(rig.type31(s.kind)+" × "+chosen.size+"  ·  "+(estimate/1048576.0).f(0)+" MB",accent)
        if(auto?.biasForFlat==true)Label(tr("脚本要求用偏置场校正平场。已校正的主平场可直接使用。","Script requires bias-corrected flats. A corrected master is sufficient."),accent,lines=4)
        else if(auto?.darkForFlat==true)Label(tr("脚本要求用暗平场校正平场，可复用已扣暗平场的主平场。","Script requires dark-flat correction or a matching corrected master flat."),accent,lines=4)
        else if(s.kind==0||s.kind==3)rig.Mode31(plan.base,plan.mode){flatOverride=it;preferences31=emptyMap();saveLater()}
        if(s.kind==0||s.kind==3)rig.Match31(plan){k,id->preferences31=preferences31+(k to id);saveLater()}
        ResetUnavailable(plan)
        if(absent.isNotEmpty())Label(tr("脚本还需要","Script requires")+" · "+absent.joinToString{rig.type31(it)},console.warning,lines=4)
        Label(tr("按清单处理。缺失的可选校准将跳过，保留原片。","Use listed inputs and skip missing optional calibration. Originals retained."),dim,lines=4)
        rig.Approval31(plan,absent.isEmpty()&&!running&&!rig.busy&&!rig.guiding&&rig.dir.usableSpace>estimate,tr("确认并处理","Confirm and process")){
            done();if(auto==null)integrate(plan)else automatic(auto,plan)
        }
    }
}

@Composable internal fun Rig.Desk31(back:()->Unit){
    Index31()
    BackHandler {back()}
    val w=wall
    val idx=archive.entries
    val all=remember(idx){idx.values.sortedByDescending{it.taken}}
    val chosen=w.selected.mapNotNull(idx::get)
    val masters=deep.catalog
    val usable=masters.filterNot{cfg.yes("skipMaster."+it.file.name)}
    val worker=masterWorker
    val free=!busy&&!guiding
    var target by remember{mutableStateOf("")}
    var planRow by remember{mutableStateOf<Step?>(null)}
    val lights=remember(all,w.selected){chosen.filter{it.kind==0&&!it.product()&&it.mark>=0}.ifEmpty{all.filter{it.kind==0&&it.mark>=0&&!it.product()}}.distinctBy{it.series()+it.target}}
    val fromProject=w.inDesk&&deep.visible
    val base=if(fromProject)deep.ref?.entry(idx)else planRow?.let{plannedEntry(it)}?:lights.find{it.id==target}?:lights.firstOrNull()
    val lightsInGroup=remember(base,chosen,all){
        if(base==null || planRow!=null)emptyList() else
        chosen.filter{it.kind==0&&!it.product()&&it.mark>=0}.ifEmpty{all.filter{it.kind==0&&!it.product()&&it.mark>=0}}
            .filter{it.series()==base.series()&&it.target==base.target}
    }
    var mode by remember(base?.id){mutableStateOf<FlatMode?>(null)}
    var choices by remember(base?.id){mutableStateOf(emptyMap<Int,String>())}
    val plan=if(fromProject)deep.ref?.let{deep.plan31(it)} else base?.let{
        resolve31(it,mode?:archive.mode(it),chosen,all,usable,archive.life(),overrides=choices,lightTemps=lightsInGroup.map{e->e.temp})
    }
    var editing by remember{mutableStateOf(emptyList<Entry31>())}
    var build by remember{mutableStateOf(emptyList<Entry31>())}
    var preview by remember{mutableStateOf<File?>(null)}
    var raw by remember{mutableStateOf<Entry31?>(null)}
    var pickTarget by remember{mutableStateOf(false)}
    var imports by remember{mutableStateOf(false)}
    var method by remember{mutableIntStateOf(2)}
    var selectedType by remember{mutableIntStateOf(1)}
    val names=if(cfg["lang"]=="zh")listOf("总览","校准原片","主帧管理","匹配检查","补拍计划")else listOf("Overview","Sources","Masters","Match","Reshoot")
    val tab=w.deskTab
    Column(Modifier.fillMaxSize().background(console.panel).padding(9.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Strip31{
            Key(if(fromProject)tr("返回工程","Project")else tr("图库","Files")){back()}
            Label(tr("校准","Calibration"),white,19,bold=true)
            Label(tr("CALIBRATION","SYS  /  09"),accent)
            Key(tr("导入","Import"),enabled=free){imports=true}
            Key(tr("刷新","Refresh"),enabled=free){scope.launch {refresh();archive.scan();deep.refreshAsync31()}}
        }
        Strip31{names.forEachIndexed{i,s->Key(s,hot=tab==i){w.deskTab=i}}}
        if(worker.running){Gauge(worker.progress);Line{Label(worker.status,white,14,Modifier.weight(1f));Key(tr("停止","Stop")){worker.stop()}}}
        if(archive.scanning)LinearProgressIndicator(Modifier.fillMaxWidth(),color=accent)
        if(archive.warning!="")Label(archive.warning,console.warning)
        if(tab!=1)Key((base?.let{it.target+" · "+it.exposure+"s · "+it.filter}?:tr("选择亮场或拍摄计划","Light or scheduled target"))+"  ›",Modifier.fillMaxWidth(),enabled=!fromProject){pickTarget=true}
        key(tab,selectedType){
            LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)){
                when(tab){
                    0->{
                        item{Label(tr("传感器校准库","Sensor library")+"    /    "+all.count{it.kind>0}+"   ·   "+tr("主帧","Masters")+" "+masters.size,accent,15)}
                        for(k in 1..4)item{
                            val rows=all.filter{it.kind==k}
                            val versions=usable.filter{it.source.kind==k&&it.problem==null}
                            val old=versions.count{ageWarning(it.source,archive.life())!=null}
                            val state=when{
                                plan==null->if(rows.isEmpty()&&versions.isEmpty())tr("无库存","Empty") else tr("库存","Inventory")
                                !plan.needs(k)->tr("无需拍摄","Not needed")
                                k !in plan.picks->tr("缺失","Missing")
                                plan.picks.getValue(k).warnings.isNotEmpty()->tr("待确认","Review")
                                else->tr("匹配","Match")
                            }
                            Row(Modifier.fillMaxWidth().background(Ink).clickable{selectedType=k;w.deskTab=1}.padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                                Column(Modifier.weight(1f)){
                                    Label(type31(k)+"   "+deepTypes[k],white,16,bold=true)
                                    Label(tr("原片","Frames")+" "+rows.size+"    /    "+tr("主帧","Masters")+" "+versions.size,dim)
                                    if(old>0)Label(tr("需要复核","Review age")+" × $old",console.warning)
                                }
                                Label("$state  ›",accent,15)
                            }
                        }
                        item{Profile31()}
                    }
                    1->{
                        val marked=chosen.filter{it.kind>0&&it.mark>=0&&!it.review}
                        if(marked.isNotEmpty())items(marked.calibrationBatches()){selected->
                            Key(tr("用图库已选制作","Build selected")+" · "+type31(selected.first().kind)+" × "+selected.size,Modifier.fillMaxWidth(),true,free){build=selected}
                        }
                        item{Strip31{for(k in listOf(1,2,3,4,-1))Key(type31(k),hot=selectedType==k){selectedType=k}}}
                        val grouped=all.filter{it.kind==selectedType}.calibrationBatches()
                        if(grouped.isEmpty())item{Label(tr("暂无素材，请导入或在图库修正类型","Import frames or classify files first"),dim)}
                        items(grouped){rows->
                            val valid=rows.filter{it.mark>=0&&!it.review}
                            Column(Modifier.background(Ink).padding(9.dp)){
                                Label(describe(rows.first()),lines=4)
                                Strip31{
                                    Key(tr("查看","View")+" × "+rows.size){editing=rows}
                                    Key(tr("制作主帧","Build master")+" × "+valid.size,hot=true,enabled=free&&valid.isNotEmpty()&&selectedType>0){build=valid}
                                }
                            }
                        }
                    }
                    2->{
                        if(masters.isEmpty())item{Key(tr("从校准原片制作主帧","Build from sources"),Modifier.fillMaxWidth(),true){w.deskTab=1}}
                        item{Label(tr("深空主帧 · 新版本在前。预览、快速叠加和导星暗场独立管理。","Deep masters · newest first. Preview, quick stacks and guiding use separate stores."),dim,lines=4)}
                        items(masters,key={it.file.name}){m->
                            val skip="skipMaster."+m.file.name
                            Column(Modifier.background(Ink).padding(8.dp)){
                                Line {
                                    Label(type31(m.source.kind)+" · "+(if(m.file.exists())localStamp(m.file.lastModified())else m.source.night)+" · "+m.file.name.take(10),white,15,Modifier.weight(1f),true,lines=3)
                                    DeleteMasterButton(m.file,m.source.kind){choices=choices.filterValues{it!=m.file.name}}
                                }
                                Label(describe(m.source)+" · "+m.correction+" · "+(if(m.method>=0)StackMethod.from(m.method).label else "0.30")+" × "+m.count,dim,lines=5)
                                MasterStatus(m,plan)
                                if(m.deps.isNotEmpty())Label(tr("关联主帧","Inputs")+" · "+m.deps.joinToString(),dim,lines=3)
                                Strip31{
                                    Key(tr("预览","View"),enabled=free&&m.problem==null){preview=m.file}
                                    Key(if(cfg.yes(skip))tr("启用","Enable")else tr("停用","Disable"),enabled=free&&m.problem==null){cfg[skip]=if(cfg.yes(skip))"0" else "1"}
                                    val originals=m.inputs.mapNotNull(idx::get)
                                    Key(tr("来源","Sources")+" "+originals.size,enabled=originals.isNotEmpty()){editing=originals}
                                    Key(tr("重制","Rebuild"),enabled=free&&originals.size==m.count&&m.count>0&&originals.all{it.mark>=0&&!it.review&&it.kind==m.source.kind}){build=originals}
                                }
                            }
                        }
                    }
                    3,4->if(plan==null)item{Label(tr("请先指定亮场或拍摄计划","Select lights or a scheduled target"))}
                    else if(tab==3)item{
                        Mode31(plan.base,plan.mode){if(fromProject){deep.flatOverride=it;deep.preferences31=emptyMap();deep.saveLater()}else{mode=it;choices=emptyMap()}}
                        Match31(plan){k,id->if(fromProject){deep.preferences31=deep.preferences31+(k to id);deep.saveLater()}else choices=choices+(k to id)}
                        if(fromProject)deep.ResetUnavailable(plan)
                        else if(plan.unavailable.isNotEmpty())Key(tr("重新匹配","Match again")){choices=choices-plan.unavailable}
                        Strip31{
                            Key(tr("补拍计划","Reshoot")){w.deskTab=4}
                            if(fromProject)Key(tr("返回工程","Return"),hot=true){back()}
                            else if(planRow==null)Key(tr("进入深空处理","Deep sky"),hot=true,enabled=free){
                                val frames=(lightsInGroup+chosen.filter{it.kind>0&&it.mark>=0}).map{it.photo()}
                                if(frames.isNotEmpty())deep.begin(frames,initialMode=plan.mode,initialChoices=choices)
                            }
                        }
                    }else item{Draft31(plan)}
                }
            }
        }
    }
    if(imports)Sheet(tr("导入","Import"),{imports=false}){Imports31()}
    if(pickTarget)Sheet(tr("亮场 / 计划","Lights / Plan"),{pickTarget=false}){
        LazyColumn(Modifier.height(325.dp)){
            items(lights){e->Key(e.target+" · "+describe(e),Modifier.fillMaxWidth()){target=e.id;planRow=null;pickTarget=false}}
            items(steps.filter{it.recipe().light}){s->Key(tr("计划","Plan")+" · "+s.name+" "+s.seconds+"s F"+s.filter,Modifier.fillMaxWidth()){planRow=s;pickTarget=false}}
        }
    }
    if(editing.isNotEmpty())Sheet(type31(editing.first().kind)+" × "+editing.size,{editing=emptyList()}){
        val rows=editing.mapNotNull{idx[it.id]}
        Edit31(rows)
        Strip31{Badges31(rows.map{it.id}.toSet())}
        LazyColumn(Modifier.height(310.dp)){
            items(rows){e->Line{
                Thumb31(e,Modifier.size(60.dp).clickable{raw=e})
                Label(e.name+" · "+mark31(e.mark),white,12,Modifier.weight(1f))
                Key(if(e.mark<0)tr("恢复","Restore")else tr("淘汰","Reject")){archive.edit(setOf(e.id)){it.copy(mark=if(it.mark<0)0 else -1)}}
            }}
        }
    }
    if(build.isNotEmpty())Sheet(tr("制作新版本","Build new version"),{build=emptyList()}){
        val first=build.first()
        var localMode by remember{mutableStateOf(archive.mode(first))}
        var pick by remember{mutableStateOf(emptyMap<Int,String>())}
        val proposal=resolve31(first,localMode,chosen,all,usable,archive.life(),overrides=pick,flatTemps=build.map{it.temp})
        Label(describe(first)+" × "+build.size,lines=5)
        Strip31{for(i in listOf(0,3,2))Key(StackMethod.from(i).label,hot=method==i){method=i}}
        if(first.kind==3){Mode31(first,localMode){localMode=it;pick=emptyMap()};Match31(proposal){k,id->pick=pick+(k to id)}}
        Approval31(proposal,free,tr("确认制作","Build")){worker.manufacture(build,proposal,method);build=emptyList()}
    }
    if(preview!=null||raw!=null)Sheet(tr("预览","Preview"),{preview=null;raw=null}){
        val frame by produceState<Frame?>(null,preview,raw){
            value=withContext(Dispatchers.IO){runCatching{
                val f=preview?:photos.open(requireNotNull(raw).photo())
                try{Frame.load(f)}finally{if(raw?.uri?.isNotBlank()==true)f.delete()}
            }.getOrNull()}
        }
        if(frame!=null)Viewer(Modifier.fillMaxWidth().height(350.dp),false,frame,scopeLabel=preview?.name?:raw?.name){}
        else Label(tr("等待预览或文件不可读","Loading or unreadable"))
    }
}

