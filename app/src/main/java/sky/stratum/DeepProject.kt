package sky.stratum

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.PowerManager
import androidx.compose.runtime.*
import java.io.*
import java.security.MessageDigest
import kotlinx.coroutines.*
import org.json.*
import kotlin.math.*

internal fun digest(text:String)=MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(12).joinToString(""){"%02x".format(it)}
private fun JSONArray.doubles()=List(length()){getDouble(it)}
private fun JSONObject.strings(name:String)=getJSONArray(name).let { a->List(a.length()){a.getString(it)} }
internal val deepTypes=types+"DARKFLAT"
internal data class Shot(val photo:Photo,val meta:List<String>,val kind:Int,val bg:Double,val noise:Double,
    val bin:Double,val hfr:Double,val width:Double,val round:Double,val stars:List<Star>,val fine:List<Star>,
    val guide:String="",val selected:Boolean=true,val fit:Fit?=null,val failure:String="",val context31:String="",val thermalBatch:String?=null,val fitRef:String="") {
    val id by lazy {digest(listOf(photo.uri,photo.name,photo.time,photo.bytes).joinToString("|"))}
    val camera get()=meta[4]
    val target get()=meta[5]
    val seconds get()=meta[7].toDoubleOrNull()?.takeIf {it.isFinite()}?:0.0
    val cfa get()=meta[3]
    val pixels get()=meta[0].toLong()*meta[1].toLong()
    val format31 by lazy { if(context31.isBlank())"" else JSONObject(context31).optString("sensorFormat").trim().uppercase() }
    val sensor get()=listOf(camera,meta[0],meta[1],meta[2],cfa,meta[11],meta[12]).joinToString("/")
    val offset get()=meta.getOrNull(13)?.trim().orEmpty().let { it.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString()?:it }
    val degrees get()=meta[9].toDoubleOrNull()?.takeIf {it.isFinite()}
    val temp get()=degrees?.let { (it/5).roundToInt()*5 }
    fun temperatureGap(s:Shot):Double {
        if(kind!=1&&kind!=4)return 0.0
        return if(degrees==null||s.degrees==null)Double.POSITIVE_INFINITY else abs(degrees!!-s.degrees!!)
    }
    private val series31 by lazy { if(context31.isBlank())"" else {
        val a=JSONObject(context31)
        val fields=if(kind==2)listOf("device")else listOf("device","cooling","optical","angle")
        fields.joinToString("|"){a.optString(it)}+"|"+(if(kind==2)"" else degrees?:a.optString("temp"))
    }}
    val legacyGroup get()=listOf(kind,sensor,format31,if(kind==0)target else "",seconds,meta[8],temp,meta[10]).joinToString("|")+(if(offset.isBlank())"" else "|O$offset")+(if(series31.isEmpty())"" else "|"+series31)
    val group by lazy {
        if(thermalBatch!=null && kind in listOf(1,4))thermalBatch
        else if(kind!=0 && kind!=4)legacyGroup else {
            val a=context31.takeIf{it.isNotBlank()}?.let(::JSONObject)
            val night=a?.optString("night")?.takeIf{it.isNotEmpty()}?:observationNight(a?.optLong("taken",photo.time)?:photo.time)
            if(kind==4)legacyGroup+if(a?.optString("cooling")=="C")"" else "|"+night
            else listOf("L32",sensor,format31,target,seconds,meta[8],offset,meta[10],night,
                a?.optString("device"),a?.optString("cooling"),a?.optString("optical"),
                a?.optString("angle"),a?.optBoolean("iso")).joinToString("|")
        }
    }
    val score get()=(1+ln(1.0+stars.size))*max(.05,round)/(max(1.0,width)*sqrt(noise.coerceAtLeast(1e-6)))*(if("!" in guide).1 else 1.0)
    fun matches(light:Shot,tolerance:Double=5.0,strict:Boolean=false):Boolean {
        if(strict && kind in listOf(1,4) && (degrees==null||light.degrees==null||offset.isEmpty()))return false
        if(sensor!=light.sensor || offset!=light.offset || (format31.isNotBlank()&&light.format31.isNotBlank()&&format31!=light.format31))return false
        fun compatible(i:Int)=meta[i].isEmpty()||light.meta[i].isEmpty()||meta[i]==light.meta[i]
        if(!compatible(8))return false
        return when(kind){
            1,4->(seconds==0.0||light.seconds==0.0||abs(seconds-light.seconds)<.01) &&
                (degrees==null||light.degrees==null||withinTemperatureGap(temperatureGap(light),tolerance))
            3->compatible(10)
            else->true
        }
    }
    fun json()=JSONObject().apply {
        put("fitRef",fitRef);put("context31",context31);put("name",photo.name);put("time",photo.time);put("size",photo.bytes);put("uri",photo.uri?.toString())
        put("meta",JSONArray(meta));put("kind",kind);put("guide",guide);put("selected",selected);put("error",failure)
        put("metrics",JSONArray(listOf(bg,noise,bin,hfr,width,round)))
        fun save(s:List<Star>)=JSONArray(s.flatMap { listOf(it.x,it.y,it.flux,it.hfr) })
        put("stars",save(stars));put("fine",save(fine))
        fit?.let { put("fit",JSONArray(it.model.native(1.0).toList()+listOf(it.rms,it.hits.toDouble())+it.homography?.toList().orEmpty())) }
    }
    companion object {
        fun read(j:JSONObject):Shot{
            val p=Photo(j.getString("name"),j.getLong("time"),j.getLong("size"),j.optString("uri").takeIf {it.isNotEmpty()}?.let(Uri::parse))
            val v=j.getJSONArray("metrics").doubles()
            fun stars(k:String)=j.getJSONArray(k).doubles().chunked(4).map {Star(it[0],it[1],it[2],it[3])}
            val fit=j.optJSONArray("fit")?.doubles()?.let {Fit(Registration(it[0],it[1],it[2],it[3]),it[4],it[5].toInt(),if(it.size==14)it.drop(6).toDoubleArray() else null)}
            return Shot(p,j.strings("meta"),j.getInt("kind"),v[0],v[1],v[2],v[3],v[4],v[5],stars("stars"),stars("fine"),
                j.optString("guide"),j.getBoolean("selected"),fit,j.optString("error"),j.optString("context31"),fitRef=j.optString("fitRef"))
        }
    }
}

internal fun referenceFirst(frames:List<Shot>, referenceId:String):List<Shot> {
    val index=frames.indexOfFirst { it.id==referenceId }
    require(index>=0) { "Missing reference" }
    if(index==0)return frames
    return frames.toMutableList().apply { add(0,removeAt(index)) }
}

internal enum class StackMethod(val code:Int,val label:String) {
    MEAN(0,"Mean"), SIGMA(1,"Sigma"), WINSOR(2,"Winsor"), MEDIAN(3,"Median"), LINEAR_FIT(4,"Linear Fit"), MAD(5,"MAD"), GESDT(6,"GESDT"), LEAST_SQUARES(7,"Linear Fit LS");
    companion object {
        fun from(code:Int)=entries.firstOrNull { it.code==code } ?: WINSOR
    }
}

internal class DeepProject(val rig:Rig) {
    val root=File(rig.app.filesDir,"deep22")
    private val cache=File(rig.app.cacheDir,"sensors22")
    private val library=File(root,"masters")
    private val prefs=rig.app.getSharedPreferences("deepFrames",0)
    var visible by mutableStateOf(false)
    var running by mutableStateOf(false)
    var paused by mutableStateOf(false)
    var status by mutableStateOf("")
    var progress by mutableFloatStateOf(0f)
    var page by mutableIntStateOf(0)
    var professional by mutableStateOf(false)
    var all by mutableStateOf(listOf<Shot>())
    var active by mutableStateOf("")
    var reference by mutableStateOf("")
    var index by mutableIntStateOf(0)
    var current by mutableStateOf<Frame?>(null)
    var samples by mutableStateOf<SkySamples?>(null)
    var output by mutableStateOf<File?>(null)
    var completed by mutableStateOf("")
    var rejection by mutableStateOf<Bitmap?>(null)
    private fun saveRejection(stats:DoubleArray,out:File) {
        rejection=null
        if(stats.size<=8||stats[0]==0.0)return
        val w=stats[4].toInt();val h=stats[5].toInt()
        val peak=ln(1.0+stats.maxOfIndexedFrom8())
        val pixels=IntArray(w*h){ i->
            val n=(255*ln(1.0+stats[i+8])/peak).toInt()
            -0x1000000 or (n shl 16) or ((n*n/255) shl 8)
        }
        val bitmap=Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888)
        rejection=bitmap
        File(dir,out.name+".png").outputStream().use {bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
    }
    private fun DoubleArray.maxOfIndexedFrom8():Double {
        var peak=1.0
        for(i in 8 until size)peak=max(peak,this[i])
        return peak
    }
    var report by mutableStateOf("")
    var alignment by mutableIntStateOf(0)
    var anchors by mutableStateOf(listOf("",""))
    var equalSpacing by mutableStateOf(false)
    var mark by mutableIntStateOf(-1)
    fun chooseAlignment(value:Int){
        alignment=value;mark=-1
        all=all.map {it.copy(fit=null,failure="")}
        invalidate()
    }
    var mode by mutableIntStateOf(2)
    var temperatureLimit by mutableDoubleStateOf(DEFAULT_GAP)
    var requireThermal by mutableStateOf(false)
    var masterMode by mutableIntStateOf(2)
    var low by mutableDoubleStateOf(3.0)
    var high by mutableDoubleStateOf(3.0)
    var disabled by mutableStateOf(setOf<Int>())
    var edit by mutableStateOf(Edit())
    var history by mutableStateOf(listOf<Edit>())
    var projects by mutableStateOf(listOf<File>())
    var warnings by mutableStateOf(listOf<String>())
    var secondsEstimate by mutableDoubleStateOf(0.0)
    private fun accepted(row:Long)=prefs.getString("accepted.$row","").orEmpty().lines().filter {it.isNotBlank()}
    var series by mutableStateOf(accepted(prefs.getLong("lastAcceptedRow",-1)))
    var seriesRow by mutableLongStateOf(prefs.getLong("lastAcceptedRow",-1))
    fun selectSeries(row:Long){
        series=accepted(row);seriesRow=row
    }
    fun recordedFormat(e:Entry31):String? {
        val snap=prefs.getString(e.name,null)?.let {runCatching {JSONArray(it).optJSONObject(7)}.getOrNull()}?:return null
        return snap.optString("sensorFormat").takeIf {it.isNotBlank() && snap.optString("key")==e.uri.ifBlank{e.id}}
    }
    private fun acceptedKey(row:Long,name:String):String? {
        val stored=prefs.getString("identity.$row.$name",null)
        if(stored!=null)return stored
        // Pre-0.32.5: only trust a unique row's original capture snapshot.
        if(prefs.all.count{(k,v)->k.startsWith("accepted.") && v is String && name in v.lines()}!=1)return null
        return prefs.getString(name,null)?.let{JSONArray(it).optJSONObject(7)?.optString("key")}?.takeIf{it.isNotBlank()}
    }
    fun measuredFlats(row:Long)=accepted(row).mapNotNull {name->
        val j=prefs.getString(name,null)?.let(::JSONArray)
        val original=acceptedKey(row,name)
        if(j?.optString(1)=="FLAT" && original!=null && j.optJSONObject(7)?.optString("key")==original)
            j.optString(2).toDoubleOrNull() else null
    }
    fun seriesCount(row:Long)=accepted(row).size
    var last by mutableStateOf("")
    var id by mutableStateOf("")
    var catalog by mutableStateOf(emptyList<Master31>())
    var flatOverride by mutableStateOf<FlatMode?>(null)
    var preferences31 by mutableStateOf(emptyMap<Int,String>())
    var lastCal by mutableStateOf("")
    var masterFiles by mutableStateOf(listOf<Pair<Shot,File>>())

    var weighting by mutableIntStateOf(0)
    var fujiEdge by mutableStateOf(false)
    var fujiFix by mutableStateOf(false)
    var linear by mutableStateOf(LinearSettings())
    var versions by mutableStateOf(listOf<JSONObject>())
    var linearInfo by mutableStateOf("")
    fun settings(value:LinearSettings){
        linear=value
        saveLater()
    }
    private fun linearJson()=with(linear){
        JSONObject().put("tool",tool).put("palette",palette).put("channels",JSONArray(names)).put("align",align)
            .put("gains",JSONArray(gains)).put("mix",mix).put("sigma",sigma).put("steps",steps).put("noise",damping)
            .put("psf",psf).put("beta",beta).put("regularize",regularize)
            .put("starMode",starMode).put("threshold",threshold).put("maskScale",maskScale).put("shrink",shrink)
            .put("starGain",starGain).put("axis",axis).put("bandRadius",bandRadius).put("bandStrength",bandStrength)
            .put("blue",blue).put("equalize",equalize)
            .put("variables",JSONArray(variables)).put("formula",formula).put("zoom",zoom).put("fraction",fraction).put("cfa",cfa)
    }
    private fun readLinear(o:JSONObject?)=if(o==null)LinearSettings() else with(o){
        LinearSettings(getInt("tool"),getInt("palette"),strings("channels"),getBoolean("align"),getJSONArray("gains").doubles(),
            getDouble("mix"),getDouble("sigma"),getInt("steps"),getDouble("noise"),getString("formula"),
            getDouble("zoom"),getDouble("fraction"),getBoolean("cfa"),
            optInt("psf"),optDouble("beta",3.5),optDouble("regularize",0.0),
            optInt("starMode"),optDouble("threshold",5.0),optDouble("maskScale",1.0),optDouble("shrink",.72),
            optDouble("starGain",1.0),optInt("axis"),optInt("bandRadius",24),optDouble("bandStrength",1.0),
            optDouble("blue",1.0/3),optBoolean("equalize",true),if(has("variables"))strings("variables") else List(3){""})
    }
    val mono get()=all.filter {it.kind==0&&it.cfa.isEmpty()&&it.meta[2]=="1"}
    val linearBase get()=versions.lastOrNull {it.getJSONObject("settings").getInt("tool")==0}
        ?.getJSONObject("settings")?.getJSONArray("channels")?.getString(0)?.let {id->all.firstOrNull {it.id==id}}
    fun chooseChannel(i:Int,shot:Shot){
        settings(linear.copy(names=linear.names.toMutableList().apply {set(i,shot.id)}))
        if(i==0&&output==null){
            active=shot.group;reference="";view(group.indexOf(shot))
        }
    }
    fun undoLinear()=launch {
        val old=versions.last()
        val previous=old.optString("file").takeIf {it.isNotBlank()}?.let {File(rig.dir,it)}
        val f=previous?.let {Frame.load(it)}?:requireNotNull(item).let { Frame(Native.sensorPreview(arrayOf(path(it),it.cfa),1536)!!) }
        output=previous;completed=old.getString("completed");report=old.getString("report")
        linear=readLinear(old.getJSONObject("settings"))
        versions=versions.dropLast(1);linearInfo="";setFrame(f);page=6
        status=tr("已返回上一步","Previous version")
    }
    private fun layerFile(version:JSONObject?)=version?.optString("pair")?.takeIf {
        it.startsWith("Deep-")&&photoName(it)
    }?.let {File(rig.dir,it)}?.takeIf {it.isFile}
    val lastLayer get()=layerFile(versions.lastOrNull())
    val starLayer get()=layerFile(versions.lastOrNull {step->
        val s=step.getJSONObject("settings")
        val tool=s.getInt("tool")
        tool==0||tool==6||(tool==4&&s.optInt("starMode")!=1)
    })?.takeIf {it.name.startsWith("Deep-Stars-")}
    fun showLayer(f:File)=launch {
        setFrame(Frame.load(f));status=f.name;progress=1f
    }
    fun startHoo(){
        val a=output?:return
        val b=lastLayer?:return
        begin(listOf(a,b).map {Photo(it.name,it.lastModified(),it.length())},channels=true,hoo=true)
    }
    fun runLinear(previewOnly:Boolean)=launch {linearNow(previewOnly)}
    private suspend fun linearNow(previewOnly:Boolean,trimRgb:Boolean=false){
        var cropFits=emptyList<Fit>()
        val job=currentCoroutineContext().job
        val v=linear
        val kind=v.tool
        val starNames=listOf("Starless","Shrink","Stars","Mask","Recombined")
        val label=listOf(listOf("LRGB","SHO","HOO")[v.palette],if(rig.cfg["spectral"]=="1")"SPCC" else "PCC","RL","PixelMath",starNames[v.starMode],"Deband","Ha")[kind]
        val dual=kind==6
        val split=kind==4&&v.starMode==0
        val rejoin=kind==4&&v.starMode==4
        val paths=mutableListOf<String>()
        var args=v.options(0.0)
        var info=label
        var pixels:Long
        linearInfo=""
        if(kind==0){
            val ids=when(v.palette){
                0->v.names.take(3)+v.names[3].takeIf {it.isNotEmpty()}.let {listOfNotNull(it)}
                1->v.names.take(3)
                else->listOf(v.names[0],v.names[1],v.names[1])
            }
            val channels=ids.map {id->requireNotNull(mono.find {it.id==id}){tr("请选择单色通道","Choose mono channels")}}
            val base=channels.first()
            pixels=base.pixels
            val fits=channels.map {s->
                check(s.meta.take(2)==base.meta.take(2)){"FITS · W × H"}
                paths+=path(s)
                if(v.align&&base.id!=s.id)alignDeep(base.stars,s.stars,base.fine,s.fine,base.bin)
                else Fit(Registration(),0.0,0)
            }
            if(trimRgb)cropFits=fits
            args+=fits.flatMap {it.model.native(1.0).toList()}
            if(fits.any {it.homography!=null})args+=fits.flatMap {it.matrix()}
            if(v.align)info+="  RMS ≤ "+fits.maxOf {it.rms}.f(2)+" px"
        }else{
            val src=requireNotNull(output){tr("请先叠加","Integrate first")}
            paths+=src.path
            val f=current?.takeIf {it.source==src}?:Frame.load(src)
            pixels=((f.w+1)*f.bin*(f.h+1)*f.bin).toLong()
            args=v.options(f.sigma)
            when(kind){
                1->{
                    require(f.color){tr("需要线性 RGB 图像","Linear RGB required")}
                    val store=rig.indexes
                    val cats=store.bands.filter {it.id in 4107..4119&&it.id in store.ready}.sortedBy {it.id}
                    val spcc=rig.cfg["spectral"]=="1"
                    val profile=if(spcc)spccProfiles.first() else spccProfiles.getOrElse(rig.cfg["spccProfile"].toIntOrNull()?:0){spccProfiles[0]}
                    check(tick(job,0.0,"WCS · "+label))
                    val solved=rig.blindSolve(f,publish=false)
                    job.ensureActive()
                    val plate=requireNotNull(solved.plate)
                    val radius=.55*hypot(hypot(plate.a,plate.c)*f.w,hypot(plate.b,plate.d)*f.h)
                    val spectral=if(!spcc)null else if(rig.cfg["xpUse"]=="1")
                        xpStars(solved.center,radius){check(tick(job,.3,"Gaia XP"))}
                    else readSpectra(File(store.dir,"response.csv"))
                    val merged=ArrayList<Double>()
                    if(spectral==null){
                    for(cat in cats){
                        val part=Native.tycho(File(store.dir,cat.parts.first().name).path,solved.center.ra,solved.center.dec,min(20.0,radius))
                        if(part!=null)for(x in part)merged+=x
                        if(merged.size>=200)break
                    }
                    val deepRows=loadLocalDeepCatalog(store.dir,solved.center.ra,solved.center.dec,min(20.0,radius))
                    for(x in deepRows)merged+=x
                    require(merged.isNotEmpty()){tr("请先在盲解页安装 4107 索引，或放入 Gaia/APASS 星表","Install 4107 in blind solve or add local Gaia/APASS catalog")}
                    }
                    val m=try{photometry(f,solved,spectral?.rows?:merged.toDoubleArray(),profile,spectral?.colors)}catch(ex:IllegalArgumentException){
                        error(ex.message+" · "+tr("请用宽带图像并检查星点饱和度和星表覆盖","Check broadband data, saturation and index coverage"))
                    }
                    for(k in 0..2){args[1+k]=m.gain[k];args[8+k]=m.sky[k]}
                    info+=" · "+(if(spectral!=null)"SPCC" else profile.id)+"  ★ "+m.n+"  RGB "+m.gain.joinToString(" / "){it.f(3)}+"  Δln "+m.scatter.f(3)
                }
                2->{
                    args[8]=v.psf.toDouble();args[9]=v.beta;args[10]=v.regularize
                    if(v.psf==3){
                        val stars=f.stars
                        val isolated=stars.filter {a->stars.none {b->a!==b&&(a-b).len*f.bin<22.0}}
                        require(isolated.size>=3){tr("实测 PSF 需要至少 3 颗孤立星","Measured PSF needs ≥3 isolated stars")}
                        args+=isolated.take(100).flatMap {listOf((it.x+.5)*f.bin-.5,(it.y+.5)*f.bin-.5)}
                    }
                    info+=" · "+listOf("Gaussian","Moffat","Airy","PSF")[v.psf]+
                        (if(v.psf==3)"" else "  σ "+v.sigma.f(2))+" × "+v.steps
                }
                6->require(f.color){tr("请先叠加双窄带彩色照片","Integrate dual-band RGB first")}
                3->{
                    args[4]=if(';' in v.formula)1.0 else 0.0
                    val aux=pixelVariables(v.formula)
                    for(i in 0..(aux.maxOrNull()?:-1)){
                        val file=rig.files.firstOrNull { it.name==v.variables[i] && it.extension.lowercase() in listOf("fits","fit") }
                        if(i in aux)require(file!=null){"PixelMath · "+"XYZ"[i]+" ?"}
                        paths+=(file?:src).path
                    }
                    args+=statPrograms(v.formula,paths){job.ensureActive()}
                }
            }
        }
        if(previewOnly)args[11]=640.0
        val target=if(previewOnly)dir else rig.dir
        require(target.usableSpace>67108864L+(if(previewOnly)640L*640 else pixels)*(if(split)24 else 12)){tr("空间不足","Insufficient space")}
        val part=File.createTempFile("linear-",".part",target)
        check(part.delete())
        val pair=File(part.path+".pair")
        try{
            val stats=if(kind>=4){
                val aux=if(rejoin)requireNotNull(starLayer){tr("先分离星点并保留星层","Split stars first")} else pair
                Native.layers(arrayOf(part.path,paths.first(),aux.path),v.layerOptions(previewOnly)){tick(job,it/1000.0,label)}
            }else Native.process(arrayOf(part.path,*paths.toTypedArray()),args){tick(job,it/1000.0,label)}
            job.ensureActive()
            requireNotNull(stats){
                if(kind==2&&v.psf==3)tr("未找到 3 颗可测量星点，请改用解析模型","Need 3 usable stars · try analytic PSF")
                else "FITS · "+label
            }
            if(kind==4&&!rejoin||kind==2&&v.psf==3)info+="   ★ "+stats[5].toInt()
            if(dual)info+="  B × "+stats[6].f(2)+(if(stats[7]<0)" − " else " + ")+abs(stats[7]).f(2)
            if(stats[2]>0)info+=tr("  缺失或无效 ","  Missing/invalid ")+stats[2].toLong()
            if(previewOnly){
                setFrame(Frame(Frame.load(part).data))
                status=tr("中心试算 · 未保存","Center test · unsaved")
            }else{
                val stamp=System.currentTimeMillis()
                val next=File(rig.dir,"Deep-"+label.replace(" ","-")+"-"+stamp+".fits")
                val other=if(dual||split)File(rig.dir,"Deep-"+(if(dual)"OIII" else "Stars")+"-"+stamp+".fits")else null
                if(trimRgb)trimOverlap(part,cropFits){job.ensureActive()}
                val data=Frame.load(part).data
                job.ensureActive()
                if(other!=null){
                    check(!other.exists()&&pair.renameTo(other))
                    info+=" · "+other.name
                }
                if(next.exists()||!part.renameTo(next)){
                    other?.delete()
                    error("FITS · "+next.name)
                }
                versions=versions+JSONObject().put("file",output?.name.orEmpty()).put("pair",other?.name).put("completed",completed)
                    .put("report",report).put("settings",linearJson()).put("result",next.name).put("info",info)
                completed=label+" · "+stats[4].toInt()+tr(" 张  /  "," frames  /  ")+stats[3].f(1)+" s"
                report=info;output=next;setFrame(Frame(data,next));page=if(dual||split)6 else 4;rig.refresh()
                status=tr("已生成新版本","New version")+" · "+label
            }
            linearInfo=info;progress=1f
        }finally{part.delete();pair.delete()}
    }
    private var task:Job?=null
    private var preview:Job?=null
    private var saved:Job?=null
    private var started=0L

    private val dir get()=if(id.isEmpty())File(rig.app.cacheDir,"master-work31").apply{mkdirs()} else File(root,id)
    val group get()=all.filter { it.group==active }
    val chosen get()=group.filter { it.selected }
    val ref get()=chosen.firstOrNull {it.id==reference}?:all.withIndex().filter{it.value.selected&&it.value.group==active}
        .maxByOrNull {it.value.score/(1+abs(it.index-all.size/2)*.2/all.size)}?.value
    val item get()=group.getOrNull(index)
    val estimate get()=chosen.firstOrNull()?.let { s->
        val extra=if(s.kind==0)4 else if(s.kind==3)1 else 0
        val area=if(s.kind==0&&linear.zoom>0)ceil(s.meta[0].toDouble()*linear.zoom).toLong()*ceil(s.meta[1].toDouble()*linear.zoom).toLong() else s.pixels
        area*(if(s.cfa.isNotEmpty()||s.meta[2]=="3")12 else 4)+s.pixels*4*s.meta[2].toInt()*extra+67108864
    }?:0L
    fun tr(c:String,e:String)=rig.tr(c,e)
    fun record(name:String,target:String,kind:String,sec:Double,filter:String,guide:String,seriesId:Long?=null,offset:String="",context:JSONObject?=null){
        last=name
        val local=File(rig.dir,name)
        val snap=context?:if(local.isFile)JSONObject().put("key",Photo(name,local.lastModified(),local.length()).key31())else null
        val j=JSONArray(listOf(target,kind,sec.toString(),filter,guide,rig.cam,offset,snap))
        prefs.edit().putString(name,j.toString()).apply()
        if(seriesId!=null)accept(name,seriesId,guide)
    }
    fun recordedSlot(name:String)=prefs.getString(name,null)?.let {JSONArray(it).optString(3).toIntOrNull()}
    fun reviewName(row:Long)=prefs.getString("review.$row",null)
    fun review(row:Long,name:String?) {
        prefs.edit().putString("review.$row",name).apply()
    }
    fun resolveReview(row:Long,received:Boolean){
        val name=reviewName(row)?:return
        if(received)accept(name,row,"MANUAL") else {
            rig.archive.reviewed(name,true)
            val j=prefs.getString(name,null)?.let(::JSONArray)
            if(j!=null)prefs.edit().putString(name,j.put(4,"! REJECTED").toString()).apply()
        }
        review(row,null)
    }
    fun accept(name:String,row:Long,quality:String) {
        val j=prefs.getString(name,null)?.let(::JSONArray)?:return
        j.put(4,quality)
        rig.archive.reviewed(name,needsReview(quality))
        val identity=j.optJSONObject(7)?.optString("key")
        val names=(accepted(row)+name).distinct()
        prefs.edit().remove("review.$row").putString(name,j.toString()).putLong("lastAcceptedRow",row)
            .putString("identity.$row.$name",identity)
            .putLong("size.$row.$name",j.optJSONObject(7)?.optLong("bytes",-1)?:-1)
            .putString("accepted.$row",names.joinToString("\n")).apply()
        seriesRow=row;series=names
    }
    var redoHistory by mutableStateOf(listOf<Edit>())
    private fun resetEdits(current:Edit, savedHistory:List<Edit>){
        edit=current
        history=savedHistory
        redoHistory=emptyList()
    }
    fun commitEdit(previous:Edit){
        if(previous==edit)return
        history=history.takeLast(39)+previous
        redoHistory=emptyList()
    }
    fun change(e:Edit,remember:Boolean=true){
        val previous=edit
        edit=e
        if(remember)commitEdit(previous)
        saveLater()
    }
    fun undo(){history.lastOrNull()?.let {redoHistory=redoHistory.takeLast(39)+edit;change(it,false);history=history.dropLast(1)}}
    fun redo(){redoHistory.lastOrNull()?.let {history=history.takeLast(39)+edit;change(it,false);redoHistory=redoHistory.dropLast(1)}}
    private fun file(p:Photo)=File(cache,digest(listOf(p.uri,p.name,p.time,p.bytes).joinToString("|"))+".fits")
    fun thumb(s:Shot)=File(dir,s.id+".jpg")
    private fun source(p:Photo)=if(p.uri==null&&!p.name.endsWith(".fz",true)&&!File(p.name).isRaw()) File(rig.dir,p.name) else file(p)
    private fun prepare(p:Photo):List<String>{
        val dst=source(p)
        val staged=dst.parentFile==cache
        require(photoName(p.name))
        val part=File(cache,dst.name+".part")
        if(staged)part.delete()
        val f=rig.photos.open(p)
        try{
            check(f.exists()&&(p.bytes<=0||f.length()==p.bytes)){"Changed · "+p.name}
            val m=requireNotNull(Native.sensor(arrayOf(f.path,if(staged)part.path else ""),f.isRaw())){"Decode · "+p.name}.toMutableList()
            if(staged)check(part.renameTo(dst)){"Cache"}
            val data=prefs.getString(p.name,null)?.let(::JSONArray)
            val key=data?.optJSONObject(7)?.optString("key")
            if(data!=null && (key==null&&p.uri==null || key==(p.uri?.toString()?:p.key31()))){
                m[5]=data.getString(0);m[6]=data.getString(1);m[7]=data.getString(2)
                if(m[10].isEmpty())m[10]=data.getString(3)
                if(m[4].isEmpty())m[4]=data.getString(5)
                if(m[13].isEmpty())m[13]=data.optString(6,"")
            }
            return m
        }finally{
            if(staged)part.delete()
            if(p.uri!=null){f.delete();f.parentFile?.delete()}
        }
    }
    fun path(s:Shot):String {
        val f=source(s.photo)
        if(!f.isFile){
            val m=prepare(s.photo)
            check(m.take(5)==s.meta.take(5)&&m.slice(11..12)==s.meta.slice(11..12) && (s.meta.size<14||m[13]==s.meta[13])){"Source changed"}
        }
        if(f.parentFile==rig.dir)check(f.lastModified()==s.photo.time&&f.length()==s.photo.bytes){"Changed · "+s.photo.name}
        return f.path
    }
    private fun analyze(p:Photo):Shot{
        val meta=prepare(p).toMutableList()
        val entry=rig.archive.entries[p.key31()]
        if(entry!=null){
            if(entry.exposure>0)meta[7]=entry.exposure.toString()
            if(entry.gain.isNotEmpty())meta[8]=entry.gain.numberKey()
            entry.temp?.let {meta[9]=it.toString()}
            if(entry.filter.isNotEmpty())meta[10]=entry.filter
            if(entry.offset.isNotBlank())meta[13]=entry.offset
        }
        val args=arrayOf(source(p).path,meta[3])
        val f=Frame(requireNotNull(Native.sensorPreview(args,1536)))
        require(f.bg.isFinite()&&f.sigma.isFinite())
        val kind=entry?.kind?.takeIf{it>=0}?:classifyFrame(meta[6],p.name).coerceAtLeast(0)
        val stars=if(kind==0)f.stars.filter { it.flux.isFinite()&&it.hfr.isFinite() } else emptyList()
        val fine=Native.profiles(args,stars.flatMap {listOf((it.x+.5)*f.bin-.5,(it.y+.5)*f.bin-.5)}.toDoubleArray())!!
            .toList().chunked(5).filter { row->row.all {it.isFinite()} }
        val guide=prefs.getString(p.name,null)?.let {JSONArray(it)}?.takeIf{
            val key=it.optJSONObject(7)?.optString("key")
            key==null&&p.uri==null || key==(p.uri?.toString()?:p.key31())
        }?.optString(4).orEmpty()
        fun med(v:List<Double>)=if(v.isEmpty())0.0 else v.median()
        val s=Shot(p,meta,kind,f.bg,f.sigma,f.bin,med(stars.take(25).map {it.hfr}),med(fine.map {it[2]}),med(fine.map {it[3]}),
            stars,fine.map {Star(it[0],it[1],it[4])},guide,selected=!needsReview(guide)&&entry?.mark!=-1,context31=entry?.json()?.toString().orEmpty())
        val a=SkySamples(f).options(Edit());a[53]=160.0
        val px=Native.develop(emptyArray(),f.data,a){true}!!
        val bm=Bitmap.createBitmap(px,2,px[0],px[0],px[1],Bitmap.Config.ARGB_8888)
        thumb(s).outputStream().use {bm.compress(Bitmap.CompressFormat.JPEG,85,it)};bm.recycle()
        return s
    }
    fun select(percent:Int){
        val g=group;if(g.isEmpty())return
        update(recommendFrames(g,percent,rig.archive.entries))
    }
    fun update(list:List<Shot>){
        val byId=list.associateBy {it.id}
        all=all.map {byId[it.id]?:it}
        invalidate()
    }
    private fun thermalGroups(rows:List<Shot>):List<Shot>{
        val index=rig.archive.entries
        val batches=rows.filter{it.kind==1||it.kind==4}.map{it.entry(index)}.calibrationBatches(temperatureLimit)
        val keys=buildMap {
            for(batch in batches){
                val key="T321|"+batch.first().id
                for(e in batch)put(e.id,key)
            }
        }
        return rows.map{ s->keys[s.id]?.let{s.copy(thermalBatch=it)}?:s }
    }
    fun changeGap(gap:Double){
        val id=item?.id
        temperatureLimit=gap
        all=thermalGroups(all)
        all.find{it.id==id}?.let { active=it.group;index=group.indexOf(it) }
        invalidate()
    }
    fun invalidate(){
        curve=null;secondsEstimate=0.0;versions=emptyList();linearInfo="";rejection=null;output=null;completed="";report="";reference=reference.takeIf {v->chosen.any {it.id==v}}?:""
        saveLater()
    }
    private fun setFrame(f:Frame?){current=f;samples=f?.let(::SkySamples)}
    fun view(i:Int){
        index=i
        val s=item?:return
        preview?.cancel()
        preview=rig.scope.launch {
            try{
                val f=Frame(Native.sensorPreview(arrayOf(path(s),s.cfa),1536)!!)
                ensureActive();setFrame(f)
            }catch(ex:Exception){if(isActive)status="! "+s.photo.name}
        }
    }
    fun switch(group:String){
        active=group;reference="";page=0;anchors=listOf("","");chooseAlignment(0);view(0)
    }
    @Synchronized fun deleteVersion(impact:MasterImpact):Boolean {
        try { return removeMasterVersion(root,impact) }
        finally { refresh() }
    }
    @Synchronized fun refresh(){
        projects=root.listFiles().orEmpty().filter {it.isDirectory&&File(it,"project.json").exists()}.sortedByDescending {it.name}
        val records=mutableListOf<Master31>()
        masterFiles=library.listFiles().orEmpty().filter {it.extension=="json"}.sortedByDescending {it.lastModified()}.mapNotNull {
            runCatching {
                val j=JSONObject(it.readText())
                val shot=Shot.read(j)
                val file=File(library,it.nameWithoutExtension+".fits")
                require(shot.kind in 1..4)
                val inputs=if(j.has("sources"))j.strings("sources") else emptyList()
                val source=shot.entry(emptyMap(),j.optJSONObject("capture"))
                val problem=if(shot.kind==3&&shot.meta[2]=="3"&&shot.meta.size<14)"RGB30"
                    else masterProblem(file,source,inputs.size)
                records+=Master31(file,source,inputs.size,j.optString("correction","?"),inputs,
                    if(j.has("deps"))j.strings("deps") else emptyList(),j.optInt("method",-1),problem,
                    j.optString("minTemp").toDoubleOrNull()?:source.temp,
                    j.optString("maxTemp").toDoubleOrNull()?:source.temp)
                shot to file
            }.getOrNull()
        }
        catalog=records
    }
    private fun launch(block:suspend ()->Unit){
        if(running||rig.busy||rig.guiding)return
        preview?.cancel()
        androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
            running=true;rig.busy=true;paused=false;progress=0f
        }
        started=System.currentTimeMillis()
        status=tr("准备处理","Preparing")
        val wake = runCatching {
            rig.app.getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "stratum:deep")
                ?.apply { setReferenceCounted(false); acquire(2 * 60 * 60 * 1000L) }
        }.getOrNull()
        task=rig.scope.launch(start=CoroutineStart.UNDISPATCHED) {
            try{yield();block()}
            catch(e:Exception){
                status=if(!isActive)tr("已停止，原片保留","Stopped · originals retained") else "! "+(e.message?:e.javaClass.simpleName)
                rig.log(status)
            }finally{
                runCatching {save()}
                runCatching { if (wake?.isHeld == true) wake.release() }
                // Observers must never see a finished job while the rig is
                // still locked. Otherwise the next action is silently skipped.
                androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                    paused=false;rig.busy=false;running=false
                }
            }
        }
    }
    val siril=SirilEngine(this)
    fun runSiril()=launch { siril.execute() }
    fun stop(){paused=false;task?.cancel()}
    private fun tick(job:Job,p:Double,label:String):Boolean {
        while(paused&&job.isActive)Thread.sleep(80)
        if(!job.isActive)return false
        progress=p.toFloat()
        val elapsed=System.currentTimeMillis()-started
        status=label+if(p in .01.. .999)"   ·   ≈ "+(elapsed*(1-p)/p/1000).toLong()+" s" else ""
        return true
    }
    fun begin(photos:List<Photo>?=null,names:List<String>?=null,channels:Boolean=false,hoo:Boolean=false,quickEdit:Boolean=false,initialMode:FlatMode?=null,initialChoices:Map<Int,String> = emptyMap()){
        if(rig.busy||rig.guiding)return
        val receipt=if(names!=null && names==series)seriesRow else null
        visible=true
        launch {
            saved?.join()
            rig.archive.scan(false)
            root.mkdirs();library.mkdirs();cache.mkdirs();refresh()
            val files=photos?:buildList {
                addAll(rig.files.map { Photo(it.name,it.lastModified(),it.length()) })
                rig.photos.tree?.let {addAll(rig.photos.list(it))}
            }.filter {names==null||it.name in names}
            val inputs=if(receipt!=null)requireNotNull(names).distinct().map {name->
                val key=acceptedKey(receipt,name)
                requireNotNull(files.singleOrNull { it.name==name && key!=null && (it.uri?.toString()?:it.key31())==key &&
                    (it.uri==null || prefs.getLong("size.$receipt.$name",-1) in listOf(-1L,it.bytes))
                }){tr("原片缺失、已变更或身份不明，请从图库核对","Original missing, changed or unverified. Check Files")+" · "+name}
            }else files.distinctBy {it.uri?.toString()?:it.name}
            require(inputs.isNotEmpty()){tr("没有本地原片","No local frames")}
            // Discard only our disposable sensor copies from other selections.
            val retained=inputs.map {file(it).name}.toSet()
            cache.listFiles()?.filter {it.name !in retained}?.forEach {it.delete()}
            secondsEstimate=0.0
            id=System.currentTimeMillis().toString();dir.mkdirs()
            temperatureLimit=DEFAULT_GAP;requireThermal=false;flatOverride=initialMode;preferences31=initialChoices;lastCal=""
            alignment=0;anchors=listOf("","");mark=-1;equalSpacing=false
            weighting=0;fujiEdge=false;fujiFix=false
            linear=LinearSettings();versions=emptyList();linearInfo=""
            curve=null;page=0;rejection=null;all=emptyList();reference="";output=null;completed="";report="";resetEdits(Edit(),emptyList())
            warnings=emptyList();setFrame(null);disabled=emptySet();active="";index=0
            val job=currentCoroutineContext().job
            val list=mutableListOf<Shot>()
            inputs.forEachIndexed { i,p->
                check(tick(job,i.toDouble()/inputs.size,tr("分析","Analyze")+"  "+(i+1)+" / "+inputs.size))
                try {
                    if(source(p).parentFile==cache)check(cache.usableSpace>max(134217728L,p.bytes*2)){"Storage"}
                    list.add(analyze(p))
                }catch(ex:Exception){warnings=warnings+(p.name+" · "+ex.message)}
            }
            all=thermalGroups(list);require(list.isNotEmpty()){warnings.firstOrNull()?:"FITS / RAW"}
            val initial=if(channels)mono.firstOrNull() else null
            active=initial?.group?:all.firstOrNull {it.kind==0}?.group?:all.first().group
            select(0)
            // Disk and surface sequences can have no detectable stars.
            if(list.all {it.photo.name.startsWith("SER-")}){
                alignment=2;select(100)
            }
            val s=ref?:group.first()
            index=group.indexOfFirst { it.id==s.id }
            setFrame(Frame(Native.sensorPreview(arrayOf(path(s),s.cfa),1536)!!))
            progress=1f;status=tr("分析完成","Analysis complete")+" · "+all.size
            if(channels){
                page=6;professional=true
                if(hoo&&mono.size==2)linear=LinearSettings(palette=2,align=false,names=mono.map {it.id}+listOf("",""))
                if(mono.isEmpty())status=tr("未找到单色亮场 FITS，请更换图库筛选","No mono lights · change Files filter")
            }
            save();refresh()
            if(quickEdit && item?.kind==0 && all.size==1){
                professional=false
                disabled=setOf(1,2,3,4)
                integrateNow()
            }
        }
    }
    fun saveLook()=editJson(edit).toString()
    fun loadLook(raw:String){
        val stored=readEdit(JSONObject(raw))
        change(stored.copy(points=edit.points,order=edit.order,values=stored.values.take(15)+edit.values.drop(15)))
    }
    private fun editJson(v:Edit)=JSONObject().apply {
        put("grade",JSONArray(v.grade.v));put("v",JSONArray(v.values));put("p",JSONArray(v.points));put("degree",v.order);put("neutral",v.neutral)
    }
    private fun readEdit(j:JSONObject)=Edit(j.getJSONArray("v").doubles(),j.getJSONArray("p").doubles().map {it.toInt()},j.getInt("degree"),j.getBoolean("neutral"),Grade.restore(j.optJSONArray("grade")?.doubles()))
    fun saveLater(){
        saved?.cancel()
        saved=rig.scope.launch {delay(300);save()}
    }
    @Synchronized private fun save(){
        if(id.isBlank()||all.isEmpty())return
        val f=File(dir,"project.json")
        val tmp=File(dir,"project.tmp")
        val j=JSONObject().apply{
            put("weight",weighting);put("edge",fujiEdge);put("fix",fujiFix)
            put("linear",linearJson());put("versions",JSONArray(versions));put("info",linearInfo)
            put("rows",JSONArray(all.map {it.json()}));put("active",active);put("ref",reference)
            put("activeId",group.firstOrNull()?.id)
            put("choices32",JSONObject(preferences31.mapKeys{it.key.toString()}))
            put("flat31",flatOverride?.name);put("used31",lastCal);put("maxGap",temperatureLimit);put("strictThermal",requireThermal)
            put("alignment",alignment);put("anchors",JSONArray(anchors));put("even",equalSpacing)
            put("mode",mode);put("master",masterMode);put("low",low);put("high",high)
            put("disabled",JSONArray(disabled.toList()));put("edit",editJson(edit))
            put("history",JSONArray(history.map(::editJson)));put("output",output?.name)
            put("report",report);put("completed",completed);put("page",page)
        }
        tmp.writeText(j.toString());check(tmp.renameTo(f))
        val subject=linearBase?:item
        val name=subject?.let {it.target.ifBlank {it.photo.name}}.orEmpty().take(28)
        val summary=completed.ifBlank {chosen.size.toString()+" / "+group.size}
        runCatching {File(dir,"title.txt").writeText(name+"  ·  "+summary.take(38))}
    }
    fun open(folder:File)=launch {
        curve=null
        saved?.join()
        val j=JSONObject(File(folder,"project.json").readText())
        val rows=j.getJSONArray("rows")
        val savedRows=List(rows.length()){Shot.read(rows.getJSONObject(it))}
        flatOverride=FlatMode.entries.find{it.name==j.optString("flat31")};lastCal=j.optString("used31")
        val choices=j.optJSONObject("choices32")
        preferences31=(1..4).mapNotNull { k-> choices?.optString(k.toString())?.takeIf{it.isNotBlank()}?.let{k to it} }.toMap()
        temperatureLimit=j.optDouble("maxGap",5.0).coerceIn(0.0,10.0);requireThermal=j.optBoolean("strictThermal",false)
        alignment=j.optInt("alignment",0);mark=-1;equalSpacing=j.optBoolean("even",false)
        anchors=if(j.has("anchors"))j.strings("anchors") else listOf("","")
        val restored=thermalGroups(savedRows)
        id=folder.name;all=restored;reference=j.getString("ref")
        val savedGroup=j.getString("active")
        val activeId=j.optString("activeId").ifBlank{reference}
        active=restored.find{it.id==activeId}?.group?:restored.find{it.legacyGroup==savedGroup}?.group?:savedGroup
        weighting=j.optInt("weight");fujiEdge=j.optBoolean("edge");fujiFix=j.optBoolean("fix")
        linear=readLinear(j.optJSONObject("linear"));linearInfo=j.optString("info")
        val stack=j.optJSONArray("versions")?:JSONArray()
        versions=List(stack.length()){stack.getJSONObject(it)}
        mode=StackMethod.from(j.getInt("mode")).code;masterMode=StackMethod.from(j.getInt("master")).code;low=j.getDouble("low");high=j.getDouble("high")
        disabled=j.getJSONArray("disabled").doubles().map {it.toInt()}.toSet()
        val h=j.getJSONArray("history")
        resetEdits(readEdit(j.getJSONObject("edit")),List(h.length()){readEdit(h.getJSONObject(it))})
        output=j.optString("output").takeIf {it.isNotEmpty()}?.let {File(rig.dir,it)}?.takeIf {it.exists()}
        rejection=output?.let {android.graphics.BitmapFactory.decodeFile(File(dir,it.name+".png").path)}
        report=j.optString("report");completed=j.optString("completed");index=0;warnings=emptyList()
        setFrame(null);page=if(j.optInt("page")==6)6 else if(output!=null)4 else j.optInt("page").coerceIn(0,3)
        secondsEstimate=0.0
        if(group.isEmpty()&&all.isNotEmpty())active=all.first().group
        val s=ref?:group.first()
        setFrame(output?.let {Frame.load(it)}?:Frame(Native.sensorPreview(arrayOf(path(s),s.cfa),1536)!!))
        status=tr("已恢复工程","Project restored")
    }
    fun close(){
        if(running)return
        visible=false;preview?.cancel();setFrame(null);saveLater()
    }
    fun projectsOnly(){refresh();page=0;status=tr("选择工程","Select project");visible=true}
    private fun combine(inputs:List<Shot>,masters:List<File?>,out:File,job:Job,benchmark:Boolean=false,stack:StackParams=StackParams(mode,low,high),channel:String=""):DoubleArray{
        require(inputs.size in 1..9999){tr("单组最多 9999 张，请分组选片","Select up to 9999 frames per group")}
        val first=inputs.first()
        val light=first.kind==0
        val referenceFrame=first
        val cpu=if(rig.app.getSystemService(PowerManager::class.java).currentThermalStatus>=PowerManager.THERMAL_STATUS_MODERATE)2
            else (Runtime.getRuntime().availableProcessors()-1).coerceIn(2,4)
        val useHomog = light && inputs.any { it.fit?.homography != null }
        val options=doubleArrayOf(first.kind.toDouble(),stack.method.toDouble(),stack.lo,stack.hi,inputs.sumOf {it.seconds},cpu.toDouble(),0.0)+
            inputs.flatMap {s->
                val m=s.fit?.model?.takeIf {light}?:Registration()
                val gain=if(light)(referenceFrame.noise/s.noise).coerceIn(.25,4.0) else 1.0
                listOf(m.a,m.b,m.x,m.y,gain,if(light)referenceFrame.bg-gain*s.bg else 0.0)
            }+if(light)listOf(linear.zoom,linear.fraction,if(linear.cfa)1.0 else 0.0,
                if(fujiEdge)1.0 else 0.0,if(fujiFix)1.0 else 0.0)+
                reliability(inputs.map {Triple(it.width,it.noise,it.stars.size)},weighting)+
                (if(useHomog) inputs.flatMap { s ->
                    s.fit?.homography?.toList() ?: (s.fit?.model ?: Registration()).let { m ->
                        listOf(m.a, -m.b, m.x, m.b, m.a, m.y, 0.0, 0.0)
                    }
                } else emptyList())
                else emptyList()
        if(light&&linear.zoom>0){
            val w=ceil(first.meta[0].toDouble()*linear.zoom);val h=ceil(first.meta[1].toDouble()*linear.zoom)
            require(w<=65536&&h<=65536&&w*h<=256000000){"Drizzle · 256 MP"}
        }
        val sig=digest("rgb-cal2/"+channel+id+inputs.joinToString {it.id}+options.toList().filterIndexed {i,_->i!=5}+masters.map {it?.name})
        val part=File(out.parentFile,".deep-$sig.part")
        val mark=File(dir,"$sig.tile")
        if(!benchmark&&part.exists())options[6]=mark.takeIf {it.exists()}?.readText()?.toDoubleOrNull()?:0.0
        if(!benchmark&&options[6]==0.0)part.delete()
        val files=arrayOf(part.path,*masters.map {it?.path.orEmpty()}.toTypedArray(),channel+first.cfa,*inputs.map {path(it)}.toTypedArray())
        started=System.currentTimeMillis()
        val label=deepTypes[first.kind]+" × "+inputs.size
        if(benchmark){
            files[0]=""
            return requireNotNull(Native.reduce(files,options){tick(job,.95,tr("测算耗时","Estimating"))})
        }
        val stats=Native.reduce(files,options){p->
            if(p<0){
                val tmp=File(dir,"$sig.tmp")
                tmp.writeText((-p).toString());tmp.renameTo(mark)
                job.isActive
            }
            else tick(job,p/1000.0,label+"  "+p/10+"%")
        }
        if(stats==null&&job.isActive){mark.delete();error(tr("叠加失败，检查文件或空间后重试","Integration failed · check files and space"))}
        job.ensureActive()
        check(!out.exists()&&part.renameTo(out));mark.delete()
        File(part.path+".reject").delete()
        return requireNotNull(stats)
    }
    // Only a reviewed plan may add files outside the project. Recheck decoded sensor geometry.
    private fun materialize(plan:CalPlan,base:Shot,job:Job,build:List<Shot>?=null,stacks:Map<Int,StackParams> = emptyMap()):List<File?>{
        require(plan.unavailable.isEmpty()){tr("手选校准帧已不可用，请重新匹配","Selected calibration unavailable. Match again.")}
        require(plan.missing.isEmpty()){tr("缺少指定的校正帧","Required calibration missing")}
        val index=rig.archive.entries
        val project=all.associateBy{it.id}
        val made=mutableMapOf<Int,File>()
        fun get(k:Int,target:Shot):File?{
            val pick=plan.picks[k]?:return null
            val master=pick.master
            fun validate(s:Shot){
                require(s.kind==k && (s.format31.isEmpty()||target.format31.isEmpty()||s.format31==target.format31) && s.sensor==target.sensor && s.offset==target.offset &&
                    (s.meta[8].isBlank()||target.meta[8].isBlank()||s.meta[8].numberKey()==target.meta[8].numberKey()) &&
                    (k!=3||s.meta[10].isBlank()||target.meta[10].isBlank()||s.meta[10]==target.meta[10]) &&
                    (k!=1&&k!=4||s.seconds==0.0||target.seconds==0.0||s.seconds==target.seconds) &&
                    (k!=1&&k!=4||s.degrees==null||target.degrees==null||withinTemperatureGap(s.temperatureGap(target),temperatureLimit))){
                    tr("解码参数不匹配","Decoded parameters differ")+" · "+s.photo.name
                }
            }
            if(master!=null){
                require(!rig.cfg.yes("skipMaster."+master.file.name)&&
                    catalog.any{it.file==master.file&&it.problem==null}&&
                    masterProblem(master.file,master.source,master.count)==null){
                    tr("主帧不可用，请重新匹配","Master unavailable. Match again.")+" · "+master.file.name
                }
                validate(masterFiles.first{it.second==master.file}.first)
                return master.file
            }
            made[k]?.let{return it}
            val inputs=pick.rows.map { e->
                job.ensureActive()
                val s=project[e.id]?:analyze(e.photo())
                require(s.selected&&index[e.id]?.mark!=-1)
                validate(s);s
            }
            if(k==4)require(inputs.all {s->
                suitability(s.entry(index),target.entry(index),rig.archive.life().copy(gap=temperatureLimit,strict=requireThermal)).errors.isEmpty()
            }){tr("请复核暗平场的观测夜和参数","Check dark flat night and settings")}
            val dependencies=if(k==3)deps31(plan,inputs.first(),::get) else listOf(null,null,null)
            return buildMaster(inputs,dependencies,job,stacks[k]?:StackParams(masterMode)).also{made[k]=it}
        }
        if(build!=null){
            val deps=if(base.kind==3)deps31(plan,base,::get) else listOf(null,null,null)
            return listOf(buildMaster(build,deps,job,StackParams(masterMode)))
        }
        val dark=get(1,base)
        return listOf(dark,if(dark==null&&plan.allowLightBias)get(2,base)else null,get(3,base))
    }
    private fun deps31(plan:CalPlan,flat:Shot,get:(Int,Shot)->File?)=when(plan.flatUse){
        "DARKFLAT"->listOf(requireNotNull(get(4,flat)),null,null)
        "BIAS"->listOf(null,requireNotNull(get(2,flat)),null)
        else->listOf(null,null,null)
    }
    fun manufacture(rows:List<Entry31>,plan:CalPlan,method:Int)=launch {
        require(rows.isNotEmpty()&&rows.all{it.kind>0&&it.mark>=0&&!it.review}&&rows.calibrationBatches().size==1)
        library.mkdirs();cache.mkdirs();refresh()
        masterMode=method
        val job=currentCoroutineContext().job
        val shots=rows.map{job.ensureActive();analyze(it.photo())}
        require(shots.all{it.selected&&it.kind==rows.first().kind})
        val f=materialize(plan,shots.first(),job,shots).first()!!
        status=tr("已生成","Created")+" · "+f.name
        rig.log(status)
    }
    private fun buildMaster(inputs:List<Shot>,masters:List<File?>,job:Job,stack:StackParams):File {
        val first=inputs.first()
        val entries=inputs.map{it.entry(rig.archive.entries)}
        require(entries.calibrationBatches(temperatureLimit).size==1){
            tr("请按设备、光路及温度分组制作","Group by device, optics and temperature")
        }
        require(inputs.all{it.format31==first.format31&&it.sensor==first.sensor&&it.offset==first.offset&&it.kind==first.kind&&
            it.meta[8].numberKey()==first.meta[8].numberKey()&&(it.kind==2||it.seconds==first.seconds)&&
            (it.kind!=3||it.meta[10]==first.meta[10])}){
            tr("请按实际参数分组","Group by sensor settings")
        }
        val name=digest("cal31/"+inputs.joinToString {it.id+it.kind}+masters.map {it?.name}+stack+System.nanoTime())
        val out=File(library,"$name.fits")
        val correction=if(masters[0]!=null)"DARKFLAT" else if(masters[1]!=null)"BIAS" else "NONE"
        val readings=if(first.kind in listOf(1,4))entries.mapNotNull{it.temp} else emptyList()
        val mean=when {
            readings.isEmpty()->first.degrees
            readings.min()==readings.max()->readings.first()
            else->readings.average()
        }
        val capture=entries.minBy{it.taken}.copy(temp=mean)
        val representative=if(readings.isEmpty())first else first.copy(
            meta=first.meta.toMutableList().apply { set(9,mean.toString()) },context31=capture.json().toString())
        val meta=representative.json().put("capture",capture.json())
            .put("minTemp",readings.minOrNull()).put("maxTemp",readings.maxOrNull())
            .put("sources",JSONArray(inputs.map{it.id})).put("names",JSONArray(inputs.map{it.photo.name}))
            .put("deps",JSONArray(masters.mapNotNull{it?.name})).put("method",stack.method).put("lo",stack.lo).put("hi",stack.hi).put("correction",correction)
        val tmp=File(library,"$name.json.part")
        try{
            tmp.writeText(meta.toString())
            combine(inputs,masters,out,job,stack=stack)
            check(tmp.renameTo(File(library,"$name.json")))
        }catch(t:Throwable){tmp.delete();out.delete();throw t}
        refresh()
        return out
    }
    private fun register(job:Job):List<Shot>{
        val selected=chosen
        if(alignment==0 && reference.isNotEmpty() && selected.isNotEmpty() &&
            selected.all{it.fit!=null&&it.fitRef==reference})return referenceFirst(selected,reference)
        // 2-pass auto reference selection: pick sharpest candidate with highest sequence overlap
        val base = if (alignment!=2 && reference.isEmpty() && selected.size >= 3) {
            val candidates = selected.sortedByDescending { it.score }.take(4)
            val probe = selected.filterIndexed { idx, _ -> idx % max(1, selected.size / 6) == 0 }.take(6)
            candidates.maxByOrNull { cand ->
                val ok = probe.count { s ->
                    s.id == cand.id || runCatching { alignDeep(cand.stars, s.stars, cand.fine, s.fine, cand.bin) }.isSuccess
                }
                ok * 1e6 + cand.score
            } ?: requireNotNull(ref) { "★" }
        } else requireNotNull(ref) { "★" }
        reference=base.id
        fun proxy(s:Shot)=Frame(requireNotNull(Native.sensorPreview(arrayOf(path(s),s.cfa),1024)))
        val surface=if(alignment==2)proxy(base) else null
        var fits=selected.mapIndexed {i,s->
            check(tick(job,i.toDouble()/selected.size,tr("配准","Registration")+"  "+(i+1)+" / "+selected.size))
            try{
                val fit=if(s.id==base.id)Fit(Registration(),0.0,s.fine.size)
                    else if(surface!=null)surfaceFit(surface,proxy(s))
                    else alignDeep(base.stars,s.stars,base.fine,s.fine,base.bin)
                s.copy(fit=fit,failure="",fitRef=if(alignment==0)base.id else "")
            }catch(ex:IllegalArgumentException){s.copy(fit=null,failure=ex.message?:"★")}
        }
        if(alignment==1){
            val positions=group.mapIndexed {i,s->s.id to i.toLong()}.toMap()
            val adjusted=cometStack(fits.filter {it.fit!=null},anchors,base.id){s->
                if(equalSpacing)positions.getValue(s.id) else cometTime(File(path(s)).inputStream().use {fitsHeader(it)}["DATE-OBS"].orEmpty())
            }.associateBy{it.id}
            fits=fits.map {adjusted[it.id]?:it}
        }
        val lookup=fits.associateBy {it.id}
        all=all.map {lookup[it.id]?:it}
        val good=fits.filter {it.fit!=null}
        require(good.size>=minOf(2,fits.size)){tr("配准不足，请更换参考帧","Too few matches · change reference")}
        // Native RGB normalization uses input zero. Keep files, transforms and weights together.
        return referenceFirst(good,base.id)
    }
    // Draft only. Use at most eight proxies and never retain an array of full frames.
    fun draft()=launch {
        val job=currentCoroutineContext().job
        val selected=register(job)
        val inputs=selected.take(8)
        val base=inputs.first()
        val sum=Frame(Native.sensorPreview(arrayOf(path(base),base.cfa),1024)!!)
        val w=sum.w;val h=sum.h;val n=w*h
        val counts=IntArray(n){1}
        inputs.drop(1).forEachIndexed {i,s->
            check(tick(job,(i+1.0)/inputs.size,tr("快速预览","Draft")))
            val f=Frame(Native.sensorPreview(arrayOf(path(s),s.cfa),1024)!!)
            val m=s.fit!!.model;val b=sum.bin;val shift=(b-1)/2
            for(y in 0 until h)for(x in 0 until w){
                val u=x*b+shift;val v=y*b+shift
                val hMatrix=s.fit.homography
                val d=if(hMatrix==null)1.0 else hMatrix[6]*u+hMatrix[7]*v+1
                val xx=(((if(hMatrix==null)m.a*u-m.b*v+m.x else (hMatrix[0]*u+hMatrix[1]*v+hMatrix[2])/d)-shift)/b).roundToInt()
                val yy=(((if(hMatrix==null)m.b*u+m.a*v+m.y else (hMatrix[3]*u+hMatrix[4]*v+hMatrix[5])/d)-shift)/b).roundToInt()
                if(xx !in 0 until w||yy !in 0 until h)continue
                val p=y*w+x;val q=yy*w+xx;val c=++counts[p]
                for(k in 0 until if(f.color)4 else 1){
                    val a=4+if(k==0)p else n+p*3+k-1;val z=4+if(k==0)q else n+q*3+k-1
                    sum.data[a]+=(f.data[z]-sum.data[a])/c
                }
            }
        }
        secondsEstimate=combine(inputs,listOf(null,null,null),File(dir,"sample"),job,true)[4]*selected.size/inputs.size
        setFrame(Frame(sum.data));page=3;progress=1f
        status=tr("预览均值，未校准","Uncalibrated draft")+" × "+inputs.size
    }
    var curve by mutableStateOf<LightCurve?>(null)
    fun measureCurve(ids:List<Int>,radius:Int)=launch{
        curve=null
        val job=currentCoroutineContext().job
        val base=requireNotNull(ref)
        require(alignment==0 && base.cfa.isBlank() && base.kind==0){"★ · mono / RGB"}
        val stars=base.photometryStars()
        val picked=ids.map{stars[it]}
        require(picked.indices.all{i->(0 until i).all{j->(picked[i]-picked[j]).len>4*radius}}){"★ · overlapping apertures"}
        reference=base.id
        val frames=register(job)
        val skipped=chosen.filter{it.fit==null}.map{it.photo.name+" · ★"}.toMutableList()
        val points=frames.mapIndexedNotNull{i,shot->
            check(tick(job,i.toDouble()/frames.size,"Δ mag"))
            try{
                val positions=picked.map{shot.fit!!.map(it)}
                curvePoint(File(path(shot)),positions,radius,shot.photo.time,shot.seconds).copy(name=shot.photo.name)
            }catch(e:Exception){skipped+=shot.photo.name+" · "+e.message;null}
        }.sortedBy{it.mid}
        require(points.size>=2){"Δ mag · < 2 · "+skipped.firstOrNull().orEmpty()}
        curve=LightCurve(points,skipped,radius,ids)
        status="Δ mag · "+points.size+" / "+chosen.size
    }
    fun mosaic(feather:Int)=launch{
        val job=currentCoroutineContext().job
        val tiles=all.filter{it.kind==0&&it.selected}
        require(tiles.size in 1..32&&tiles.all{it.cfa.isBlank()}){"TAN · mono / RGB"}
        val out=File(rig.dir,"Deep-Mosaic-"+System.currentTimeMillis()+".fits")
        makeMosaic(tiles.map{File(path(it))},out,feather){check(tick(job,it,"WCS · TAN / SIP"))}
        val frame=Frame.load(out)
        versions=emptyList();rejection=null;linearInfo="";lastCal=""
        output=out;completed="Mosaic × "+tiles.size;report="TAN · "+feather+" px · "+out.name
        setFrame(frame);resetEdits(Edit(),emptyList());page=4;rig.refresh();progress=1f;status=completed
    }
    fun rgbInputs()=mono.filter{it.selected}.sortedBy{it.photo.name.replaceFirst(Regex("^I-[a-f0-9]{8}_"),"")}
    fun automatic(options:ProcessingRecipe,reviewed:CalPlan?=null)=launch {
        val base=requireNotNull(ref)
        require(base.kind==0)
        if(options.channels=="RGB"){
            val inputs=rgbInputs()
            require(inputs.size==3){"SSF · B/G/R ×3"}
            linear=LinearSettings(names=inputs.reversed().map{it.id}+"")
            resetEdits(Edit(),emptyList())
            linearNow(false,trimRgb=true)
            save()
            if(options.jpeg)saveJpeg(false)
            return@launch
        }
        if(options.channels.startsWith("Ha"))require(base.cfa.length==4){"SSF · Bayer required"}
        val proposal=reviewed?:plan31(base,script=options)
        require(options.excluded.none { it in proposal.picks }){"SSF · LIGHT · calibration changed"}
        val missing=options.missing(proposal)
        require(missing.isEmpty()){"SSF · "+missing.joinToString{deepTypes[it]}+" ?"}
        require(!options.biasForLight || 1 !in proposal.picks){"SSF · LIGHT · DARK + BIAS"}
        if(options.pcc)require((base.cfa.isNotEmpty()||base.meta[2]=="3")&&rig.indexes.ready.isNotEmpty()){"PCC · RGB / INDEX"}
        mode=options.method;low=options.lo;high=options.hi;masterMode=2
        linear=linear.copy(zoom=options.scale,fraction=options.drop,cfa=options.mosaic)
        if(reviewed==null)require(!proposal.uncorrected && proposal.picks.values.none{it.origin=="LIB" || it.warnings.isNotEmpty()}){tr("请确认校准方案","Review calibration")}
        integrateNow(proposal.copy(allowLightBias=!options.scriptedLights||options.biasForLight),options.masterStacks,options.channels)
        save()
        if(options.pcc){linear=linear.copy(tool=1);linearNow(false);save()}
        val style=Edit(order=1).preset(options.look)
        val developed=runCatching {requireNotNull(samples).options(style);style}.getOrElse {style.copy(order=0)}
        change(developed)
        page=4
        save()
        if(options.jpeg)saveJpeg(false)
        else status=tr("自动处理完成","Auto processing complete")+" · "+completed
    }
    fun integrate(reviewed:CalPlan?=null)=launch {integrateNow(reviewed)}
    private suspend fun integrateNow(reviewed:CalPlan?=null,stacks:Map<Int,StackParams> = emptyMap(),channels:String=""){
        val job=currentCoroutineContext().job
        val initial=requireNotNull(ref)
        val plan=reviewed?:plan31(initial)
        require(reviewed!=null||(!plan.uncorrected&&plan.picks.values.none{it.origin=="LIB"||it.warnings.isNotEmpty()})){tr("请确认校准方案","Review calibration")}
        require(rig.dir.usableSpace>estimate){tr("空间不足","Insufficient storage")}
        if(initial.kind!=0){
            val base=initial
            require(base.kind !in disabled){tr("请启用此校准类型","Enable this type")}
            materialize(plan,base,job,chosen)
            status=tr("已保存主校准帧","Saved sensor master")+" · "+deepTypes[base.kind]
        }else{
            val lights=register(job)
            val base=lights.first()
            save()
            val (dark,bias,flat)=materialize(plan,base,job,stacks=stacks)
            val stamp=System.currentTimeMillis()
            val narrow=channels.startsWith("Ha")
            val out=File(rig.dir,(if(narrow)"Deep-Ha-" else "Deep-")+stamp+".fits")
            val masters=listOf(dark,bias,flat)
            val stats=combine(lights,masters,out,job,channel=if(narrow)"H:" else "")
            val other=if(channels=="Ha + OIII")File(rig.dir,"Deep-OIII-$stamp.fits")else null
            if(other!=null){
                val raw=File(dir,"OIII-$stamp.part")
                try {
                    combine(lights,masters,raw,job,channel="O:")
                    matchOxygen(out,raw,other){job.ensureActive()}
                }catch(t:Throwable){out.delete();throw t}finally{raw.delete()}
            }
            val paths=listOf(dark,bias,flat).map{it?.name.orEmpty()}
            val used=JSONArray(paths).toString()
            File(dir,"calibration.json").writeText(used)
            File(dir,out.name+".cal.json").writeText(JSONObject().put("mode",plan.mode.name)
                .put("flat",plan.flatUse).put("masters",JSONArray(paths)).toString())
            lastCal=plan.mode.name+" · "+plan.flatUse+" · "+listOfNotNull(dark,bias,flat).joinToString{it.name}
            versions=emptyList();linearInfo=""
            output=out;completed=lights.size.toString()+" × "+base.seconds.f(2)+" s  /  "+lights.sumOf {it.seconds}.f(1)+" s"
            report=tr("剔除","Rejected")+" "+stats[0].toLong()+" / "+stats[1].toLong()+
                tr("  覆盖","  Coverage")+" "+(stats[2]*100).f(1)+"% · "+tr("全帧重叠","Full overlap")+" "+(stats[3]*100).f(1)+"%"
            if(narrow)report+=" · "+out.name+(other?.let{" + "+it.name+" · MAD"}?:"")
            if(weighting!=0)report+=" · "+listOf("","FWHM","σ","★","FWHM × σ × ★")[weighting]
            if(fujiFix&&base.cfa.length==36)report+=" · X-AF "+stats[6].toInt()
            if(linear.zoom>0)report+=" · Drizzle ×"+linear.zoom+" / "+linear.fraction.f(2)
            runCatching {saveRejection(stats,out)}
            rig.journal.record("CULL  "+base.target+"  "+lights.size+"/"+group.size+"  "+(100.0*(group.size-lights.size)/group.size).f(1)+"%  "+out.name)
            status=tr("叠加完成","Integrated");rig.refresh()
            setFrame(Frame.load(out));page=4;rig.log("$completed · $report")
        }
        progress=1f
    }
    fun export(uri:Uri,format:Int,small:Boolean)=launch {writeResult(uri,format,small)}
    fun directExport(share:Boolean)=launch {saveJpeg(share)}
    private suspend fun saveJpeg(share:Boolean){
        val res=rig.app.contentResolver
        val name="Stratum-"+System.currentTimeMillis()+".jpg"
        val media=android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val row=android.content.ContentValues().apply {
            put("_display_name",name);put("mime_type","image/jpeg");put("relative_path","Pictures/STRATUM/");put("is_pending",1)
        }
        val uri=requireNotNull(res.insert(media,row))
        try{
            writeResult(uri,2,share)
            row.clear();row.put("is_pending",0)
            check(res.update(uri,row,null,null)==1)
        } catch(t:Throwable){
            runCatching {res.delete(uri,null,null)}
            throw t
        }
        status=tr("已保存并校验","Verified")+" · Pictures/STRATUM/"+name
        if(share)withContext(Dispatchers.Main){
            val send=android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type="image/jpeg";putExtra(android.content.Intent.EXTRA_STREAM,uri)
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            rig.app.startActivity(android.content.Intent.createChooser(send,null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    private suspend fun writeResult(uri:Uri,format:Int,small:Boolean){
        val job=currentCoroutineContext().job
        val src=requireNotNull(output)
        check(current?.source==src){"Reload result"}
        val temp=File(dir,"export.part")
        try{
            if(format!=0){
                val a=requireNotNull(samples).options(edit)
                a[52]=format.toDouble();a[53]=if(small)2048.0 else 0.0
                requireNotNull(Native.develop(arrayOf(src.path,temp.path),null,a){tick(job,it/1000.0,tr("导出","Export"))})
            }
            job.ensureActive()
            val resolver=rig.app.contentResolver
            require(all.none {it.photo.uri==uri}){"Original"}
            copyVerified(if(format==0)src else temp,requireNotNull(resolver.openOutputStream(uri,"w"))){requireNotNull(resolver.openInputStream(uri))}
            status=tr("已导出并校验","Export verified");progress=1f
            val key=(linearBase?:ref)?.target.orEmpty().ifBlank {src.nameWithoutExtension}
            rig.journal.record("OUTPUT  "+key+"  "+completed+"  "+uri)
            val book=rig.observations;val old=book.entries[key]?:Observation()
            book.update(key,old.copy(notes=(old.notes+"\n"+completed+" "+report+"\n"+uri).trim()))
        }finally{temp.delete()}
    }

    fun loadResult() {
        val file=output?:return
        preview?.cancel()
        preview=rig.scope.launch {
            try{val frame=Frame.load(file);ensureActive();setFrame(frame)}catch(e:Exception){if(isActive)status="! FITS"}
        }
    }
    fun autoCrop(){
        val s=ref?:return
        val w=s.meta[0].toDouble();val h=s.meta[1].toDouble()
        val models=chosen.mapNotNull {it.fit}
        for(i in 0..49){
            val edge=i*.01
            val corners=listOf(edge,1-edge)
            if(models.all {m->corners.all {x->corners.all {y->
                val p=m.map(Star(x*(w-1),y*(h-1)))
                p.x in 0.0..w-1&&p.y in 0.0..h-1
            }}}){
                change(edit.set(15,edge).set(16,edge).set(17,1-edge).set(18,1-edge));return
            }
        }
        status=tr("没有中心重叠区域","No centered overlap")
    }
}
