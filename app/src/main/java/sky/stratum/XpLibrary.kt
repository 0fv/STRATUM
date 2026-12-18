package sky.stratum

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import kotlin.math.*

internal data class ResponseCurve(val type:String,val name:String,val channel:String,val values:DoubleArray)
internal fun responseGrid(stream:InputStream)=GZIPInputStream(stream).bufferedReader().useLines{lines->
    lines.map{line->
        val cols=line.split('\t')
        require(cols.size==346)
        ResponseCurve(cols[0],cols[1],cols[2],DoubleArray(343){cols[it+3].toDouble()})
    }.toList()
}

private val bands=listOf("RED","GREEN","BLUE")
internal class ResponseWeights(private val data:List<ResponseCurve>,private val setting:(String)->String){
    private fun selected(type:String,band:String?=null,optional:Boolean=false):DoubleArray{
        val key=if(type=="MONO_FILTER")band!! else type
        val name=setting("xp$key")
        if(optional&&name.isBlank())return DoubleArray(343){1.0}
        return requireNotNull(data.firstOrNull{it.type==type&&it.name==name&&(band==null||band in it.channel)}){"SPCC · $key ?"} .values
    }
    private val white=selected("WB_REF")
    private val filter=selected("OSC_FILTER",optional=true)
    private val lpf=selected("OSC_LPF",optional=true)
    private val mono=setting("xpMono")=="1"
    private val weights=bands.map{band->
        val sensor=if(mono)selected("MONO_SENSOR")else selected("OSC_SENSOR",band)
        val glass=if(mono)selected("MONO_FILTER",band)else filter
        val a=DoubleArray(343){i->(336+2*i)*sensor[i]*glass[i]*(if(mono)1.0 else lpf[i])*(if(i==0||i==342).5 else 1.0)}
        val norm=a.indices.sumOf{a[it]*white[it]}
        require(norm>0&&norm.isFinite()){"SPCC · $band"}
        DoubleArray(343){a[it]/norm}
    }
    fun rgb(flux:DoubleArray)=DoubleArray(3){k->weights[k].indices.sumOf{i->weights[k][i]*flux[i]}}
}

private fun ByteBuffer.u8()=get().toInt() and 255
private fun ByteBuffer.half():Double{
    val bits=short.toInt() and 65535
    val exp=bits shr 10 and 31
    if(exp==31)return Double.NaN
    val frac=bits and 1023
    val v=if(exp==0)Math.scalb(frac.toDouble(),-24)else Math.scalb((1024+frac).toDouble(),exp-25)
    return if(bits<32768)v else -v
}

private fun DataInputStream.xpCount():Int{
    val bytes=ByteArray(128);readFully(bytes)
    val meta=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    meta.position(49)
    val level=meta.u8()
    require(level in 0..10&&meta.u8()==2){"Gaia XP · Siril .dat"}
    val split=meta.u8()!=0
    val chunk=meta.u8()
    require(!split||chunk<=level)
    val n=if(split)1 shl (2*(level-chunk)) else 12 shl (2*level)
    var skip=(n-1)*4
    while(skip>0){val m=skipBytes(skip);require(m>0);skip-=m}
    return Integer.reverseBytes(readInt()).also{require(it in 0..300000000)}
}

// Read the packed 701-byte Siril Gaia XP records without loading an entire chunk.
internal class XpField(private val center:Target,private val radius:Double,private val weights:ResponseWeights){
    private val rows=ArrayList<Double>()
    private val colors=ArrayList<DoubleArray>()
    private val seen=HashSet<Long>()
    fun read(input:InputStream,tick:()->Unit){
        val stream=DataInputStream(input.buffered(262144))
        val buf=ByteBuffer.allocate(701).order(ByteOrder.LITTLE_ENDIAN)
        val scale=360.0/Int.MAX_VALUE
        val limit=cos(radius*rad)
        val cd=cos(center.dec*rad);val sd=sin(center.dec*rad)
        val flux=DoubleArray(343)
        repeat(stream.xpCount()){i->
            if(i%4096==0)tick()
            stream.readFully(buf.array());buf.rewind()
            val x=buf.int;val y=buf.int
            val ra=x*scale;val dec=y*scale
            if(abs(dec-center.dec)>radius||dec !in -90.0..90.0||ra !in 0.0..360.0)return@repeat
            if(sd*sin(dec*rad)+cd*cos(dec*rad)*cos((ra-center.ra)*rad)<limit)return@repeat
            buf.position(14)
            val factor=10.0.pow(-buf.u8())
            for(j in flux.indices)flux[j]=buf.half()*factor
            val rgb=weights.rgb(flux)
            if(rgb.any{!it.isFinite()||it<=0}||!seen.add((x.toLong() shl 32) xor (y.toLong() and 0xffffffffL)))return@repeat
            require(colors.size<50000){"XP · > 50000"}
            rows+=ra;rows+=dec;rows+=0.0;rows+=0.0;colors+=rgb
        }
    }
    fun result():SpectralStars{
        require(colors.size>=5){"XP · ★ "+colors.size+" < 5"}
        return SpectralStars(rows.toDoubleArray(),colors)
    }
}

internal fun DeepProject.xpStars(center:Target,radius:Double,tick:()->Unit):SpectralStars{
    val data=responseGrid(rig.app.assets.open("spcc.bin"))
    val field=XpField(center,radius,ResponseWeights(data){rig.cfg[it]})
    for(uri in rig.cfg["xpFiles"].lines().filter{it.isNotBlank()}){
        requireNotNull(rig.app.contentResolver.openInputStream(Uri.parse(uri))).use{field.read(it,tick)}
    }
    return field.result()
}

@Composable internal fun DeepProject.LibraryPanel(){
    val full=Modifier.fillMaxWidth()
    val cfg=rig.cfg
    var open by remember{mutableStateOf(cfg["spectral"]=="1"&&cfg["xpUse"]=="1")}
    Key(tr("Siril 光谱库 · Gaia XP","Siril library · Gaia XP"),full,open){open=!open}
    if(!open)return
    val data by produceState(emptyList<ResponseCurve>()){
        value=withContext(Dispatchers.IO){responseGrid(rig.app.assets.open("spcc.bin"))}
    }
    val scope=rememberCoroutineScope()
    var key by remember{mutableStateOf("")}
    var search by remember{mutableStateOf("")}
    var msg by remember{mutableStateOf("")}
    val resolver=rig.app.contentResolver
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        if(uris.isNotEmpty())scope.launch{
            msg=runCatching{
                require(uris.size<=48)
                val n=withContext(Dispatchers.IO){uris.distinct().sumOf{uri->
                    val count=requireNotNull(resolver.openInputStream(uri)).use{DataInputStream(it.buffered()).xpCount()}
                    resolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    count.toLong()
                }}
                cfg["xpFiles"]=uris.distinct().joinToString("\n");"✓ ★ $n"
            }.getOrElse{"! "+it.message}
        }
    }
    val mono=cfg["xpMono"]=="1"
    Line{
        Key("OSC",Modifier.weight(1f),!mono){cfg["xpMono"]="0"}
        Key("Mono",Modifier.weight(1f),mono){cfg["xpMono"]="1"}
    }
    val fields=if(mono)listOf("MONO_SENSOR")+bands+"WB_REF" else listOf("OSC_SENSOR","OSC_FILTER","OSC_LPF","WB_REF")
    for(field in fields){
        val name=cfg["xp$field"]
        val optional=field in listOf("OSC_FILTER","OSC_LPF")
        val title=when(field){
            "OSC_SENSOR","MONO_SENSOR"->tr("相机","Camera")
            "WB_REF"->tr("白参考","White reference")
            "OSC_FILTER"->tr("滤镜","Filter")
            else->field
        }
        Key(title+" · "+name.ifEmpty{if(optional)"—" else "?"},full,key==field){key=if(key==field)"" else field;search=""}
        if(key==field){
            val choices=data.filter{if(field in bands)it.type=="MONO_FILTER"&&field in it.channel else it.type==field}
                .map{it.name}.distinct().sorted().filter{it.contains(search,true)}
            OutlinedTextField(search,{search=it},full,singleLine=true,label={androidx.compose.material3.Text(tr("搜索","Search"))})
            LazyColumn(full.heightIn(max=200.dp)){
                if(optional)item{Key("—",full){cfg["xp$field"]="";key=""}}
                items(choices){option->Key(option,full,option==name){cfg["xp$field"]=option;key=""}}
            }
        }
    }
    val count=cfg["xpFiles"].lines().count{it.isNotBlank()}
    Label(tr("选择覆盖目标的本地 Siril Gaia XP 分块。每次运行读取所选文件，需盲解索引。","Select local Siril Gaia XP chunks for this field. Reads selected files at run time. Requires plate-solving indexes."),dim,lines=5)
    Key("siril_cat…_xpsamp_*.dat × $count",full){pick.launch(arrayOf("*/*"))}
    Key(tr("启用光谱库","Use library"),full,cfg["xpUse"]=="1"&&cfg["spectral"]=="1",count>0&&data.isNotEmpty()){
        msg=runCatching{
            ResponseWeights(data){cfg[it]}
            cfg["xpUse"]="1";cfg["spectral"]="1";"✓ SPCC"
        }.getOrElse{"! "+it.message}
    }
    if(msg.isNotEmpty())Label(msg,lines=3)
    Label("Siril SPCC · 304efb29 · GPLv3 · 336–1020 nm",dim,lines=2)
}
