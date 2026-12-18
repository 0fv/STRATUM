package sky.stratum

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Slider
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.*

@Composable internal fun DeepProject.GradeControl(i:Int,title:String,range:ClosedFloatingPointRange<Float>,moving:(Boolean)->Unit){
    var previous by remember(i){mutableStateOf<Edit?>(null)}
    val d=edit.grade.at(i)
    fun apply(value:Double,record:Boolean=true){
        change(edit.copy(grade=edit.grade.set(i,value.coerceIn(range.start.toDouble(),range.endInclusive.toDouble()))),record)
    }
    Line {
        Label(title+"   "+d.f(2),white,14,Modifier.weight(1f).pointerInput(i){detectTapGestures(onDoubleTap={apply(Grade.defaults[i])})})
        Key("−"){apply(d-(range.endInclusive-range.start)/100)}
        Key("＋"){apply(d+(range.endInclusive-range.start)/100)}
    }
    Slider(d.toFloat(),{
        if(previous==null)previous=edit
        moving(true);apply(it.toDouble(),false)
    },valueRange=range,onValueChangeFinished={
        previous?.let {commitEdit(it)};previous=null;moving(false);saveLater()
    })
}

// Same Hermite interpolant as native/grade.inc. Nine fixed abscissae avoid
// overlapping knots on a touch display. Drag vertically or use fine steps.
internal fun interpolateCurve(points:List<Double>,x:Double):Double{
    val u=x.coerceIn(0.0,1.0)*8
    val i=u.toInt().coerceAtMost(7);val t=u-i
    fun slope(j:Int):Double{
        if(j==0)return points[1]-points[0]
        if(j==8)return points[8]-points[7]
        val a=points[j]-points[j-1];val b=points[j+1]-points[j]
        return if(a*b<=0)0.0 else 2*a*b/(a+b)
    }
    return points[i]+(points[i+1]-points[i])*t*t*(3-2*t)+slope(i)*t*(1-t)*(1-t)-slope(i+1)*t*t*(1-t)
}

@Composable internal fun DeepProject.Curves(moving:(Boolean)->Unit){
    var channel by remember { mutableIntStateOf(0) }
    var node by remember {mutableIntStateOf(4)}
    val points=edit.grade.curve(channel)
    val tint=if(rig.cfg.yes("night"))accent else listOf(white,accent,console.good,Color(0xff83b5fc))[channel]
    Section(tr("曲线","CURVES"))
    Line {listOf("RGB","R","G","B").forEachIndexed {i,s->
        Key(s,Modifier.weight(1f),channel==i){channel=i}
    }}
    fun adjust(y:Double,record:Boolean=true){
        val next=edit.grade.set(19+channel*9+node,y.coerceIn(0.0,1.0))
        change(edit.copy(grade=next),record)
    }
    Canvas(Modifier.fillMaxWidth().height(205.dp).background(Ink).padding(10.dp)
        .pointerInput(channel){detectTapGestures(
            onTap={node=(it.x*8/size.width).roundToInt().coerceIn(0,8);adjust(1.0-it.y/size.height)},
            onDoubleTap={node=(it.x*8/size.width).roundToInt().coerceIn(0,8);adjust(node/8.0)}
        )}
        .pointerInput(channel){
            awaitEachGesture {
                val down=awaitFirstDown(requireUnconsumed=false)
                val k=(down.position.x*8/size.width).roundToInt().coerceIn(0,8)
                val y=(1-edit.grade.curve(channel)[k])*size.height
                if(abs(down.position.y-y)>24.dp.toPx())return@awaitEachGesture
                val first=awaitTouchSlopOrCancellation(down.id){event,_->event.consume()}
                    ?:return@awaitEachGesture
                val start=edit
                node=k;moving(true)
                try {
                    adjust(1.0-first.position.y/size.height,false)
                    val done=drag(first.id){event->
                        event.consume();adjust(1.0-event.position.y/size.height,false)
                    }
                    if(!done)change(start,false)
                    else commitEdit(start)
                }finally{
                    moving(false);saveLater()
                }
            }
        }){
        fun pt(x:Double,y:Double)=Offset(size.width*x.toFloat(),size.height*(1-y.toFloat()))
        for(i in 0..4){
            drawLine(tint.copy(.18f),pt(i*.25,0.0),pt(i*.25,1.0))
            drawLine(tint.copy(.18f),pt(.0,i*.25),pt(1.0,i*.25))
        }
        drawLine(tint.copy(.35f),pt(.0,.0),pt(1.0,1.0))
        var prev=pt(.0,points.first())
        for(i in 1..128){
            val end=pt(i/128.0,interpolateCurve(points,i/128.0))
            drawLine(tint,prev,end,2.dp.toPx());prev=end
        }
        for(i in 0..8)drawCircle(tint,(if(i==node)7 else 4).dp.toPx(),pt(i/8.0,points[i]))
    }
    Line {
        Key("−"){adjust(points[node]-.005)}
        Label((node/8.0).f(3)+" → "+points[node].f(3),white,14,Modifier.weight(1f))
        Key("＋"){adjust(points[node]+.005)}
    }
    Key(tr("重置此曲线","Reset this curve"),Modifier.fillMaxWidth()){
        change(edit.copy(grade=edit.grade.withCurve(channel,Grade.neutralCurve)))
    }
}

@Composable internal fun DeepProject.AdvancedStack(){
    val active=ref
    Section(tr("叠加权重","WEIGHTING"))
    val names=listOf(tr("等权","Equal"),"FWHM",tr("噪声","Noise"),tr("星数","Stars"),tr("综合","Combined"))
    for(ids in listOf(0..2,3..4))Line {
        for(i in ids)Key(names[i],Modifier.weight(1f),weighting==i){weighting=i;invalidate()}
    }
    if(weighting!=0){
        val weights=reliability(chosen.map {Triple(it.width,it.noise,it.stars.size)},weighting)
        if(weights.isNotEmpty())Label(tr("剔除后加权","Weight after clipping")+"  "+weights.min().f()+" – "+weights.max().f(),dim)
    }
    if(active?.cfa?.length==36){
        Section("FUJI  /  X-TRANS")
        val direct=linear.zoom>0&&linear.cfa
        Key(tr("边缘引导插值","Edge-directed interpolation"),Modifier.fillMaxWidth(),fujiEdge,!direct){
            fujiEdge=!fujiEdge;invalidate()
        }
        Key(tr("检测并修正周期绿点","Correct periodic green offsets"),Modifier.fillMaxWidth(),fujiFix){
            fujiFix=!fujiFix;invalidate()
        }
        Label(if(direct)tr("CFA Drizzle 跳过插值","CFA Drizzle bypasses interpolation")
          else tr("仅校正重复出现的绿像素偏差，请放大检查细节。","Only consistent green offsets are corrected. Inspect at 1:1."),dim,lines=4)
    }
}
