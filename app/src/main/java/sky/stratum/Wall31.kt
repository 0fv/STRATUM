package sky.stratum

import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.File
import kotlin.math.abs

class ViewPort31{
    val zoom=mutableFloatStateOf(1f)
    val pan=mutableStateOf(Offset.Zero)
}
internal suspend fun PointerInputScope.androidxGesture31(zoom:()->Float,turn:(Int)->Unit,move:(Offset,Offset,Float)->Unit){
    awaitEachGesture{
        awaitFirstDown(false)
        var delta=Offset.Zero
        var scale=zoom()>1f
        do{
            val event=awaitPointerEvent()
            if(event.changes.size>1)scale=true
            val shift=event.calculatePan()
            delta+=shift
            if(scale&&event.changes.any {it.pressed&&it.previousPressed}){
                move(event.calculateCentroid(false),shift,event.calculateZoom())
            }
            if(delta.getDistance()>viewConfiguration.touchSlop||event.changes.size>1)
                event.changes.forEach {if(it.positionChanged())it.consume()}
        }while(event.changes.any{it.pressed})
        if(!scale&&abs(delta.x)>48.dp.toPx()&&abs(delta.x)>abs(delta.y)*1.4f)turn(if(delta.x>0)-1 else 1)
    }
}
internal class WallState {
    val grid=LazyGridState()
    var selected by mutableStateOf(setOf<String>())
    var current by mutableStateOf("")
    var open by mutableStateOf(false)
    var locked by mutableStateOf(false)
    var cols by mutableIntStateOf(3)
    var query by mutableStateOf("")
    var kind by mutableIntStateOf(-2)
    var rating by mutableIntStateOf(2)
    var filter by mutableStateOf("")
    var products by mutableIntStateOf(0)
    var origin by mutableIntStateOf(0)
    var format by mutableIntStateOf(0)
    var inDesk by mutableStateOf(false)
    var returnToWall by mutableStateOf(false)
    var deskTab by mutableIntStateOf(0)
    var tools by mutableStateOf("")
    var export by mutableStateOf(emptyList<Photo>())
    var pendingDelete by mutableStateOf(emptyList<Entry31>())
    var single by mutableStateOf<Photo?>(null)
    var night by mutableStateOf("")
    fun reset(){products=0;kind=-2;rating=2;query="";filter="";origin=0;format=0;night=""}
    fun toggle(id:String){selected=if(id in selected)selected-id else selected+id}
    fun subset(rows:List<Entry31>)=rows.filter { e->
        (products==0||(products==2)==e.product())&&(rating==2||rating==e.mark)&&(kind==-2||e.kind==kind)&&(night.isBlank()||night==e.night)&&
        (filter.isBlank()||filter==e.filter)&&(origin==0||(origin==1)==e.uri.isBlank())&&
        (format==0||(format==1)==File(e.name).isRaw())&&
        (query.isBlank()||listOf(e.name,e.target,e.night,e.camera,e.device).any{it.contains(query.trim(),true)})
    }
}
@Composable internal fun Strip31(body:@Composable RowScope.()->Unit){
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(6.dp),content=body)
}
internal fun Rig.type31(k:Int)=if(k<0)tr("未分类","Unknown")else tr(listOf("亮场","暗场","偏置","平场","暗平场")[k],deepTypes[k])
internal fun Rig.mark31(n:Int)=when(n){1->tr("保留","Keep");-1->tr("淘汰","Reject");0->tr("未标记","Unmarked");else->tr("全部","All")}
@Composable internal fun Rig.Index31(){
    val folder=photos.tree
    val local=files
    val revision=photos.revision
    var first by remember{mutableStateOf(true)}
    LaunchedEffect(folder,local,revision,busy,guiding){
        if(!busy&&!guiding)try{archive.scan(first);first=false;deep.refreshAsync31()}catch(e:Exception){ensureActive();archive.warning=e.message.orEmpty()}
    }
}
@Composable internal fun Rig.Badges31(ids:Set<String>){
    for(n in listOf(1,-1,0))Key(mark31(n),enabled=ids.isNotEmpty()){archive.edit(ids){it.copy(mark=n)}}
}
@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun Rig.Wall31(goDesk:()->Unit,expand:(Boolean)->Unit){
    Index31()
    val w=wall
    val map=archive.entries
    val all=remember(map){map.values.sortedByDescending{it.taken}}
    val filtered by remember(all){derivedStateOf{w.subset(all)}}
    val groups=remember(filtered){filtered.groupBy{it.night}}
    val chosen=remember(map,w.selected){w.selected.mapNotNull(map::get)}
    val current=map[w.current]
    val free=!busy&&!guiding
    val menu=w.tools
    var enlarged by remember {mutableStateOf(false)}
    var bright by remember {mutableStateOf<(() ->Unit)?>(null)}
    fun picker(act:()->Unit){if(cfg.yes("night"))bright=act else act()}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->
        if(uri!=null&&!busy&&!guiding)exportBatch(uri,w.export)
    }
    val original=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        val p=w.single
        if(uri!=null&&p!=null&&!busy&&!guiding)run("EXPORT"){
            val f=photos.open(p)
            try{requireNotNull(app.contentResolver.openOutputStream(uri)).use{out->f.inputStream().use{it.copyTo(out)}}}
            finally{if(p.uri!=null)f.delete()}
            log(tr("导出成功","Exported"))
        }
    }
    bright?.let{act->AlertDialog({bright=null},confirmButton={TextButton({bright=null;act()}){Text(tr("继续","Continue"))}},
        title={Text(tr("系统窗口可能亮屏","System picker may be bright"))})}
    fun open(e:Entry31){
        if(!free)return
        stopBlink();w.current=e.id;w.open=true
        run("IMAGE"){val p=e.photo();show(photos.open(p),p)}
    }
    fun leave(){w.open=false;enlarged=false;expand(false);stopBlink()}
    fun desk(){w.tools="";w.deskTab=when{chosen.isEmpty()->0;chosen.all{it.kind>0}->1;else->3};goDesk()}
    fun turn(delta:Int){
        if(!free||filtered.isEmpty())return
        val i=filtered.indexOfFirst{it.id==w.current}
        open(filtered[(i+delta).mod(filtered.size)])
    }
    DisposableEffect(Unit){onDispose{stopBlink()}}
    BackHandler(w.open||w.selected.isNotEmpty()){if(w.open)leave() else w.selected=emptySet()}
    val batch=remember(chosen){chosen.map{it.photo()}}
    val active=if(blinkList.isNotEmpty())map[blinkList.getOrNull(blinkIndex)?.key31()]else current
    BoxWithConstraints(Modifier.fillMaxSize().background(Ink).padding(6.dp)){
        val wide=maxWidth>=740.dp
        val preview=w.open&&active!=null
        val only=preview&&(!wide||enlarged)
        LaunchedEffect(only){expand(only)}
        Row(Modifier.fillMaxSize(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            if(!only)Column(Modifier.weight(if(wide&&preview).43f else 1f),verticalArrangement=Arrangement.spacedBy(5.dp)){
                Strip31 {
                    Label(tr("图库","Files"),white,19,bold=true)
                    Label(tr("FILES","SYS  /  08"),accent,12)
                    Label(filtered.size.toString(),dim)
                    Key(tr("导入","Import"),enabled=free){w.tools="import"}
                    Key("Siril",enabled=free){deep.siril.open(batch)}
                    Key(tr("筛选","Filter"),hot=filtered.size!=all.size){w.tools="filter"}
                    Key(tr("校准","Calibration")){desk()}
                    Key(tr("更多","More")){w.tools="tools"}
                }
                Strip31{
                    for(n in listOf(2,1,-1,0))Key(mark31(n),hot=w.rating==n){w.rating=n}
                    Key(tr("全选","All visible")){w.selected+=filtered.map{it.id}}
                    Key(tr("重置","Reset")){w.reset()}
                }
                if(archive.warning.isNotBlank())Label(archive.warning,console.warning)
                if(archive.scanning)LinearProgressIndicator(Modifier.fillMaxWidth(),color=accent)
                if(filtered.isEmpty())Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                    Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)){
                        Label(if(archive.scanning)tr("正在索引","Indexing")else if(all.isEmpty())tr("还没有照片","No photos yet")else tr("没有符合条件的照片","No matching frames"),white,17)
                        if(all.isEmpty())Imports31() else Key(tr("清除筛选","Clear filters")){w.reset()}
                    }
                } else LazyVerticalGrid(GridCells.Fixed(if(wide&&!preview)w.cols*2 else w.cols),Modifier.weight(1f),state=w.grid,
                    horizontalArrangement=Arrangement.spacedBy(4.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                    groups.forEach{(date,rows)->
                        item(key=date,span={GridItemSpan(maxLineSpan)}){
                            val counts=remember(rows){rows.filterNot{it.product()}.groupingBy{it.kind}.eachCount()}
                            val targets=remember(rows){rows.filter{it.kind==0&&!it.product()}.map{it.target}.distinct().take(3).joinToString()}
                            val time=remember(rows){rows.filter{it.kind==0&&!it.product()}.sumOf{it.exposure}}
                            Column(Modifier.background(console.panel).padding(6.dp)){
                                Line{
                                    Column(Modifier.weight(1f)){
                                        Label(date+"   "+targets,white,16,bold=true)
                                        Label("${rows.size} "+tr("张","frames")+"  ·  "+(if(time>=3600)(time/3600).f(2)+" h" else time.f(1)+" s"),dim)
                                    }
                                    val checked=rows.all{it.id in w.selected}
                                    Key(if(checked)tr("取消整组","Deselect")else tr("选整组","Select night"),hot=checked){
                                        val ids=rows.map{it.id}.toSet()
                                        w.selected=if(checked)w.selected-ids else w.selected+ids
                                    }
                                }
                                Strip31{
                                    for(k in (0..4).toList()+listOfNotNull((-1).takeIf{counts.containsKey(-1)})){
                                        Label(type31(k)+" "+(counts[k]?:0),if(k==w.kind)accent else dim,12,
                                            Modifier.clickable(enabled=k in counts){w.kind=if(w.kind==k)-2 else k}.padding(vertical=9.dp,horizontal=3.dp))
                                    }
                                }
                            }
                        }
                        items(rows,key={it.id}){e->
                            val checked=e.id in w.selected
                            Box(Modifier.fillMaxWidth().aspectRatio(1f).border(if(checked)3.dp else 1.dp,
                                if(checked||w.current==e.id)accent else Edge.copy(.36f)).padding(3.dp)
                                .combinedClickable(onLongClick={w.toggle(e.id)},onClick={if(w.selected.isEmpty())open(e)else w.toggle(e.id)})){
                                Thumb31(e,Modifier.fillMaxSize())
                                Label((if(e.product())tr("成片","Result")else type31(e.kind))+" "+e.filter,white,11,Modifier.align(Alignment.BottomStart).background(Ink.copy(.85f)).padding(3.dp),lines=1)
                                if(e.mark!=0)Label(mark31(e.mark),if(e.mark==1)accent else console.warning,12,Modifier.background(Ink).padding(3.dp))
                                Label(if(checked)"✓" else "＋",if(checked)Ink else accent,18,Modifier.align(Alignment.TopEnd)
                                    .background(if(checked)accent else Ink.copy(.75f)).clickable{w.toggle(e.id)}.padding(7.dp))
                            }
                        }
                    }
                }
                if(chosen.isNotEmpty()) {
                    val hidden=chosen.size-filtered.count{it.id in w.selected}
                    Strip31{
                        Key("× "+chosen.size){w.selected=emptySet()}
                        if(hidden>0)Label(tr("隐藏","Hidden")+" $hidden",console.warning)
                        Key(tr("处理","Process"),hot=true,enabled=free){w.tools="process"}
                        Key(tr("标记","Mark")){w.tools="mark"}
                        Key(tr("导出","Export"),enabled=free){w.export=batch;picker{export.launch(null)}}
                        Key(tr("删除","Delete"),enabled=free&&chosen.any{it.uri.isBlank()}){w.pendingDelete=chosen.filter{it.uri.isBlank()}}
                    }
                }
            }
            if(preview)Column(Modifier.weight(if(only)1f else .57f)){
                Strip31 {
                    Key(tr("返回","Back")){leave()}
                    Key("‹",enabled=free){turn(-1)}
                    Key("›",enabled=free){turn(1)}
                    Key(tr("锁定","Lock zoom"),hot=w.locked){w.locked=!w.locked}
                    Key(if(active.id in w.selected)"✓" else "＋",hot=active.id in w.selected){w.toggle(active.id)}
                    Key(tr("更多","More")){w.tools="image"}
                    val pos=filtered.indexOfFirst{it.id==active.id}
                    if(pos>=0)Label("${pos+1} / ${filtered.size}",dim)
                }
                val holder=remember{ViewPort31()}
                LaunchedEffect(active.id){if(!w.locked){holder.zoom.floatValue=1f;holder.pan.value=Offset.Zero}}
                if(viewKey31==active.id&&image!=null)
                    Viewer(Modifier.weight(1f),false,full=only,gallery=holder,turn=::turn){enlarged=!enlarged;expand(enlarged)}
                else Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){Label(if(busy)"…" else tr("无法预览，仍可导出","No preview · export available"))}
                Strip31{
                    for(n in listOf(1,-1,0))Key(mark31(n),hot=active.mark==n,enabled=free&&blinkList.isEmpty()){archive.edit(setOf(active.id)){it.copy(mark=n)}}
                    Key(tr("精修","Develop"),enabled=free){deep.begin(listOf(active.photo()),quickEdit=true)}
                }
            }
        }
    }
    if(menu!="")Sheet(when(menu){"filter"->tr("筛选","Filters");"process"->tr("处理","Process")+" × "+batch.size;"import"->tr("导入","Import");else->tr("图库","Files")},{w.tools=""}){
        when(menu){
            "import"->Imports31()
            "filter"->{
                Strip31{listOf(tr("全部","All"),tr("原片","Sources"),tr("处理成果","Results")).forEachIndexed{i,label->Key(label,hot=w.products==i){w.products=i}}}
                OutlinedTextField(w.query,{w.query=it},Modifier.fillMaxWidth(),label={Text(tr("文件、日期、目标、设备","File, date, target, device"))})
                Strip31{for(i in -2..4)Key(if(i== -2)tr("全部","All")else type31(i),hot=w.kind==i){w.kind=i}}
                Strip31{for(f in all.map{it.filter}.distinct().filter{it.isNotBlank()})Key(f,hot=w.filter==f){w.filter=if(w.filter==f)"" else f}}
                Strip31{listOf(tr("全部来源","All sources"),"APP","SAF").forEachIndexed{i,label->Key(label,hot=i==w.origin){w.origin=i}}}
                Strip31{listOf(tr("全部格式","All formats"),"RAW","FITS").forEachIndexed{i,label->Key(label,hot=i==w.format){w.format=i}}}
                Strip31{for(i in 2..4)Key("$i "+tr("列","columns"),hot=w.cols==i){w.cols=i}}
                Line{Key(tr("重置","Reset")){w.reset()};Key(tr("显示","Show")+" "+filtered.size,hot=true){w.tools=""}}
            }
            "mark"->{Strip31{Badges31(w.selected)};Edit31(chosen)}
            "image"->active?.let {e->
                Label(e.name+" · "+e.night+" · "+e.camera+" · "+type31(e.kind)+" "+e.exposure+"s",lines=5)
                Key(tr("导出原片","Export original"),enabled=free){w.single=e.photo();picker{original.launch(e.name)}}
                Edit31(listOf(e))
                BlindTools()
            }
            "process"->{
                if(chosen.any{it.mark<0})Label(tr("包含已淘汰原片，请先核对或取消选择","Includes rejected frames · review selection"),console.warning)
                val inputs=chosen.filter{it.mark>=0}.map{it.photo()}
                val valid=free&&inputs.isNotEmpty()&&inputs.size==batch.size
                val originals=chosen.filterNot{it.product()||it.mark<0}.map{it.photo()}.ifEmpty{inputs}
                if(originals.size<inputs.size)Label(tr("深空原片处理会排除已有成片","Integrated results excluded from raw processing"),dim)
                Key(tr("深空处理","Deep sky")+" × "+originals.size,Modifier.fillMaxWidth(),true,valid){w.tools="";deep.begin(originals)}
                Key(if(chosen.all{it.kind>0})tr("制作主帧","Build master")else tr("匹配校准帧","Match calibration"),enabled=valid){desk()}
                if(batch.size>=2)Key(tr("闪烁比较","Blink"),enabled=free){w.tools="";w.open=true;w.current=chosen.first().id;startBlink(batch)}
                Key(tr("通道合成","Compose")+" · LRGB / SHO / HOO",enabled=valid&&inputs.none{File(it.name).isRaw()}){w.tools="";deep.begin(inputs,channels=true)}
                if(valid)StackKey(inputs,true)
                Key(tr("取消选择淘汰片","Deselect rejected")){w.selected=chosen.filter{it.mark>=0}.map{it.id}.toSet()}
            }
            else->{
                Key(tr("刷新","Refresh"),enabled=free){scope.launch{refresh();archive.scan()};w.tools=""}
                Key(tr("工程","Projects"),enabled=free){w.tools="";deep.projectsOnly()}
                ColorControls()
                BlindTools()
            }
        }
    }
    val remove=w.pendingDelete
    if(remove.isNotEmpty())AlertDialog({w.pendingDelete=emptyList()},title={Text(tr("删除本机原片？","Delete local originals?"))},
        text={Text("${remove.size} · "+(remove.sumOf{it.bytes}/1048576.0).f(1)+" MB\n"+tr("外部目录不受影响，删除无法撤销。","External files are kept. Cannot undo."))},
        confirmButton={TextButton({
            w.pendingDelete=emptyList()
            run("DEL"){
                val deleted=remove.filter{e->val f=File(dir,e.name);e.uri==""&&f.lastModified()==e.stamp&&f.length()==e.bytes&&f.delete()}
                w.selected-=deleted.map{it.id}.toSet();refresh()
                log(tr("已删除","Deleted")+" "+deleted.size+" / "+remove.size)
            }
        },enabled=free){Text(tr("删除","Delete"))}},dismissButton={TextButton({w.pendingDelete=emptyList()}){Text(tr("取消","Cancel"))}})
}

