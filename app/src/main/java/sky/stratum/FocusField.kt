package sky.stratum

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*

data class FieldCell(val count: Int, val hfr: Double?)
data class FieldSample(val position: Int, val cells: List<FieldCell>)

// Assign every pixel to the same region in both the crop and its statistics,
// including the last row and column when the dimensions are not divisible by 3.
fun cellEdge(length: Int, boundary: Int) = (length * boundary + 2) / 3

fun fieldCells(width: Int, height: Int, stars: List<Star>): List<FieldCell> {
    require(width>0 && height>0)
    val bins = List(9) { mutableListOf<Double>() }
    for (star in stars) {
        if (star.x !in 0.0..<width.toDouble() || star.y !in 0.0..<height.toDouble() ||
            star.hfr<=0 || !star.hfr.isFinite()) continue
        val index = (star.y.toInt()*3/height)*3 + star.x.toInt()*3/width
        bins[index].add(star.hfr)
    }
    return bins.map { bin ->
        val sorted = bin.sorted()
        val n = sorted.size
        FieldCell(n,if(n<3) null else (sorted[n/2]+sorted[(n-1)/2])/2)
    }
}

fun List<FieldSample>.cellFocus(index: Int): Int? {
    if (size!=7) return null
    val points = map { it.position to (it.cells[index].hfr ?: return null) }
    val step = points[1].first - points[0].first
    if (step<=0 || points.zipWithNext().any { (a,b) -> b.first-a.first!=step }) return null
    val i = points.indices.minBy { points[it].second }
    if (i==0 || i==points.lastIndex || points[i].second >= minOf(points[i-1].second,points[i+1].second)) return null
    return runCatching { focusVertex(points) }.getOrNull()
}

@Composable
fun Rig.FocusField() {
    var show by rememberSaveable { mutableStateOf(false) }
    val frame = image
    val samples = focusSamples
    val canOpen = !busy && (frame!=null || samples.isNotEmpty())
    Key(tr("九区星点检查","Nine-zone focus")+"  ›",Modifier.fillMaxWidth(),enabled=canOpen) { show=true }
    if(!show || !canOpen) return
    Sheet(tr("九区星点检查","Nine-zone focus"),{show=false}) {
        var index by rememberSaveable { mutableIntStateOf(4) }
        var scan by rememberSaveable { mutableStateOf(frame==null) }
        val current by produceState<List<FieldCell>?>(null,frame) {
            value=frame?.let { withContext(Dispatchers.Default) { fieldCells(it.w,it.h,it.stars) } }
        }
        Line {
            Key(tr("当前帧","Current frame"),Modifier.weight(1f),!scan,frame!=null) { scan=false }
            Key(tr("上次调焦","Last scan")+"  ${samples.size}/7",Modifier.weight(1f),scan,samples.isNotEmpty()) { scan=true }
        }
        val fits = remember(samples) { List(9) { samples.cellFocus(it) } }
        Columns({
            Section(if(scan) tr("估计焦点 · 步","ESTIMATED POSITION") else tr("分区 HFR · 像素","MEDIAN HFR · PX"))
            for (row in 0..2) Line {
                for(col in 0..2) {
                    val i=row*3+col
                    val cell=current?.get(i)
                    val text=if(scan) fits[i]?.toString() ?: "—" else
                        (cell?.hfr?.f()?:"—")+"\n★ "+(cell?.count?:"—")
                    Key(text,Modifier.weight(1f).heightIn(min=64.dp),index==i) { index=i }
                }
            }
            Label(tr("点选区域查看细节。每区至少 3 颗星，样本来自预览中最亮的至多 100 颗星。",
                "Tap a zone. Requires 3 stars per zone from up to 100 bright preview detections."),dim,lines=5)
        },{
            Section(tr("第 ${index/3+1} 行 · 第 ${index%3+1} 列","ROW ${index/3+1} · COL ${index%3+1}"))
            if(scan) {
                val fit=fits[index]
                val center=fits[4]
                Label(tr("相对中心步差  ","Offset from center  ")+if(fit!=null && center!=null) (fit-center).toString() else "—",accent,16)
                val values=samples.mapNotNull { it.cells[index].hfr }
                if(values.size==7) Plot(values)
                samples.forEach { sample ->
                    val cell=sample.cells[index]
                    Label("${sample.position}    HFR ${cell.hfr?.f()?:"—"} px    ★ ${cell.count}")
                }
                Label(tr("仅对七次均有效、最低点在内部的曲线估算。仅作比较，不写入调焦器。",
                    "Estimates require seven valid samples and an interior minimum. Display only."),dim,lines=4)
            } else if(frame!=null) {
                val night=cfg.yes("night")
                val bitmap by produceState<ImageBitmap?>(null,frame,night) {
                    value=renderPreview(frame,night,cfg.stretch,mono=cfg["colorMode"]=="MONO",auto=cfg.yes("stretchAuto")).asImageBitmap()
                }
                val tint=accent
                bitmap?.let { image ->
                    val src=IntOffset(cellEdge(image.width,index%3),cellEdge(image.height,index/3))
                    val width=cellEdge(image.width,index%3+1)-src.x
                    val height=cellEdge(image.height,index/3+1)-src.y
                    if(width>0 && height>0) {
                        Canvas(Modifier.fillMaxWidth().aspectRatio((width.toFloat()/height).coerceIn(.8f,2f)).background(Color.Black)) {
                            val scale=minOf(size.width/width,size.height/height)
                            val dst=IntSize((width*scale).toInt(),(height*scale).toInt())
                            val origin=IntOffset((size.width.toInt()-dst.width)/2,(size.height.toInt()-dst.height)/2)
                            drawImage(image,src,IntSize(width,height),origin,dst)
                            for(star in frame.stars) {
                                val x=(star.x-src.x).toFloat()
                                val y=(star.y-src.y).toFloat()
                                if(x>=0 && x<width && y>=0 && y<height)
                                    drawCircle(tint,6.dp.toPx(),Offset(origin.x+x*scale,origin.y+y*scale),style=Stroke(1.dp.toPx()))
                            }
                        }
                    }
                }
                Label(frame.source?.name?:"${frame.w} × ${frame.h}",dim,lines=2)
            }
        })
    }
}
