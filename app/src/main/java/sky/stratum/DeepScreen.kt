package sky.stratum

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlin.math.*
import java.io.File

private data class Render(val image:ImageBitmap,val hist:Array<IntArray>,val roi:Boolean)

@Composable
internal fun DeepProject.Workspace(){
    val labels=if(rig.cfg["lang"]=="zh")listOf("选片","校准","配准","叠加","精修","导出","线性工具")
        else listOf("Select","Calibrate","Align","Stack","Develop","Export","Linear")
    var expand by remember {mutableStateOf(false)}
    var compare by remember {mutableStateOf(false)}
    var showMap by remember {mutableStateOf(false)}
    var showProjects by remember {mutableStateOf(current==null&&!running)}
    var confirm by remember {mutableStateOf(false)}
    var tab by androidx.compose.runtime.saveable.rememberSaveable {mutableIntStateOf(2)}
    var largePanel by remember {mutableStateOf(false)}
    var moving by remember(page,tab) {mutableStateOf(false)}
    var render by remember {mutableStateOf<Render?>(null)}
    var zoom by remember(current) {mutableFloatStateOf(1f)}
    var pan by remember(current) {mutableStateOf(Offset.Zero)}
    var area by remember {mutableStateOf(IntSize(1,1))}
    val night=rig.cfg.yes("night")
    val view=androidx.compose.ui.platform.LocalView.current
    DisposableEffect(running){val old=view.keepScreenOn;if(running)view.keepScreenOn=true;onDispose {view.keepScreenOn=old}}
    val source=samples
    val tweak=page>=4&&output!=null
    val subject=if(tweak)linearBase?:item else item
    val result=if(tweak)edit else Edit().set(11,.35)
    val sampleTool=tweak&&tab==0&&page==4&&professional&&result.values.drop(15)==Edit.defaults.drop(15)
    var model by remember(page,tab,id,professional){mutableStateOf(false)}
    val skyOnly=model&&!compare&&result.order>0
    val previewEdit=if(compare)Edit(values=Edit.defaults.take(15)+result.values.drop(15))else result
    val v=result.values
    val fw=(current?.let {it.w*it.bin}?:1.0)*(v[17]-v[15])
    val fh=(current?.let {it.h*it.bin}?:1.0)*(v[18]-v[16])
    val rotated=v[19].toInt()%2!=0
    val fit=min(area.width/(if(rotated)fh else fw),area.height/(if(rotated)fw else fh)).coerceAtLeast(.0001)
    val scale=(1.0/fit).toFloat().coerceAtLeast(1f)
    val roi=current?.source==output&&zoom>=scale&&tweak&&zoom>1f
    val centerX=.5f-pan.x/(fit*(if(rotated)fh else fw)*zoom).toFloat()
    val centerY=.5f-pan.y/(fit*(if(rotated)fw else fh)*zoom).toFloat()
    BackHandler {when {expand->expand=false;!running->close()}}
    LaunchedEffect(source,previewEdit,skyOnly,night,moving,roi,if(roi)pan else null,if(roi)zoom else null,area){
        if(source==null){render=null;return@LaunchedEffect}
        if(roi)delay(80)
        val file=output
        try {
            val value=withContext(Dispatchers.Default){
                val job=currentCoroutineContext().job
                val a=source.options(previewEdit,skyOnly)
                if(roi&&file!=null){
                    a[54]=centerX.toDouble();a[55]=centerY.toDouble()
                    a[56]=(area.width*scale/zoom).toDouble().coerceIn(1.0,2048.0)
                    a[57]=(area.height*scale/zoom).toDouble().coerceIn(1.0,2048.0)
                }else a[53]=if(moving)1024.0 else 2048.0
                val px=requireNotNull(Native.develop(arrayOf(file?.path.orEmpty()),if(roi&&file!=null)null else source.frame.data,a){job.isActive}){tr("预览渲染失败，请重新载入图像","Could not render preview. Reload image.")}
                val hist=Array(3){IntArray(128)}
                for(i in 2 until px.size){
                    if(i%8==2)for(c in 0..2)hist[c][(px[i] ushr (17-c*8)) and 127]++
                    if(night)px[i]=px[i] and -65536
                }
                Render(Bitmap.createBitmap(px,2,px[0],px[0],px[1],Bitmap.Config.ARGB_8888).asImageBitmap(),hist,roi)
            }
            render=value
        }catch(ex:Exception){if(isActive)status="! "+ex.message}
    }
    @Composable fun controls(){
        for(i in listOf(0,1,2,3,6,4,5))Key(if(i==6)"＋ "+labels[i] else "0"+(i+1)+"  "+labels[i],Modifier.width(112.dp),page==i,!running&&
            (i==0||group.isNotEmpty())&&(i<4||output!=null||i==6)){
            if(i>=4&&output!=null&&current?.source!=output)loadResult()
            page=i;compare=false;zoom=1f;pan=Offset.Zero
        }
    }
    @Composable fun panel(){
        Column(Modifier.fillMaxSize().background(Metal).padding(10.dp).verticalScroll(key(page,tab,running){rememberScrollState()}),
            verticalArrangement=Arrangement.spacedBy(8.dp)){
            Line {
                Key(if(page<3)tr("快速预览","Quick preview") else tr("简易","Basic"),Modifier.weight(1f),!professional,!running){
                    professional=false
                    if(page<3&&item?.kind==0&&chosen.isNotEmpty())draft()
                }
                Key(tr("专业","Pro"),Modifier.weight(1f),professional,!running){professional=true}
            }
            if(page in 4..5)render?.let { Histogram(it.hist,night) }
            if(running){
                Section(tr("处理中","PROCESSING"))
                Gauge(progress)
                Label(status,white,14,lines=4)
                Line {
                    Key(if(paused)tr("继续","Resume") else tr("暂停","Pause"),Modifier.weight(1f)){paused=!paused}
                    Key(tr("停止处理","Stop"),Modifier.weight(1f)){stop()}
                }
            }else key(page,id){
                when(page){
                    0->SelectPanel {showProjects=true}
                    1->CalibrationPanel()
                    2->AlignPanel()
                    3->StackOptions()
                    6->LinearPanel()
                    4->EditPanel(tab,{tab=it},{moving=it},model){model=!model}
                    5->{
                        if(rejection!=null)Key(tr("查看异常剔除图","Rejection map"),Modifier.fillMaxWidth()){showMap=true}
                        OutputPanel()
                    }
                }
                if(page<4&&group.isNotEmpty()){
                    if(page!=3&&item?.kind==0)Key(tr("预览叠加","Preview stack")+"   →",Modifier.fillMaxWidth(),true,chosen.isNotEmpty()){draft()}
                    if(page==3||item?.kind!=0)Key(if(item?.kind==0)tr("全尺寸处理","Full resolution") else tr("生成主校准帧","Create master"),
                        Modifier.fillMaxWidth(),true,chosen.isNotEmpty()){confirm=true}
                    if(output!=null)Key(tr("返回成片","View result"),Modifier.fillMaxWidth()){loadResult();page=4}
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Ink).safeDrawingPadding().padding(8.dp)){
        val wide=maxWidth>=860.dp&&maxWidth>maxHeight
        Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(7.dp)){
            Line {
                Key(if(expand)"↙" else "‹",enabled=!running||expand){if(expand)expand=false else close()}
                Column(Modifier.weight(1f)){
                    Label(tr("深空处理","DEEP SKY")+"   /   "+(subject?.target?.ifBlank {subject.camera.ifBlank {subject.photo.name}}?:"STRATUM"),accent,16,bold=true,lines=1)
                    Label(if(tweak)completed else "${chosen.size} / ${group.size}   ·   "+chosen.sumOf {it.seconds}.f(1)+" s",dim,12,lines=1)
                }
                if(tweak&&page!=6){
                    Key(tr("撤销","Undo"),enabled=history.isNotEmpty()&&!running){undo()}
                    Key(tr("重做","Redo"),enabled=redoHistory.isNotEmpty()&&!running){redo()}
                    Key(tr("对比","Before"),hot=compare){compare=!compare}
                }
                if(wide&&!expand)Key(if(night)"R+" else "R−",hot=night){rig.cfg["night"]=if(night)"0" else "1"}
                if(!expand)Key("⛶"){expand=true}
                if(tweak&&wide&&page!=6)Key(tr("导出","Export"),hot=true,enabled=!running){page=5;expand=false}
            }
            if(!wide&&!expand)Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(5.dp)){controls()}
            Row(Modifier.fillMaxWidth().weight(1f),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                if(wide&&!expand)Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(7.dp)){
                    controls()
                    Spacer(Modifier.height(12.dp))
                    Key(tr("工程","Projects"),Modifier.width(112.dp),enabled=!running){showProjects=true}
                }
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    Box(Modifier.weight(1f).fillMaxWidth().border(1.dp,Edge).clipToBounds().background(Color.Black)
                        .onSizeChanged {area=it}
                        .pointerInput(current,scale){detectTransformGestures {_,delta,factor,_->
                            val old=zoom;zoom=(zoom*factor).coerceIn(1f,max(8f,scale*4))
                            val off=pan*(zoom/old)+delta
                            val dx=max(0f,((if(rotated)fh else fw)*fit*zoom-area.width).toFloat()/2)
                            val dy=max(0f,((if(rotated)fw else fh)*fit*zoom-area.height).toFloat()/2)
                            pan=Offset(off.x.coerceIn(-dx,dx),off.y.coerceIn(-dy,dy))
                        }}.pointerInput(current,scale,sampleTool,edit.points,zoom,pan,page,mark,item?.id){
                            detectTapGestures(onDoubleTap={zoom=if(zoom==1f)scale else 1f;pan=Offset.Zero},
                                onPress={if(tweak){try {withTimeoutOrNull(320){tryAwaitRelease()}?:run {compare=true;tryAwaitRelease()}}finally{compare=false}} },
                                onTap={pt->if(page==2 && alignment==1 && mark in 0..1 && !running && item?.selected==true){
                                    val bitmap=render?.image?:return@detectTapGestures
                                    val gain=min(area.width.toFloat()/bitmap.width,area.height.toFloat()/bitmap.height)*zoom
                                    val x=(pt.x-area.width*.5-pan.x)/(bitmap.width*gain)+.5
                                    val y=(pt.y-area.height*.5-pan.y)/(bitmap.height*gain)+.5
                                    val shot=item?:return@detectTapGestures
                                    if(x in 0.0..<1.0 && y in 0.0..<1.0){
                                        anchors=anchors.toMutableList().apply {set(mark,shot.id+","+(x*shot.meta[0].toInt()-.5).coerceAtLeast(0.0)+","+(y*shot.meta[1].toInt()-.5).coerceAtLeast(0.0))}
                                        chooseAlignment(1)
                                    }
                                }else if(sampleTool&&zoom==1f){
                                    val x=(pt.x-area.width/2)/(fw*fit)+.5;val y=(pt.y-area.height/2)/(fh*fit)+.5
                                    if(x in 0.0..<1.0&&y in 0.0..<1.0){
                                        val points=edit.points.ifEmpty {source?.automatic.orEmpty()}
                                        val old=points.minByOrNull {hypot(it%1000-x*1000,it/1000-y*1000)}
                                        change(edit.copy(points=if(old!=null&&hypot(old%1000-x*1000,old/1000-y*1000)<35)points-old else points+((y*1000).toInt()*1000+(x*1000).toInt())))
                                    }
                                }})
                        },contentAlignment=Alignment.Center){
                        val frame=render
                        if(frame!=null)Canvas(Modifier.fillMaxSize()){
                            val bitmap=frame.image
                            val gain=if(frame.roi)zoom/scale else min(size.width/bitmap.width,size.height/bitmap.height)*zoom
                            val w=max(1,(bitmap.width*gain).roundToInt());val h=max(1,(bitmap.height*gain).roundToInt())
                            val off=if(frame.roi)Offset.Zero else pan
                            val x=((size.width-w)/2+off.x).roundToInt();val y=((size.height-h)/2+off.y).roundToInt()
                            drawImage(bitmap,dstOffset=IntOffset(x,y),dstSize=IntSize(w,h))
                            if(page==2&&alignment==1)item?.let {shot->
                                for(anchor in anchors.filter {it.startsWith(shot.id+",")}){
                                    val coords=anchor.split(',')
                                    val px=x+(coords[1].toFloat()+.5f)*w/shot.meta[0].toInt()
                                    val py=y+(coords[2].toFloat()+.5f)*h/shot.meta[1].toInt()
                                    drawCircle(Color.Red,9.dp.toPx(),Offset(px,py),style=androidx.compose.ui.graphics.drawscope.Stroke(1.5f))
                                }
                            }
                            if(sampleTool&&zoom==1f)for(id in edit.points.ifEmpty {source?.automatic.orEmpty()}){
                                drawCircle(Color.Red,6.dp.toPx(),Offset(x+(id%1000)*w/1000f,y+(id/1000)*h/1000f),style=androidx.compose.ui.graphics.drawscope.Stroke(1.5f))
                            }
                        }else Label(if(running)status else tr("打开工程或从图库选片","Open a project or select frames"),dim,15)
                        if(current!=null)Key(if(zoom==1f)"1:1" else tr("适屏","Fit"),Modifier.align(Alignment.BottomEnd).padding(6.dp)){zoom=if(zoom==1f)scale else 1f;pan=Offset.Zero}
                    }
                    if(!expand){
                        Label(status,if(status.startsWith("!"))console.warning else dim,13,lines=2)
                        if(page<=2&&group.isNotEmpty()&&!running)Film()
                    }
                }
                if(wide&&!expand)Box(Modifier.width(328.dp)){panel()}
            }
            if(!wide&&!expand){
                Key(if(largePanel)"⌄  "+labels[page] else "⌃  "+labels[page],Modifier.fillMaxWidth()){largePanel=!largePanel}
                Box(Modifier.fillMaxHeight(if(largePanel).62f else .34f)){panel()}
            }
        }
    }
    if(showMap)AlertDialog(onDismissRequest={showMap=false},title={Text(tr("异常剔除图","Rejection map"))},text={
        Column {
            rejection?.let {Image(it.asImageBitmap(),null,Modifier.fillMaxWidth(),colorFilter=if(night)ColorFilter.tint(Color.Red,BlendMode.Modulate)else null)}
            Label(tr("亮处剔除较多，可检查卫星和飞机轨迹。颜色表示剔除数量，不判断来源。","Bright areas show higher rejection counts. Inspect for trails. Source is not classified."),dim,lines=5)
        }
    },confirmButton={TextButton({showMap=false}){Text(tr("关闭","Close"))}})
    if(showProjects)AlertDialog(onDismissRequest={showProjects=false},title={Text(tr("处理工程","Projects"))},text={
        LazyColumn {if(projects.isEmpty())item {Label(tr("请从图库启动处理","Start from Files"))}
            items(projects){p->
                val title by produceState("",p){
                    value=withContext(Dispatchers.IO){runCatching {File(p,"title.txt").readText()}.getOrDefault("")}
                }
                if(title.isNotBlank())Label(title,white,14,lines=2)
                Key(java.text.SimpleDateFormat("yyyy-MM-dd  HH:mm:ss",java.util.Locale.US).format(java.util.Date(p.name.toLongOrNull()?:0)),
                    Modifier.fillMaxWidth(),id==p.name,!running){showProjects=false;open(p)}
            }}
    },confirmButton={TextButton({showProjects=false}){Text(tr("关闭","Close"))}})
    if(confirm)Review31({confirm=false})
}

@Composable private fun Histogram(hist:Array<IntArray>,night:Boolean){
    val colors=if(night)listOf(accent,dim,white)else listOf(accent,console.good,console.secondary)
    Canvas(Modifier.fillMaxWidth().height(76.dp).background(Ink)){
        val peak=max(1f,ln(1f+hist.maxOf {it.max()}))
        for((c,line) in hist.withIndex())for(i in 1..127){
            fun pt(j:Int)=Offset(j*size.width/127,size.height*(1-ln(1f+line[j])/peak))
            drawLine(colors[c],pt(i-1),pt(i),1.4f)
        }
    }
}

@Composable private fun DeepProject.Film(){
    var sorted by remember {mutableStateOf(false)}
    val g=group
    val indices=g.indices.toList()
    val order=if(sorted)indices.sortedByDescending {g[it].score} else indices
    val activeColor=accent
    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        Key(if(sorted)tr("质量","Score") else tr("时间","Time"),Modifier.height(78.dp),sorted){sorted=!sorted}
        LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
            items(order){i->
                val s=g[i]
                val b by produceState<ImageBitmap?>(null,s.id){
                    value=withContext(Dispatchers.IO){BitmapFactory.decodeFile(thumb(s).path)?.asImageBitmap()}
                }
                Box(Modifier.size(92.dp,78.dp).border(if(i==index)2.dp else 1.dp,if(i==index)activeColor else Edge).clickable {view(i)}){
                    b?.let { Image(it,null,Modifier.fillMaxSize().padding(2.dp),colorFilter=if(rig.cfg.yes("night"))ColorFilter.tint(Color.Red,BlendMode.Modulate)else null) }
                    Label((if(s.failure!="")"! " else if(s.selected)"✓ " else "× ")+(i+1),if(s.selected)white else accent,12,Modifier.align(Alignment.BottomStart).background(Ink).padding(2.dp))
                }
            }
        }
    }
}

@Composable private fun DeepProject.SelectPanel(projects:()->Unit){
    val g=group
    if(item?.kind==0){
        val count=g.count{it.selected}
        val exposure=g.filter{it.selected}.sumOf{it.seconds}
        Label(tr("已选 $count / ${g.size} 张亮场","Selected $count / ${g.size} lights")+"  ·  "+exposure.f(1)+" s",white,16,bold=true)
        if(!professional)Label(when{
            count==0 -> tr("当前没有选中照片。查看下方质量提示，再恢复要保留的亮场。","No lights selected. Check quality flags and restore the frames to keep.")
            all.any{it.kind==0&&it.group!=active} -> tr("有多组亮场，只处理当前组。请在下方选择分组。","Multiple groups. Only the current group will be processed.")
            else -> tr("快速预览不做校准。一键出片会先让你核对校准帧，再叠加和调色。","Preview skips calibration. Auto process lets you review calibration before stacking and stretching.")
        },dim,lines=4)
    }
    Key("Siril 1.4.5 · SSF / PixelMath",Modifier.fillMaxWidth()){siril.open()}
    AutomaticProcessing()
    if(professional&&g.isNotEmpty()){
        SequenceTools()
        if(item?.kind==0)SciencePanel()
    }
    Section(tr("素材分组","FRAME GROUPS"))
    val groups=all.groupBy {it.group}
    if(groups.size>1)LazyColumn(Modifier.heightIn(max=160.dp)){
        items(groups.values.toList()){list->
            val s=list.first()
            Key(deepTypes[s.kind]+"  "+s.target+"  "+s.seconds.f(1)+"s "+s.meta[10]+"  × "+list.size,Modifier.fillMaxWidth(),s.group==active){switch(s.group)}
        }
    }
    item?.let {s->
        Label(s.photo.name,white,13)
        Label(s.camera+"  "+s.meta[0]+" × "+s.meta[1]+"   "+when(s.cfa.length){36->"X-TRANS";4->"BAYER";else->if(s.meta[2]=="3")"RGB" else "MONO"}+
            "   O"+s.offset.ifBlank {"?"}+"  "+s.meta[10]+"  "+s.seconds.f(2)+"s  "+s.meta[8]+"  "+(s.meta[9].ifBlank {"—"})+"°C",dim,12,lines=3)
        if(s.kind==0){
            val flags=remember(g,s.id){qualityFlags(s,referenceQuality(g))}
            if(flags.isNotEmpty())Label(tr("建议复核","Review")+" · "+flags.joinToString(" / "){tr(it.first,it.second)},console.warning,lines=4)
            val c=accent
            Canvas(Modifier.fillMaxWidth().height(48.dp).background(Ink)){
                val peak=g.maxOf {it.score}.coerceAtLeast(1e-9)
                val dx=size.width/g.size
                for(i in g.indices){
                    val h=(size.height*g[i].score/peak).toFloat()
                    drawRect(if(i==index)c else c.copy(alpha=if(g[i].selected).6f else .16f),Offset(i*dx,size.height-h),Size(max(1f,dx-2),h))
                }
            }
            Label("★ "+s.stars.size+"   HFR "+s.hfr.f()+"   FWHM ≈ "+s.width.f()+" px\n"+
                tr("圆度 ","Round ")+s.round.f()+"   BG "+s.bg.f(1)+"   σ "+s.noise.f()+"  "+s.guide,dim,13,lines=4)
            if(professional){
                val cells=fieldCells(s.meta[0].toInt()/s.bin.toInt(),s.meta[1].toInt()/s.bin.toInt(),s.stars)
                Label("HFR  /  "+cells.joinToString("  "){it.hfr?.f(1)?:"—"},dim)
            }
        }
        Line {listOf(100,0,80,50).forEach {n->
            Key(when(n){0->tr("推荐","Auto");100->tr("全部","All");else->"$n%"},Modifier.weight(1f)){select(n)}
        }}
        Line {
            Key(if(s.selected)tr("排除此帧","Exclude") else tr("恢复此帧","Restore"),Modifier.weight(1f)){update(listOf(s.copy(selected=!s.selected)))}
            Key(deepTypes[s.kind]+" ›",Modifier.weight(1f)){val next=s.cycleKind();update(listOf(next));switch(next.group)}
        }
        if(professional)Key(tr("整组切换类型","Cycle group type")+"  ›",Modifier.fillMaxWidth()){
            val next=g.map {it.cycleKind()}
            update(next);switch(next.first().group)
        }
    }
    if(warnings.isNotEmpty())Label("! "+warnings.take(3).joinToString("\n"),accent,lines=5)
    Key(tr("打开已保存工程","Open saved project"),Modifier.fillMaxWidth()){projects()}
}

@Composable private fun DeepProject.CalibrationPanel(){
    Section(tr("传感器校准库","SENSOR MASTERS"))
    val base=ref?:item?:return
    Label(tr("暗场和暗平场最大温差","Maximum dark / dark-flat ΔT")+" · "+temperatureLimit.f(1)+" °C")
    Slider(temperatureLimit.toFloat(),{changeGap(it.toDouble())},valueRange=0f..10f,steps=19)
    Label(tr("同一主暗场或暗平场内温差最多 0.5°C，选择 0°C 可精确匹配。","Master dark and dark-flat spread is capped at 0.5°C. Select 0°C for exact matching."),dim,lines=3)
    Key(tr("要求温度和偏移都有记录","Require known temperature and offset"),Modifier.fillMaxWidth(),requireThermal){requireThermal=!requireThermal;invalidate()}
    if(base.offset.isBlank())Label(tr("原片未提供 Offset，仅匹配同样缺少该值的素材，请核对偏移。","Unknown offset. Verify matching inputs manually."),accent,lines=3)
    if(base.meta[9].isEmpty()||base.camera.isEmpty()||base.meta[8].isEmpty())Label(tr("元数据不全，请核对温度、相机与增益","Verify missing temperature, camera or gain"),console.warning,lines=3)
    if(base.kind==0){
        val temps=chosen.mapNotNull{it.degrees}
        if(temps.distinct().size>1)Label(tr("亮场温度","Light temperatures")+" ${temps.min()} … ${temps.max()} °C · "+
            tr("暗场需满足整组温差上限。","Darks must match the whole group."),dim,lines=3)
    }
    val proposal=plan31(base)
    rig.Mode31(proposal.base,proposal.mode){flatOverride=it;preferences31=emptyMap();invalidate()}
    rig.Match31(proposal){k,key->preferences31=preferences31+(k to key);invalidate()}
    ResetUnavailable(proposal)
    Strip31{for(k in 1..4)Key(rig.type31(k),hot=k !in disabled){
        disabled=if(k in disabled)disabled-k else disabled+k;invalidate()
    }}
    Key(tr("校准管理与补拍","Calibration library and reshoots"),Modifier.fillMaxWidth()){
        rig.wall.deskTab=3;rig.wall.inDesk=true
    }
    if(lastCal!="")Label(tr("上次使用","Last run")+" · "+lastCal,dim,lines=6)
    Section(tr("合成主帧","MASTER METHOD"))
    Line {for((k,s) in listOf(0 to tr("均值","Mean"),3 to tr("中位","Median"),2 to "Winsor")){
        Key(s,Modifier.weight(1f),masterMode==k){masterMode=k;invalidate()}
    }}
    MasterKey()
    Label(tr("已保存主帧","Saved masters")+" · "+masterFiles.size,dim)
    if(professional)masterFiles.forEach { (s,_)->Label(deepTypes[s.kind]+" "+s.camera+" "+s.seconds.f()+"s  "+s.meta[10]+"  O"+s.offset.ifBlank{"?"}+"  "+s.meta[9]+"°C",dim,12)}
}

@Composable private fun DeepProject.AlignPanel(){
    Section(tr("配准方式","REGISTRATION"))
    Line {
        listOf(tr("星点","Stars"),tr("彗核","Comet"),tr("月面行星","Surface")).forEachIndexed {i,label->
            Key(label,Modifier.weight(1f),alignment==i){chooseAlignment(i)}
        }
    }
    if(alignment==1){
        Label(tr("选首帧，按 A 后点彗核。选末帧，按 B 后再点。先按恒星配准，再按拍摄时间匀速插值。","Select the first frame, press A and tap the nucleus. Repeat on the last with B. Linear motion after star alignment."),lines=6)
        for(i in 0..1){
            val name=group.firstOrNull {anchors[i].startsWith(it.id+",")}?.photo?.name.orEmpty()
            Key("AB"[i]+" · "+name,Modifier.fillMaxWidth(),mark==i,item?.selected==true){mark=if(mark==i)-1 else i}
        }
        Key(tr("缺时间时按组内顺序等间隔","Assume evenly spaced group order"),Modifier.fillMaxWidth(),equalSpacing){equalSpacing=!equalSpacing;chooseAlignment(1)}
    }
    if(alignment==2)Label(tr("亮度互相关，仅平移。位移应小于短边的 1/6。","Luminance correlation. Translation below 1/6 of short edge."),lines=3)
    Label(tr("参考帧","Reference")+"  /  "+(ref?.photo?.name?:"—"))
    Line {
        Key(tr("自动","Automatic"),Modifier.weight(1f)){reference="";invalidate()}
        Key(tr("设为参考","Use current"),Modifier.weight(1f),enabled=item?.selected==true){reference=item!!.id;invalidate()}
    }
    if(alignment!=2)Label(tr("缩略图匹配 · 原始质心 · RANSAC","Proxy · native centroids · RANSAC"),dim)
    for(s in chosen)if(s.failure.isNotEmpty()||s.fit!=null){
        Label(s.photo.name+"   "+(s.fit?.let { if(it.hits<0)"NCC "+it.rms.f(3) else "★ "+it.hits+"  RMS "+it.rms.f(3)+" px" }?:s.failure),if(s.fit==null)accent else dim)
    }
}

@Composable private fun DeepProject.Summary(){
    val base=ref?:return
    val good=chosen.filter {it.failure.isBlank()}
    Label(deepTypes[base.kind]+"   "+good.size+" / "+chosen.size+"   "+good.sumOf {it.seconds}.f(1)+" s")
    Label(base.meta[0]+" × "+base.meta[1]+"   "+StackMethod.from(if(base.kind==0)mode else masterMode).label)
    if(base.kind==0&&linear.zoom>0)Label("Drizzle ×"+linear.zoom+"  ·  "+ceil(linear.zoom*base.meta[0].toInt()).toInt()+" × "+ceil(linear.zoom*base.meta[1].toInt()).toInt(),accent)
    if(base.kind==0)rig.Match31(plan31(base))
    if(base.meta[9].isBlank())Label(tr("缺少温度，请核对校准帧","Temperature unknown · verify masters"),accent)
    if(good.size<5)Label(tr("少于 5 张，异常剔除回退为均值","Fewer than 5 samples · clipping uses mean"),dim,lines=3)
    Label(tr("预计新增空间","Further storage")+" ≥ "+(estimate/1e9).f()+" GB   /   "+(rig.dir.usableSpace/1e9).f(1)+" GB",dim,lines=3)
    if(secondsEstimate>0)Label(tr("图块测速，预计叠加约 ","Tile estimate · integration ≈ ")+max(1,ceil(secondsEstimate).toInt())+" s",console.good)
    if(good.size!=chosen.size)Label(tr("配准失败","Failed")+" × "+(chosen.size-good.size),accent)
}

@Composable private fun DeepProject.StackOptions(){
    Section(tr("叠加方案","INTEGRATION"))
    for((i,name) in listOf(
        StackMethod.MEAN.code to tr("快速  /  归一化均值","Fast  /  Mean"),
        StackMethod.SIGMA.code to tr("标准  /  Sigma","Standard  /  Sigma"),
        StackMethod.WINSOR.code to tr("高质量  /  Winsorized σ","Quality  /  Winsorized σ"),
        StackMethod.LINEAR_FIT.code to tr("线性拟合剔除  /  Linear Fit","Linear Fit Clipping"),
        StackMethod.MEDIAN.code to tr("中位数","Median"),
        StackMethod.MAD.code to tr("中位绝对偏差  /  MAD","MAD clipping"),
        StackMethod.GESDT.code to "GESDT · α 0.05 · ≤ 20%",
        StackMethod.LEAST_SQUARES.code to tr("线性拟合 · 最小二乘","Linear Fit · least squares")
    )){
        Key(name,Modifier.fillMaxWidth(),mode==i){mode=i;invalidate()}
    }
    Section("DRIZZLE")
    Line {
        listOf(0.0,1.0,1.5,2.0).forEach {z->
            Key(if(z==0.0)tr("关","Off")else z.toString()+"×",Modifier.weight(1f),linear.zoom==z){
                settings(linear.copy(zoom=z));invalidate()
            }
        }
    }
    if(linear.zoom>0){
        Label("Pixfrac   "+linear.fraction.f(2))
        Slider(linear.fraction.toFloat(),{settings(linear.copy(fraction=it.toDouble()));invalidate()},valueRange=.2f..1f)
        if(!ref?.cfa.isNullOrBlank())Key(tr("CFA 直接重建","CFA drizzle"),Modifier.fillMaxWidth(),linear.cfa){
            settings(linear.copy(cfa=!linear.cfa));invalidate()
        }
        Label(tr("请使用有抖动的多帧序列。CFA 或较小的 Pixfrac 可能留下空洞，请查看成片覆盖率。","Use dithered frames. CFA or a small drop may leave gaps. Check final coverage."),accent,lines=5)
    }
    if(professional)AdvancedStack()
    if(professional&&mode in listOf(1,2,4,5,7)){
        Label("σ− "+low.f(1));Slider(low.toFloat(),{low=it.toDouble();invalidate()},valueRange=1.5f..6f)
        Label("σ+ "+high.f(1));Slider(high.toFloat(),{high=it.toDouble();invalidate()},valueRange=1.5f..6f)
    }
    Summary()
}

@Composable private fun DeepProject.EditPanel(tab:Int,choose:(Int)->Unit,moving:(Boolean)->Unit,model:Boolean,toggleModel:()->Unit){
    val values=edit.values
    var previous by remember {mutableStateOf<Edit?>(null)}
    fun changeAt(i:Int,d:Double){change(edit.set(i,d))}
    @Composable fun adjust(i:Int,name:String,min:Float,max:Float){
        Row(verticalAlignment=Alignment.CenterVertically){
            Label(name+"   "+values[i].f(2),white,14,Modifier.weight(1f).pointerInput(i){detectTapGestures(onDoubleTap={changeAt(i,Edit.defaults[i])})})
            Key("−"){changeAt(i,(values[i]-(max-min)/100).coerceAtLeast(min.toDouble()))}
            Key("＋"){changeAt(i,(values[i]+(max-min)/100).coerceAtMost(max.toDouble()))}
        }
        Slider(values[i].toFloat(),{
            if(previous==null)previous=edit
            moving(true);change(edit.set(i,it.toDouble()),false)
        },onValueChangeFinished={previous?.let {commitEdit(it)};previous=null;moving(false);saveLater()},valueRange=min..max)
    }
    Line {
        for((n,name) in (if(rig.cfg["lang"]=="zh")listOf("自然","星云","星系")else listOf("Sky","Nebula","Galaxy")).withIndex())
            Key(name,Modifier.weight(1f)){change(edit.preset(n))}
    }
    var manage by remember {mutableStateOf(false)}
    Key(tr("我的精修预设","My presets"),Modifier.fillMaxWidth()){manage=true}
    if(manage)rig.Sheet(tr("精修预设","Develop presets"),{manage=false}){
        Label(tr("保存色彩、拉伸、降噪、曲线与细节，保留本图的裁切和背景采样。","Color, stretch, curves and details only. Keeps local crop and sky samples."),dim,lines=4)
        rig.NamedPresets("develop",{saveLook()}){loadLook(it);manage=false}
    }
    if(!professional){
        adjust(3,tr("拉伸","Stretch"),.1f,60f)
        adjust(9,tr("饱和度","Saturation"),0f,2f)
        adjust(11,tr("降噪","Denoise"),0f,1f)
    }else{
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(3.dp)){
            val names=if(rig.cfg["lang"]=="zh")listOf("背景","色彩","拉伸","细节","构图") else listOf("Sky","RGB","Tone","Detail","Crop")
            names.forEachIndexed {i,name->Key(name,hot=i==tab){choose(i)}}
        }
        when(tab){
            0->{
                Line {for(i in 0..3)Key(if(i==0)tr("关闭","Off") else "$i",Modifier.weight(1f),edit.order==i){change(edit.copy(order=i))}}
                Line {
                    Key("RBF",Modifier.weight(1f),edit.order==4){change(edit.copy(order=4))}
                    Key(tr("查看背景","Sky model"),Modifier.weight(2f),model,edit.order>0){toggleModel()}
                }
                if(edit.order==4)GradeControl(55,tr("平滑","Smooth"),0f..1f,moving)
                if(edit.order>0)Line {
                    val div=edit.grade.at(56)>0
                    Key(tr("减法去渐变","Subtract"),Modifier.weight(1f),!div){change(edit.copy(grade=edit.grade.set(56,0.0)))}
                    Key(tr("除法去暗角","Divide"),Modifier.weight(1f),div){change(edit.copy(grade=edit.grade.set(56,1.0)))}
                }
                if(model&&edit.order>0)Label(tr("正在查看背景模型，导出仍为成片。","Sky model preview only."),accent,lines=2)
                Key(tr("背景中和","Neutralize sky"),Modifier.fillMaxWidth(),edit.neutral){change(edit.copy(neutral=!edit.neutral))}
                Key(tr("自动采样","Auto sample")+"  × "+(samples?.automatic?.size?:0),Modifier.fillMaxWidth()){change(edit.copy(points=emptyList()))}
                Label(tr("未裁剪的适屏视图中，点按添加或移除背景采样点。","Tap to add or remove samples on the uncropped fitted view."),dim,lines=4)
            }
            1->{
                for(i in 0..2)adjust(6+i,listOf("R","G","B")[i],.2f,2f)
                Curves(moving)
                adjust(9,tr("饱和度","Saturation"),0f,2f);adjust(10,"SCNR",0f,1f)
                Key(tr("SCNR 保亮度","SCNR preserve lightness"),Modifier.fillMaxWidth(),edit.grade.at(57)>0){
                    change(edit.copy(grade=edit.grade.set(57,if(edit.grade.at(57)>0)0.0 else 1.0)))
                }
                Section(tr("按色相饱和度","HUE SATURATION"))
                val hueNames=if(rig.cfg["lang"]=="zh")listOf("红","黄","绿","青","蓝","品红") else listOf("Red","Yellow","Green","Cyan","Blue","Magenta")
                hueNames.forEachIndexed {k,hName->GradeControl(58+k,hName,0f..2f,moving)}
            }
            2->{
                Line {listOf("MTF","Asinh","GHS").forEachIndexed {i,name->Key(name,Modifier.weight(1f),values[4].toInt()==i){changeAt(4,i.toDouble())}}}
                Key(tr("自动拉伸","Auto stretch"),Modifier.fillMaxWidth()){change(edit.copy(values=Edit.defaults.take(6)+values.drop(6)))}
                adjust(0,tr("黑场","Black")+" σ",-6f,4f);adjust(1,tr("白场","White"),.2f,5f)
                adjust(2,tr("中间调","Midtone"),.01f,.99f)
                if(values[4]>0)adjust(3,"D",.1f,60f)
                if(values[4]==2.0){
                    GradeControl(0,tr("形状 B","Shape B"),-5f..15f,moving)
                    adjust(5,"SP",0f,1f)
                    GradeControl(1,tr("暗部 LP","Shadow LP"),0f..1f,moving)
                    GradeControl(2,tr("高光 HP","Highlight HP"),0f..1f,moving)
                    Label("LP "+min(values[5],edit.grade.v[1]).f()+"   ≤ SP ≤   HP "+max(values[5],edit.grade.v[2]).f(),dim)
                    Line {
                        Key(tr("反向 GHS","Inverse"),Modifier.weight(1f),edit.grade.v[3]>0){
                            change(edit.copy(grade=edit.grade.set(3,1-edit.grade.v[3])))
                        }
                        Key(tr("仅亮度","Luma"),Modifier.weight(1f),edit.grade.v[4]>0){
                            change(edit.copy(grade=edit.grade.set(4,1-edit.grade.v[4])))
                        }
                    }
                }
            }
            3->{
                val deep=edit.grade.v[5]>2
                Key(tr("五层小波","Five scales"),Modifier.fillMaxWidth(),deep){
                    change(edit.copy(grade=edit.grade.set(5,if(deep)2.0 else 5.0)))
                }
                if(deep){
                    var level by remember {mutableIntStateOf(0)}
                    Line {for(i in 0..4)Key((1 shl i).toString(),Modifier.weight(1f),level==i){level=i}}
                    Label(tr("尺度","Scale")+"  "+(1 shl level)+" px",dim)
                    GradeControl(6+level,tr("抑制噪声","Denoise"),0f..1f,moving)
                    GradeControl(11+level,tr("增强细节","Detail"),-1f..2f,moving)
                }else{
                    adjust(11,tr("小波降噪","Wavelet noise"),0f,1f)
                    adjust(12,tr("细节","Fine"),0f,1f);adjust(13,tr("结构","Coarse"),0f,1f)
                }
                adjust(14,tr("星点保护","Protect stars"),0f,1f)
                Section("CLAHE")
                GradeControl(16,tr("局部对比","Contrast"),0f..1f,moving)
                GradeControl(17,tr("限幅","Clip limit"),1f..8f,moving)
                Line {for(n in listOf(4,8,16))Key("$n × $n",Modifier.weight(1f),edit.grade.v[18]==n.toDouble()){
                    change(edit.copy(grade=edit.grade.set(18,n.toDouble())))
                }}
            }
            4->{
                Line {
                    Key("90°",Modifier.weight(1f)){changeAt(19,(values[19]+1)%4)}
                    Key("↔",Modifier.weight(1f),values[20]>0){changeAt(20,1-values[20])}
                    Key("↕",Modifier.weight(1f),values[21]>0){changeAt(21,1-values[21])}
                }
                Key(tr("裁至共同覆盖区","Crop to overlap"),Modifier.fillMaxWidth()){autoCrop()}
                adjust(15,tr("左","Left"),0f,.49f);adjust(16,tr("上","Top"),0f,.49f)
                adjust(17,tr("右","Right"),.51f,1f);adjust(18,tr("下","Bottom"),.51f,1f)
            }
        }
    }
    Key(tr("重置调整","Reset edits"),Modifier.fillMaxWidth()){change(Edit())}
}

@Composable private fun DeepProject.OutputPanel(){
    var format by androidx.compose.runtime.saveable.rememberSaveable {mutableIntStateOf(0)}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")){uri->
        if(uri!=null)export(uri,min(2,format),format==3)
    }
    Section(tr("保存成片","OUTPUT"))
    Label(report,dim,lines=4)
    var warning by remember {mutableStateOf<(() ->Unit)?>(null)}
    fun launch(action:()->Unit){if(rig.cfg.yes("night"))warning=action else action()}
    warning?.let {act->AlertDialog(onDismissRequest={warning=null},title={Text(tr("系统窗口可能亮屏","System window may be bright"))},
        confirmButton={TextButton({warning=null;act()}){Text(tr("继续","Continue"))}},dismissButton={TextButton({warning=null}){Text(tr("取消","Cancel"))}})}
    val ready=output!=null&&current?.source==output
    Key(tr("快速保存 JPEG","Quick save JPEG")+" · Pictures/STRATUM",Modifier.fillMaxWidth(),true,ready){directExport(false)}
    Key(tr("分享 JPEG · 2048 px","Share JPEG · 2048 px"),Modifier.fillMaxWidth(),enabled=ready){launch {directExport(true)}}
    Label(tr("FITS 保留线性数据。TIFF 和 JPEG 包含精修，不含夜视红色。","FITS stays linear. TIFF and JPEG include edits without night red."),dim,lines=4)
    val labels=listOf(tr("线性 FITS · 32 位","Linear FITS · 32 bit"),"TIFF · RGB 16 bit","JPEG · Q95",tr("另存小图 · 2048 px","Small JPEG · 2048 px"))
    labels.forEachIndexed {i,s->Key(s,Modifier.fillMaxWidth(),enabled=output!=null&&current?.source==output){
        format=i
        launch {picker.launch(output!!.nameWithoutExtension+"."+listOf("fits","tif","jpg","jpg")[i])}
    }}
    Key(tr("回到查看器解析星图","Open in viewer for solving"),Modifier.fillMaxWidth()){
        val file=output?:return@Key
        close();rig.run("DEEP FITS"){show(file)}
    }
    Label(tr("工程自动保存。导出后在当前观测清单记录文件和总曝光。","Project autosaved. Export adds file and exposure to the current observing list."),dim,lines=4)
}

@Composable private fun DeepProject.LinearPanel(){
    val v=linear
    val full=Modifier.fillMaxWidth()
    Key("Siril 1.4.5 · SSF / PixelMath",full){siril.open()}
    var choose by remember {mutableIntStateOf(-1)}
    val tools=listOf(tr("通道合成","Compose"),tr("光度校色","PCC"),tr("反卷积","Deconvolve"),"PixelMath",
        tr("星点分离","Stars"),tr("去条纹","Deband"),tr("双窄带","Dual band"))
    for(row in listOf(listOf(0,1,6),listOf(2,3),listOf(4,5)))Line {
        for(i in row)Key(tools[i],Modifier.weight(1f),v.tool==i){
            settings(v.copy(tool=i));linearInfo=""
            if(current?.source!=output)loadResult()
        }
    }
    @Composable fun param(name:String,d:Double,range:ClosedFloatingPointRange<Float>,update:(Double)->Unit){
        Label(name+"   "+d.f(2))
        Slider(d.toFloat(),{update(it.toDouble())},valueRange=range)
    }
    val channels=remember(all){mono}
    if(v.tool>0&&output==null)Label(tr("请先在叠加页生成线性成片。单张也可以。","Integrate one or more frames first."),accent,lines=3)
    when(v.tool){
        0->{
            Line {
                listOf("LRGB","SHO","HOO").forEachIndexed {i,p->
                    Key(p,Modifier.weight(1f),v.palette==i){settings(v.copy(palette=i,names=List(4){""}))}
                }
            }
            Label(tr("使用相同画幅的单色 FITS。可从图库的「通道合成」载入叠加成片。","Use matching mono FITS. Open stacked results via Compose in Files."),dim,lines=4)
            val labels=listOf(listOf("R","G","B","L · "+tr("可选","optional")),listOf("S II → R","Hα → G","O III → B"),listOf("Hα → R","O III → G+B"))[v.palette]
            labels.forEachIndexed {i,c->
                val file=channels.find {it.id==v.names[i]}
                Key(c+"   "+(file?.photo?.name?:"＋"),full,file!=null,channels.isNotEmpty()){choose=i}
            }
            if(choose>=0)AlertDialog(onDismissRequest={choose=-1},title={Text(labels[choose])},text={
                LazyColumn { items(channels){s->
                    Key(s.meta[10]+"  "+s.photo.name+"   "+s.meta[0]+" × "+s.meta[1],full,s.id==v.names[choose]){
                        chooseChannel(choose,s);choose=-1
                    }
                }}
            },confirmButton={TextButton({
                settings(v.copy(names=v.names.toMutableList().apply {set(choose,"")}));choose=-1
            }){Text(tr("清空","Clear"))}})
            Key(tr("自动星点配准","Align stars"),full,v.align){settings(v.copy(align=!v.align))}
            if(v.palette==0&&v.names[3].isNotBlank())param("L",v.mix,0f..1f){settings(v.copy(mix=it))}
            for(i in 0..2)param("RGB"[i].toString(),v.gains[i],.1f..4f){
                settings(v.copy(gains=v.gains.toMutableList().apply {set(i,it)}))
            }
        }
        1->{
            Label(tr("线性 RGB · 使用离线盲解索引。PCC 用星表色指数估算，SPCC 使用导入的光谱与响应曲线。","Linear RGB and offline solve required. PCC uses color indices. SPCC integrates imported spectra and responses."),lines=5)
            CatalogPanel()
        }
        2->{
            Section("RICHARDSON–LUCY")
            val psfs=listOf(tr("高斯","Gaussian"),"Moffat","Airy",tr("实测星点","Measured"))
            repeat(2){row->Line {
                for(i in row*2..row*2+1)Key(psfs[i],Modifier.weight(1f),v.psf==i){settings(v.copy(psf=i))}
            }}
            val f=current
            if(v.psf!=3&&f!=null&&f.source==output&&f.stars.isNotEmpty())Key(tr("从星点估计 PSF","Estimate PSF from stars"),full){
                settings(v.copy(sigma=(f.hfr/1.177).coerceIn(.35,4.0)))
            }
            if(v.psf==1)param("Moffat β",v.beta,1.2f..8f){settings(v.copy(beta=it))}
            if(v.psf==3)Label(tr("从全图测量至少 3 颗孤立星，估计非对称 PSF。","Uses ≥3 isolated stars to estimate an asymmetric PSF."),dim,lines=3)
            else param("PSF σ  /  px",v.sigma,.35f..4f){settings(v.copy(sigma=it.coerceAtLeast(.35)))}
            param(tr("迭代","Iterations"),v.steps.toDouble(),1f..24f){settings(v.copy(steps=it.roundToInt()))}
            param(tr("正则化","Regularization"),v.regularize,0f..1f){settings(v.copy(regularize=it))}
            param(tr("噪声阻尼 σ","Noise damping σ"),v.damping,0f..5f){settings(v.copy(damping=it))}
            Label(tr("先试算。迭代过多容易产生星点光环。","Test first. Too many iterations may cause halos."),dim,lines=3)
        }
        3->{
            var variable by remember {mutableIntStateOf(-1)}
            Label(tr("X、Y、Z 可选择图库内已对齐的同尺寸 FITS，按当前通道计算，单色输入共用。","Bind aligned same-size FITS from Files to X, Y, Z. Mono applies to all channels."),dim,lines=4)
            Label(tr("统计函数 median / mad / mean / stddev 支持 \$T、RGB、XYZ。大图按网格取样。另有 pi、tan、atan2、mod、floor、round 等。","median / mad / mean / stddev on \$T, RGB or XYZ. Large images use grid samples. Also pi, tan, atan2, mod, floor, round."),dim,lines=5)
            for(i in 0..2)Key("XYZ"[i].toString()+"   "+v.variables[i].ifEmpty {"＋"},full,i in pixelVariables(v.formula)){variable=i}
            if(variable>=0)AlertDialog(onDismissRequest={variable=-1},title={Text("PixelMath · "+"XYZ"[variable])},text={
                LazyColumn {items(rig.files.filter {it.extension.lowercase() in listOf("fits","fit")}){file->
                    Key(file.name,full,v.variables[variable]==file.name){
                        settings(v.copy(variables=v.variables.toMutableList().apply {set(variable,file.name)}));variable=-1
                    }
                }}
            },confirmButton={TextButton({settings(v.copy(variables=v.variables.toMutableList().apply {set(variable,"")}));variable=-1}){Text(tr("清空","Clear"))}})
            OutlinedTextField(v.formula,{if(it.length<=1538)settings(v.copy(formula=it))},full,
                label={Text(tr("线性像素表达式","Expression"))},minLines=2,maxLines=6)
            Label(tr("原始数值 · \$T 当前通道，L 亮度。三式用分号分隔。","Native units · \$T current channel, L luma. Separate RGB with semicolons."),lines=4)
            Line {
                Key("1:1",Modifier.weight(1f)){settings(v.copy(formula="\$T"))}
                Key("1.2×",Modifier.weight(1f)){settings(v.copy(formula="1.2*\$T"))}
                Key("SCNR",Modifier.weight(1f)){settings(v.copy(formula="R;min(G,(R+B)/2);B"))}
                Key("Mono",Modifier.weight(1f)){settings(v.copy(formula="L"))}
            }
            Label("+ − * / ^ < > =   R G B L\nmin max pow clamp iif abs sqrt log log10 exp asinh sin cos",dim,lines=4)
        }
        4->{
            val modes=listOf(tr("分离","Split"),tr("缩星","Shrink"),tr("星层","Stars"),tr("蒙版","Mask"),tr("重新合成","Recombine"))
            for(row in listOf(0..2,3..4))Line {
                for(i in row)Key(modes[i],Modifier.weight(1f),v.starMode==i,i!=4||starLayer!=null){settings(v.copy(starMode=i))}
            }
            if(v.starMode==4){
                Label(starLayer?.name?:tr("请先分离星点","Split stars first"),accent,lines=3)
            }else{
                param(tr("检测阈值 σ","Threshold σ"),v.threshold,2f..12f){settings(v.copy(threshold=it))}
                param(tr("蒙版半径","Mask radius"),v.maskScale,.5f..2f){settings(v.copy(maskScale=it))}
                if(v.starMode==1)param(tr("星点尺寸","Size"),v.shrink,.35f..1f){settings(v.copy(shrink=it))}
            }
            if(v.starMode==4||v.starMode==1)param(tr("星点亮度","Star gain"),v.starGain,0f..2f){settings(v.copy(starGain=it))}
            Label(tr("分离会保存无星图和星层。请检查紧凑星云、星系核心及亮星残留。","Split saves both layers. Inspect compact nebulae, galaxy cores and bright stars."),dim,lines=4)
        }
        5->{
            Line {
                listOf(tr("横向","Rows"),tr("纵向","Columns"),tr("双向","Both")).forEachIndexed {i,s->
                    Key(s,Modifier.weight(1f),v.axis==i){settings(v.copy(axis=i))}
                }
            }
            param(tr("去除强度","Amount"),v.bandStrength,0f..1.5f){settings(v.copy(bandStrength=it))}
            param(tr("趋势半径 px","Trend radius px"),v.bandRadius.toDouble(),3f..120f){settings(v.copy(bandRadius=it.roundToInt()))}
            Label(tr("先试算，避免削弱同方向的大面积星云细节。","Inspect aligned nebulosity before applying."),dim,lines=3)
        }
        6->{
            Label(tr("请使用双窄带滤镜的 RGB 叠加图。自动提取红通道 Hα 与绿蓝通道 OIII，各保存为一份单色 FITS。","Use dual-band RGB. Saves Hα from R and OIII from G/B as separate mono FITS."),lines=5)
            Key(tr("匹配蓝绿背景与尺度","Match blue to green"),full,v.equalize){settings(v.copy(equalize=!v.equalize))}
            param(tr("OIII 蓝通道占比","OIII blue fraction"),v.blue,0f..1f){settings(v.copy(blue=it))}
            Label(tr("中心试算显示 Hα","Test crop shows Hα"),dim)
        }
    }
    val needsRgb=v.tool==1||v.tool==6
    val monoOutput=current?.source==output&&current?.color==false||lastLayer?.name?.startsWith("Deep-OIII-")==true
    if(output!=null&&needsRgb&&monoOutput)Label(tr("当前结果是单色图。请选择彩色成片或撤销上一步。","Mono result. Choose an RGB stack or undo the last step."),accent,lines=3)
    val ok=if(v.tool==0)v.names.take(if(v.palette==2)2 else 3).all {it.isNotEmpty()}
        else output!=null&&!(needsRgb&&monoOutput)&&!(v.tool==4&&v.starMode==4&&starLayer==null)
    lastLayer?.let {file->
        val oxygen=file.name.startsWith("Deep-OIII-")
        Line {
            Key(if(oxygen)"OIII" else tr("查看星层","View stars"),Modifier.weight(1f),current?.source==file){showLayer(file)}
            if(oxygen)Key(tr("转入 HOO","Open HOO"),Modifier.weight(1f)){startHoo()}
            else Key(tr("重新合成","Recombine"),Modifier.weight(1f)){loadResult();settings(v.copy(tool=4,starMode=4))}
        }
    }
    Line {
        Key(tr("中心试算","Test crop"),Modifier.weight(1f),enabled=ok){runLinear(true)}
        Key(tr("生成新版","Apply"),Modifier.weight(1f),true,ok){runLinear(false)}
    }
    if(linearInfo.isNotEmpty())Label(linearInfo,accent,lines=5)
    if(output!=null&&current?.source!=output)Key(tr("返回完整图像","Full view"),full){loadResult()}
    if(versions.isNotEmpty())Key(tr("撤销线性处理","Undo linear")+"  ·  "+versions.size,full){undoLinear()}
}
