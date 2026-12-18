package sky.stratum

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.nativeCanvas
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.*
import java.util.Locale

internal fun Target.standbyCoordinates():String {
    if(!ra.isFinite() || !dec.isFinite() || abs(dec)>90)return "—"
    val a=(ra.mod(360.0)*240).roundToInt()%86400
    val d=(abs(dec)*3600).roundToInt()
    return String.format(Locale.US,"RA  %02dh %02dm %02ds    DEC  %s%02d° %02d′ %02d″",
        a/3600,a/60%60,a%60,if(dec<0)"−" else "+",d/3600,d/60%60,d%60)
}

private fun Rig.standbyName(t:Target):String {
    val catalog=targets.firstOrNull {it.name==t.name && abs(it.ra-t.ra)<.002&&abs(it.dec-t.dec)<.002}
    val alias=catalog?.alias?.trim()?:t.alias.trim()
    if(cfg["lang"]=="zh"){
        val local=alias.takeWhile {it.code in 0x3400..0x9fff}
        if(local.isNotEmpty())return local
        if(t.name=="M 31" && t.alias=="Andromeda")return "仙女座星系"
    }
    val name=alias.dropWhile {it.code in 0x3400..0x9fff}.trim().substringBefore(',').removeSuffix(" "+t.name)
    return name.takeIf { it.isNotBlank()&&it.length<=27 && !it.startsWith("NGC") && !it.startsWith("PGC") }?:t.name
}

@Composable
internal fun Rig.Standby(scopeLabel:String?=null,full:Boolean=false,toggle:(()->Unit)?=null){
    val queue=toggle==null
    val night=cfg.yes("night")
    val c=console
    val main=props.filter {it.device==cam}
    val state=deviceStatus(online,main)
    val exposing=online && get(cam,"CCD_EXPOSURE")?.state=="Busy"
    val status=when {
        queue -> tr("暂无拍摄序列","Queue empty")
        scopeLabel!=null -> scopeLabel
        !online&&trying -> tr("正在重连","Reconnecting")
        !online -> tr("相机离线","Camera offline")
        cam.isBlank() -> tr("未分配主相机","No camera selected")
        state.connectionAlert -> tr("相机连接告警","Camera link alert")
        state.switching -> tr("相机连接切换中","Camera link changing")
        exposing -> tr("正在曝光","Exposing")
        !state.connected && get(cam,"CCD_EXPOSURE")==null -> tr("相机未连接","Camera disconnected")
        else -> tr("等待首帧","Awaiting first frame")
    }
    val t=target
    val chart=remember(t){ Chart(t) }
    val name=remember(t,targets,cfg["lang"]){standbyName(t)}
    var area by remember { mutableStateOf(IntSize.Zero) }
    var fov by remember(t) { mutableDoubleStateOf(18.0) }
    val span=tan(fov*rad/2)
    val photo=skyBackdrop(app.assets,chart,span,area,night)
    val marks=remember(chart,targets){ nearbyObjects(chart,targets) }
    val face=LocalConsoleFonts.current.chart
    val paint=remember(face){Paint(Paint.ANTI_ALIAS_FLAG).apply {typeface=face}}
    val quiet=if(night)c.dim else Color(0xffb7bdc6)
    val label=if(night)c.fg else Color(0xfff3b498)
    val fallback by produceState(emptyList<Star>(),photo.failed,t,span) {
        if(photo.failed)value=withContext(Dispatchers.IO) {
            app.assets.open("stars.bin").use {SkyIndex(it.readBytes()).points(t,span)}
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).clipToBounds()){
        val compact=maxWidth<480.dp || maxHeight<285.dp
        val inset=if(compact)13.dp else 22.dp
        Canvas(Modifier.fillMaxSize().onSizeChanged{area=it}
            .pointerInput(t){detectTransformGestures {_,_,factor,_->fov=(fov/factor).coerceIn(6.0,48.0)}}
            .pointerInput(t){detectTapGestures(onDoubleTap={fov=18.0})}) {
            val unit=size.width/(2*span)
            fun at(x:Double,y:Double)=Offset((center.x-x*unit).toFloat(),(center.y-y*unit).toFloat())
            if(photo.ready)photo.draw.invoke(this)
            else if(photo.failed)fallback.forEach { s->
                drawCircle(c.fg.copy(alpha=.8f),if(s.flux<1000)1.6.dp.toPx() else .7.dp.toPx(),at(s.x,s.y))
            }
            drawRect(Brush.verticalGradient(0f to Color.Black.copy(.86f),.26f to Color.Transparent,
                .77f to Color.Transparent,1f to Color.Black.copy(.88f)))
            if(!photo.ready && fallback.isEmpty())return@Canvas
            val font=(if(compact)11 else 13).dp.toPx()
            paint.textSize=font
            paint.setShadowLayer(3.dp.toPx(),0f,0f,android.graphics.Color.BLACK)
            val blocked=mutableListOf<Rect>()
            val gap=6.dp.toPx()
            val anchor=at(0.0,0.0)
            val reach=min(size.minDimension*.12f,55.dp.toPx())
            val end=anchor+Offset(reach,-reach*.68f)
            val marker=if(t.name.length<=18)t.name else tr("目标","Target")
            val reserved=Rect(anchor.x-reach*.65f,anchor.y-reach,end.x+paint.measureText(marker)+gap*3,anchor.y+reach*.65f)
            blocked.add(reserved)
            if(size.height>185.dp.toPx() && reserved.right<size.width && reserved.top>47.dp.toPx()){
                drawLine(label.copy(.84f),anchor+Offset(reach*.38f,-reach*.38f*.68f),end,1.dp.toPx())
                drawLine(label.copy(.84f),end,end+Offset(gap*1.4f,0f),1.dp.toPx())
                paint.color=label.toArgb()
                drawContext.canvas.nativeCanvas.drawText(marker,end.x+gap*2,end.y+font*.33f,paint)
            }
            paint.color=quiet.toArgb()
            for((obj,xy) in marks){
                if(blocked.size>if(compact)3 else 6)break
                val pt=at(xy.first,xy.second)
                val box=Rect(pt.x-gap*2,pt.y-font*1.3f,pt.x+paint.measureText(obj.name)+gap*3,pt.y+font*1.3f)
                if(box.left<gap || box.right>size.width-gap || box.top<64.dp.toPx() || box.bottom>size.height-48.dp.toPx())continue
                if(blocked.any {it.overlaps(box)})continue
                blocked.add(box)
                drawCircle(quiet.copy(.8f),gap,pt,style=Stroke(.9.dp.toPx()))
                drawContext.canvas.nativeCanvas.drawText(obj.name,pt.x+gap*1.7f,pt.y+font*.33f,paint)
            }
        }
        Row(Modifier.align(Alignment.TopStart).fillMaxWidth().padding(start=inset,end=6.dp,top=if(compact)4.dp else 11.dp),
            verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Label(if(name==t.name)t.name else t.name+"   "+name,c.fg,if(compact)16 else 20,bold=true,lines=1)
                if(this@BoxWithConstraints.maxHeight>=170.dp)Label(t.standbyCoordinates(),quiet,if(compact)11 else 13,lines=1)
            }
            if(toggle!=null)IconButton(toggle) {
                val description=if(full)tr("退出全屏","Exit fullscreen") else tr("全屏","Fullscreen")
                Canvas(Modifier.size(22.dp).semantics {contentDescription=description}){
                    val r=size.minDimension*(if(full).16f else .4f)
                    val length=size.minDimension*(if(full).24f else -.24f)
                    for(x in listOf(-1,1))for(y in listOf(-1,1)){
                        val pt=center+Offset(x*r,y*r)
                        drawLine(c.fg,pt,pt+Offset(x*length,0f),1.7.dp.toPx(),StrokeCap.Round)
                        drawLine(c.fg,pt,pt+Offset(0f,y*length),1.7.dp.toPx(),StrokeCap.Round)
                    }
                }
            }
        }
        Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal=inset,vertical=if(compact)9.dp else 16.dp),
            verticalAlignment=Alignment.CenterVertically){
            val info=tr("星图","SKY MAP")+"   "+fov.f(1)+"°"+if(this@BoxWithConstraints.maxWidth>330.dp)"     N ↑   E ←" else ""
            Label(info,quiet,if(compact)12 else 14,Modifier.weight(1f),lines=1)
            Column(horizontalAlignment=Alignment.End) {
                Label(status,if(exposing)c.good else c.fg,if(compact)12 else 14,lines=1)
                if(!queue && scopeLabel==null && state.propertyAlerts.isNotEmpty())
                    Label(tr("属性告警","Property alerts")+" · "+state.propertyAlerts.size,c.warning,12,lines=1)
            }
        }
    }
}

// Keep bright catalogue neighbours in tangent-plane coordinates, independent of
// zoom and screen geometry. Canvas coordinates use north up and east left.
internal fun nearbyObjects(chart:Chart,catalog:List<Target>)=catalog.asSequence()
    .filter {it.name!=chart.center.name && (it.magnitude?:99.0)<=10.0}
    .mapNotNull { obj->chart.project(obj)?.takeIf {abs(it.first)<.46 && abs(it.second)<1.2}?.let {obj to it} }
    .sortedBy {it.first.magnitude}.toList()
