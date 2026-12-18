package sky.stratum

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.*
import kotlinx.coroutines.*

fun Ray.equatorial(lat:Double,lon:Double,time:Long):Target {
    val meridian=z*cos(lat*rad)-y*sin(lat*rad)
    val pole=z*sin(lat*rad)+y*cos(lat*rad)
    val ha=atan2(-x,meridian)/rad
    val sidereal=Target("",0.0,0.0).ha(lon,time)
    return Target("MODEL",(sidereal-ha).mod(360.0),atan2(pole,hypot(x,meridian))/rad)
}

data class SamplePoint(val target:Target,val reported:Ray,val actual:Ray) {
    val error get()=reported.angle(actual)*60
}

// Rigid alignment in the local horizon system. Solve for the rotation
// vector by least squares, then iterate on the remaining angular errors.
class PointingModel(val points:List<SamplePoint>) {
    private var transforms=emptyList<Pair<Ray,Double>>()
    fun predict(p:Ray)=transforms.fold(p) { v,(axis,angle)->v.rotate(axis,angle) }
    fun correct(p:Ray)=transforms.asReversed().fold(p) { v,(axis,angle)->v.rotate(axis,-angle) }
    val rms:Double
    init {
        require(points.size in 3..40 && points.all { it.error<120 }) { "MODEL · 3+ / Δ < 2°" }
        repeat(3) {
            val rows=Array(3) { DoubleArray(4) }
            for(sample in points) {
                val p=predict(sample.reported)
                val rhs=p cross sample.actual
                val r=doubleArrayOf(p.x,p.y,p.z)
                for(i in 0..2)for(j in 0..2)rows[i][j]+=(if(i==j)1.0 else 0.0)-r[i]*r[j]
                rows[0][3]+=rhs.x;rows[1][3]+=rhs.y;rows[2][3]+=rhs.z
            }
            for(i in 0..2) {
                val k=(i..2).maxBy { abs(rows[it][i]) }
                val tmp=rows[k];rows[k]=rows[i];rows[i]=tmp
                val pivot=rows[i][i]
                require(abs(pivot)>1e-5*points.size) { "MODEL · spread points" }
                for(j in i..3)rows[i][j]/=pivot
                for(l in 0..2)if(i!=l) {
                    val factor=rows[l][i]
                    for(j in i..3)rows[l][j]-=factor*rows[i][j]
                }
            }
            val r=Ray(rows[0][3],rows[1][3],rows[2][3])
            require(r.norm/rad<=2.0) { "MODEL · > 2°" }
            if(r.norm>1e-8)transforms=transforms+(r.unit() to r.norm/rad)
        }
        rms=sqrt(points.map { predict(it.reported).angle(it.actual).pow(2) }.average())*60
    }
}

class Survey(private val rig:Rig) {
    var samples by mutableStateOf(emptyList<SamplePoint>())
        private set
    var model by mutableStateOf<PointingModel?>(null)
        private set
    private var session:Indi?=null
    private var signature=listOf<String>()
    fun clear() { samples=emptyList();model=null;session=null }
    private fun configuration():List<String> = with(rig) {
        val side=conn().props["$mount/TELESCOPE_PIER_SIDE"]
        listOf(mount,cam,cfg["lat"],cfg["lon"],side?.fields?.keys?.firstOrNull { side.on(it) }.orEmpty())
    }
    fun valid()=runCatching { session===rig.conn() && configuration()==signature }.getOrDefault(false)

    suspend fun measure(list:List<Target>)=with(rig) {
        require(list.size in 3..40 && !guiding)
        clear()
        val limits=cfg.limits()
        val first=position()
        prop(mount,"TELESCOPE_ABORT_MOTION")
        val link=conn()
        val startConfig=configuration()
        fun checkTarget(u:Target) {
            check(link===conn() && configuration()==startConfig && !guiding)
            checkSun(u)
            val now=System.currentTimeMillis()
            check(limits.reject(u,now)==null) { "ALT / HA" }
            val ha=u.ha(limits.lon)
            require(abs(ha)>2 && abs(ha)<165 && first.ha(limits.lon)*ha>0) { "MODEL · meridian" }
            assertWeather()
        }
        list.forEach { checkTarget(it.date()) }
        try {
            for((index,t) in list.withIndex()) {
                currentCoroutineContext().ensureActive()
                checkTarget(t.date())
                log("MODEL   "+(index+1)+" / "+list.size+"   "+t.name)
                slew(t)
                val before=position()
                checkTarget(before)
                val sec=cfg.num("alignExp").also { require(it in .01..60.0) }
                val start=System.currentTimeMillis()
                image=lightShot(sec);selected=null
                val mid=(start+System.currentTimeMillis())/2
                val wcs=resolve(t)
                val actual=wcs.center.date(mid)
                val after=position()
                checkTarget(after)
                check(after.distance(before)<.02 && wcs.markers.size>=8 && actual.distance(before)<2) { "MODEL · WCS" }
                val point=SamplePoint(t,before.horizontal(limits.lat,limits.lon,mid),actual.horizontal(limits.lat,limits.lon,mid))
                samples=samples+point
                log("MODEL · "+t.name+"   Δ "+point.error.f(2)+"′")
            }
            val fit=PointingModel(samples)
            signature=startConfig
            session=link
            model=fit
            log("MODEL  RMS "+fit.rms.f(2)+"′")
        } catch(e:Exception) {
            if(runCatching { link===conn() }.getOrDefault(false))runCatching { link.set(mount,"TELESCOPE_ABORT_MOTION","ABORT" to "On") }
            throw e
        }
    }
    fun adjusted(t:Target,time:Long=System.currentTimeMillis()):Target=with(rig) {
        check(valid()) { "MODEL · reset" }
        val fit=requireNotNull(model)
        val limits=cfg.limits()
        val eod=t.date(time)
        val wanted=eod.horizontal(limits.lat,limits.lon,time)
        val p=fit.correct(wanted).equatorial(limits.lat,limits.lon,time)
        val h=p.ha(limits.lon,time)
        check(fit.rms<5 && wanted.angle(fit.correct(wanted))<1 && samples.minOf { wanted.angle(it.actual) }<25 &&
            h*position().ha(limits.lon,time)>0 && abs(h)>2 && abs(h)<165 && limits.reject(eod,time)==null) { "MODEL · RMS / range" }
        checkSun(eod,time)
        p
    }
}

@Composable
fun Rig.SurveyKey() {
    var open by remember { mutableStateOf(false) }
    val ready=online && !busy && !guiding
    val title=tr("多点指向模型","Pointing model")
    Key(title+"  /  "+survey.samples.size+"  ›",Modifier.fillMaxWidth()) { open=true }
    if(!open)return
    var points by remember { mutableStateOf(emptyList<Target>()) }
    var ask by remember { mutableStateOf("") }
    Sheet(title,{open=false}) {
        Line {
            Label(note,accent,14,Modifier.weight(1f),lines=2)
            Key(tr("中止","Abort"),enabled=busy,danger=true) { abort() }
        }
        Columns({
            Section(tr("采样点","SAMPLES"))
            val free=!busy && !guiding
            Line {
                Key(tr("加入当前目标","Add target"),Modifier.weight(1f),enabled=free && points.size<40) { points=(points+target).distinct() }
                Key(tr("读取计划","Use plan"),Modifier.weight(1f),enabled=free) { points=steps.filter { it.recipe().light }.map { it.target() }.distinct().take(40) }
            }
            Key(tr("以当前目标生成六点","Generate 6 around target"),Modifier.fillMaxWidth(),enabled=free) {
                points=List(6) { i->Chart(target).offset(tan(5*rad)*cos(i*PI/3),tan(5*rad)*sin(i*PI/3),"P"+(i+1)) }
            }
            Key(tr("确认采样","Measure")+" × "+points.size,Modifier.fillMaxWidth(),true,ready && points.size in 3..40) { ask="MODEL" }
            points.forEachIndexed { i,t->Line {
                Label(t.name+"   "+t.ra.f()+"°   "+t.dec.f()+"°",white,14,Modifier.weight(1f))
                Key("×",enabled=free) { points=points.filterIndexed { index,_->index!=i } }
            } }
        },{
            Section(tr("本机模型","LOCAL MODEL"))
            Label(tr("选同一侧、分散的 3–40 点。按顺序转动并拍照。拟合仅用于下方单次指向，不写入驱动。重新停放、同步或改光路后请重测。","Select 3–40 separated points on one side. Slews and takes a frame at each. Apply locally for one GoTo. Remeasure after park, sync or optics changes."),dim,lines=7)
            survey.model?.let { Label("RMS   "+it.rms.f(2)+"′",if(it.rms<5)console.good else console.warning) }
            Key(tr("模型指向","Model GoTo")+" · "+target.name,Modifier.fillMaxWidth(),enabled=ready && survey.valid() && survey.model!=null) { ask="GoTo" }
            Key(tr("清空","Reset"),Modifier.fillMaxWidth(),enabled=!busy && !guiding) { survey.clear();points=emptyList() }
            survey.samples.forEach { Label(it.target.name+"   Δ "+it.error.f(2)+"′") }
        })
    }
    if(ask.isNotEmpty()) AlertDialog(onDismissRequest={ask=""},title={Text(ask+" · "+mount)},
        text={Text(tr("检查站点、线缆、限位和各点之间的转动路径。","Check the site, cables, limits and all slew paths."))},
        confirmButton={TextButton({
            val action=ask
            val list=points
            val t=target
            ask=""
            run(action) {
                guardedPlan(true) {
                    if(action=="MODEL")survey.measure(list)
                    else slewOfDate(survey.adjusted(t))
                }
            }
        },enabled=ready) { Text(tr("确认","Confirm")) }},
        dismissButton={TextButton({ask=""}) { Text(tr("取消","Cancel")) }})
}
