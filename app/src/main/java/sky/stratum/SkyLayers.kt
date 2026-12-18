package sky.stratum

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import java.io.*
import java.nio.ByteBuffer
import kotlinx.coroutines.*
import kotlin.math.*

internal class SkyEdges(bytes:ByteArray){
    private val buf=ByteBuffer.wrap(bytes)
    private val rays=List(bytes.size/8){Target("",buf.float.toDouble(),buf.float.toDouble()).direction()}
    fun project(chart:Chart,span:Double):List<Offset>{
        val out=ArrayList<Offset>()
        for(i in rays.indices step 2){
            val p=rays[i];val q=rays[i+1]
            val a=p dot chart.z;val b=q dot chart.z
            if(min(a,b)<.04)continue
            val x=(p dot chart.east)/a;val y=(p dot chart.north)/a
            val u=(q dot chart.east)/b;val v=(q dot chart.north)/b
            if(min(x,u)>span||max(x,u)<-span||min(y,v)>span*3||max(y,v)<-span*3)continue
            out+=Offset(x.toFloat(),y.toFloat());out+=Offset(u.toFloat(),v.toFloat())
        }
        return out
    }
}

@Composable internal fun Rig.skyEdges(key:String,chart:Chart,span:Double):List<Offset>{
    val edges by produceState<SkyEdges?>(null,key){
        value=null
        if(key.isNotBlank())value=withContext(Dispatchers.IO){SkyEdges(app.assets.open("$key.bin").use {it.readBytes()})}
    }
    return remember(edges,chart,span){edges?.project(chart,span).orEmpty()}
}

internal fun readTransients(csv:String):List<Target>{
    val list=csv.lineSequence().map {it.trim()}.filter {it.isNotEmpty()&&!it.startsWith("#")}.toList()
    require(list.firstOrNull()?.lowercase()?.removePrefix("\uFEFF")=="name,ra_deg,dec_deg,mag" && list.size in 2..5001){"name,ra_deg,dec_deg,mag"}
    return list.drop(1).map {line->
        val parts=line.split(',').map {it.trim()}
        require(parts.size==4 && parts[0].length in 1..60 && parts[0].none(Char::isISOControl))
        val ra=parts[1].toDouble();val dec=parts[2].toDouble()
        val mag=parts[3].takeIf {it.isNotEmpty()}?.toDouble()
        require(ra>=0&&ra<360 && dec in -90.0..90.0 && (mag==null||mag.isFinite()))
        Target("SN "+parts[0].removePrefix("SN "),ra,dec,"Transient",254,mag)
    }
}

@Composable internal fun Rig.TransientKey(count:Int){
    var dialog by remember {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val open=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)scope.launch{
            runCatching {withContext(Dispatchers.IO){
                val bytes=requireNotNull(app.contentResolver.openInputStream(uri)).use {it.readNBytesCompat(1048577)}
                require(bytes.size<=1048576){"1 MiB"}
                val targets=readTransients(bytes.decodeToString())
                val file=File(app.filesDir,"supernova.csv")
                val tmp=File.createTempFile("sn-",".part",app.filesDir)
                try{tmp.writeBytes(bytes);check(tmp.renameTo(file))}finally{tmp.delete()}
                targets.size
            }}.onSuccess {
                cfg["snTimestamp"]=System.currentTimeMillis().toString()
                cfg["snVisible"]="1";log("SN · $it")
            }.onFailure{log("! SN · "+it.message)}
        }
    }
    Key("SN · $count",hot=cfg.yes("snVisible")){dialog=true}
    if(dialog)Sheet(tr("超新星 · 本地星表","Supernovae · local list"),{dialog=false}){
        Label(tr("导入 J2000 坐标，星等可空。仅离线显示，需自行更新。","J2000 positions, optional magnitude. Local snapshot only."),lines=4)
        Label("name,ra_deg,dec_deg,mag")
        cfg["snTimestamp"].toLongOrNull()?.let {Label(java.util.Date(it).toString())}
        Toggle("snVisible",tr("显示超新星","Show supernovae"))
        Key(tr("导入 CSV","Import CSV")){dialog=false;open.launch(arrayOf("*/*"))}
    }
}
