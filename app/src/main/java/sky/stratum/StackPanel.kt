package sky.stratum

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*

internal class Reduction(rig:Rig) {
    val rgb=ColorSession(rig)
    val full=FullStack(rig.app.filesDir)
    val library=Masters(rig.app.filesDir)
    var derivative by mutableStateOf<Frame?>(null)
    var label by mutableStateOf("")
    var revision by mutableIntStateOf(0)
    suspend fun corrected(f:Frame,c:Settings):Frame {
        fun master(key:String)=if(c.yes("use$key"))library.read(key) else null
        return calibratePlane(previewPlane(f),master("DARK"),master("BIAS"),master("FLAT"),c.yes("defects"))
    }
}
internal fun Rig.displayStack(stack:Average) {
    val frame=enhance(stack.result(),cfg.yes("gradient"),cfg.yes("denoise"))
    frame.stars
    reduction.derivative=frame
    reduction.label=tr("亮度叠加","Luma stack")+" × "+stack.count
    solution=null
    blindResult=null
    selected=null
    image=frame
}

@Composable
internal fun Rig.StackKey(all:List<Photo>,preselect:Boolean=false) {
    var open by remember { mutableStateOf(false) }
    val free=!busy&&!guiding
    val output=reduction.derivative
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/fits")) { uri ->
        if(uri!=null && output!=null)scope.launch {
            runCatching { requireNotNull(app.contentResolver.openOutputStream(uri)).use { writePlane(output,it) } }
                .onSuccess { log(tr("叠加图已导出","Exported stack")) }.onFailure { log("! "+it.message) }
        }
    }
    ColorControls()
    Key(tr("校准、叠加与降噪","Calibrate & stack")+"  ›",Modifier.fillMaxWidth()) { open=true }
    if(output!=null)Line {
        Key(reduction.label,Modifier.weight(1f),enabled=free) {
            image=output;solution=null;blindResult=null;selected=null
        }
        Key(tr("导出 FITS","Export FITS"),enabled=free) { export.launch("Stack-"+System.currentTimeMillis()+".fits") }
    }
    if(!open)return
    val chosen=remember(all) { mutableStateListOf<Photo>().apply{if(preselect)addAll(all)} }
    var kind by remember { mutableStateOf("LIGHT") }
    var confirm by remember { mutableStateOf(false) }
    var full by remember { mutableStateOf(false) }
    Sheet(tr("图像叠加","Integration")+"  /  "+chosen.size,{open=false}) {
        Line {
            Key(tr("快速预览","Preview"),Modifier.weight(1f),!full) { full=false }
            Key(tr("原尺寸 · 单色 / RGB","Full size · mono / RGB"),Modifier.weight(1f),full) { full=true }
        }
        Columns({
            Section(tr("同设备、同画幅、同参数","MATCHED FRAMES"))
            Line {
                types.forEachIndexed { i,v ->
                    Key(tr(listOf("亮场","暗场","偏置","平场")[i],v),Modifier.weight(1f),kind==v,free) {
                        if(kind!=v&&!preselect)chosen.clear()
                        kind=v
                    }
                }
            }
            Line {
                Key(tr("清空选择","None"),enabled=free) { chosen.clear() }
                Key(tr("前 10 张","First 10"),enabled=free) { chosen.clear();chosen.addAll(all.take(10)) }
            }
            LazyColumn(Modifier.fillMaxWidth().height(285.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                items(all) { f ->
                    Key((if(f in chosen)"✓  " else "")+f.name,Modifier.fillMaxWidth(),f in chosen,free) {
                        if(!chosen.remove(f))chosen.add(f)
                    }
                }
            }
        },{
            Section(tr("校准库","CALIBRATION"))
            key(reduction.revision) {
                for(k in types.drop(1)) {
                    val stamp=if(full)reduction.full.master(k).lastModified() else reduction.library.time(k)
                    val time=if(stamp>0) java.text.SimpleDateFormat("MM-dd HH:mm",java.util.Locale.US).format(java.util.Date(stamp)) else "—"
                    if(stamp>0)Toggle(if(full)"full$k" else "use$k","$k    $time")
                    else Label("$k    —",dim)
                }
            }
            if(full) {
                Label(tr("原尺寸 FITS 与 RAW。星点旋转和平移配准，线性均值输出至应用图库。另用原尺寸校准库。彩色每千万像素预留约 300 MB，勿混用不同相机或参数。","Full resolution FITS / RAW. Rotation + translation, linear averaging. Separate full-size masters. Reserve 300 MB per 10 MP RGB. Match camera and settings."),dim,lines=9)
            } else {
            if(cfg.yes("useDARK"))Toggle("defects",tr("按暗场修复热像素","Repair dark-frame hot pixels"))
            Toggle("gradient",tr("四角背景校正","Gradient correction"))
            Toggle("denoise",tr("低信号区域降噪","Denoise faint areas"))
            Label(tr("仅处理长边最多 1024 像素的亮度图，原片不变。星点平移配准，不校正旋转。请手动匹配曝光、温度、增益与滤镜。暗场含偏置。","Luminance ≤1024 px. Originals retained. Translation only. Match exposure, temperature, gain and filter. Darks include bias."),dim,lines=7)
            }
            Key(if(kind=="LIGHT")tr("配准并叠加","Align & stack") else tr("生成主校准帧","Build master")+" · "+kind,
                Modifier.fillMaxWidth(),true,free && chosen.isNotEmpty()) { confirm=true }
        })
    }
    if(confirm) AlertDialog(onDismissRequest={confirm=false},
        title={Text((if(full)"1:1 FITS   " else "1024   ")+kind+" × "+chosen.size)},
        text={Text(if(kind=="LIGHT")tr("按选择顺序逐张处理。","Process in selection order.") else
            tr("将替换本机该类型的主校准帧。请检查选择。","Replace this master after processing. Verify selection."))},
        confirmButton={TextButton({
            val files=chosen.toList()
            val mode=kind
            open=false;confirm=false
            run("STACK") {
                if(full) {
                    fullResolution(files,mode)
                    return@run
                }
                val stack=Average(mode=="LIGHT")
                files.forEachIndexed { i,photo ->
                    currentCoroutineContext().ensureActive()
                    log(mode+"   "+(i+1)+" / "+files.size)
                    val file=photos.open(photo)
                    try {
                        val f=Frame.load(file)
                        stack.push(if(stack.align)reduction.corrected(f,cfg) else previewPlane(f))
                    } finally { if(photo.uri!=null)file.delete() }
                }
                if(stack.align)displayStack(stack)
                else {
                    reduction.library.save(mode,stack.result())
                    reduction.revision++
                }
                log("✓  "+mode+" × "+stack.count)
            }
        },enabled=free){ Text(tr("确认","Confirm")) }},
        dismissButton={TextButton({confirm=false}){Text(tr("取消","Cancel"))}})
}
