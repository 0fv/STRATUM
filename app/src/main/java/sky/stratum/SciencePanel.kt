package sky.stratum

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Slider
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlin.math.*

@Composable internal fun DeepProject.SciencePanel(){
    val warn=console.warning;val bright=accent;val faint=dim;val fg=white
    val full=Modifier.fillMaxWidth()
    var open by remember(id,active){mutableIntStateOf(if(curve!=null)2 else 0)}
    val base=ref?:return
    var radius by remember(base.id){mutableIntStateOf(curve?.radius?:5)}
    var feather by remember{mutableIntStateOf(64)}
    var ids by remember(base.id){mutableStateOf(curve?.selection.orEmpty())}
    val scope=rememberCoroutineScope()
    var pending by remember{mutableStateOf<LightCurve?>(null)}
    var result by remember{mutableStateOf("")}
    val csv=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")){uri->
        val data=pending
        if(uri!=null&&data!=null)scope.launch{
            result=runCatching{withContext(Dispatchers.IO){
                requireNotNull(rig.app.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use{it.write(data.csv())}
            };"✓ CSV"}.getOrElse{"! "+it.message}
        }
    }
    Line{
        Key(tr("去畸变与拼接","TAN / SIP mosaic"),Modifier.weight(1f),open==1){open=if(open==1)0 else 1}
        Key(tr("时序测光","Light curve"),Modifier.weight(1f),open==2){open=if(open==2)0 else 2}
    }
    if(open==1){
        val frames=all.filter{it.kind==0&&it.selected}
        Label(tr("使用工程内所有组的已选亮场。限带 TAN 或 TAN-SIP 坐标的线性单色或 RGB FITS。建议先校准并匹配背景。单张可去畸变。","All selected lights across groups. Use calibrated, background-matched mono or RGB TAN / TAN-SIP FITS. One tile rectifies distortion."),lines=6)
        Label(frames.take(6).joinToString{it.photo.name}+if(frames.size>6)" …" else "",dim,lines=5)
        Label(tr("边缘羽化","Edge feather")+" · $feather px")
        Slider(feather.toFloat(),{feather=it.roundToInt()},valueRange=1f..512f)
        Key(tr("生成新 FITS","Create FITS")+" × "+frames.size,full,true,!running&&frames.size in 1..32){mosaic(feather)}
    }
    if(open!=2)return
    val stars=remember(base.id){base.photometryStars()}
    val image=remember(base.id){BitmapFactory.decodeFile(thumb(base).path)?.asImageBitmap()}
    Label(tr("在参考帧先点目标，再点 1–10 颗比较星。使用当前组已选单色或 RGB 绿通道、恒星配准与 2–3 倍孔径的背景环。","Tap target, then 1–10 comparison stars. Current group, mono or RGB green, star registration, 2–3 radius sky annulus."),lines=6)
    Label(base.photo.name+" · ★ "+stars.size+" · "+ids.joinToString{(it+1).toString()},accent,lines=3)
    val w=base.meta[0].toFloat();val h=base.meta[1].toFloat()
    if(image!=null)Canvas(full.aspectRatio(w/h).pointerInput(base.id,stars,running){
        detectTapGestures{p->
            if(!running){
                val hit=stars.indices.minByOrNull{i->hypot(stars[i].x*size.width/w-p.x,stars[i].y*size.height/h-p.y)}
                if(hit!=null){
                    ids=if(hit in ids)ids-hit else (ids+hit).take(11)
                    curve=null
                }
            }
        }
    }){
        drawImage(image,dstSize=IntSize(size.width.toInt(),size.height.toInt()))
        stars.forEachIndexed{i,s->
            val center=Offset((s.x*size.width/w).toFloat(),(s.y*size.height/h).toFloat())
            if(i in ids)drawCircle(if(i==ids.first())warn else bright,9.dp.toPx(),center,style=Stroke(2.dp.toPx()))
            else drawCircle(fg.copy(alpha=.6f),3.dp.toPx(),center,style=Stroke(1.dp.toPx()))
        }
    }
    Label(tr("孔径半径","Aperture radius")+" · $radius px")
    Slider(radius.toFloat(),{radius=it.roundToInt();curve=null},enabled=!running,valueRange=2f..40f)
    Line{
        Key(tr("清空","Clear"),Modifier.weight(1f),enabled=!running){ids=emptyList();curve=null}
        Key(tr("测光","Measure")+" × "+chosen.size,Modifier.weight(1f),true,ids.size>=2&&chosen.size>=2&&!running){
            result="";measureCurve(ids,radius)
        }
    }
    curve?.let{series->
        val points=series.points
        val lo=points.minOf{it.delta};val hi=points.maxOf{it.delta}
        val start=points.first().mid;val span=points.last().mid-start
        Label("Δ mag   "+lo.f(4)+" … "+hi.f(4)+"    ·    "+(span/1000.0).f(1)+" s  /  "+points.size,accent,lines=2)
        Canvas(full.height(140.dp)){
            var last:Offset?=null
            points.forEachIndexed{i,p->
                val x=if(span>0)(p.mid-start).toFloat()/span else i.toFloat()/(points.size-1)
                val y=if(lo==hi).5f else ((p.delta-lo)/(hi-lo)).toFloat()
                val point=Offset(6+(size.width-12)*x,8+(size.height-16)*y)
                last?.let{drawLine(faint,it,point,2f)}
                drawCircle(bright,4f,point);last=point
            }
        }
        Label(tr("相对比较星的平均通量。误差列仅估计天空背景噪声。","Relative to mean comparison flux. Error includes sky noise only."),dim,lines=3)
        if(points.any{it.fallback})Label(tr("部分帧缺 DATE-OBS，已标记文件时间。","Missing DATE-OBS. File times flagged."),console.warning,lines=3)
        if(series.skipped.isNotEmpty())Label("! "+series.skipped.size+" · "+series.skipped.take(3).joinToString(),console.warning,lines=4)
        Key(tr("导出光变 CSV","Export light curve CSV"),full){pending=series;csv.launch("lightcurve.csv")}
        if(result.isNotEmpty())Label(result)
    }
}
