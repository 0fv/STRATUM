package sky.stratum

import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.provider.OpenableColumns
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import java.io.*
import java.time.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray

internal data class Details(val target:String,val kind:String,val filter:String,val date:String,val seconds:String,val coords:String,val night:String){
    fun group(i:Int)=when(i){1->night;2->target;3->filter;4->kind;else->""}.ifEmpty{"—"}
}
internal fun fitsHeader(input:InputStream):Map<String,String>{
    val stream=DataInputStream(input.buffered())
    val result=mutableMapOf<String,String>()
    val bytes=ByteArray(80)
    for(i in 0 until 1440){
        if(runCatching {stream.readFully(bytes)}.isFailure)break
        val card=String(bytes,Charsets.US_ASCII)
        val key=card.take(8).trim()
        if(i==0&&key!="SIMPLE"||key=="END")break
        if(card[8]!='=')continue
        val value=card.drop(10).trimStart()
        result[key]=if(value.startsWith("'"))value.drop(1).substringBefore("'").trim() else value.substringBefore('/').trim()
    }
    return result
}
internal fun Rig.details(p:Photo,local:File?=null):Details {
    val m=if(File(p.name).isRaw())emptyMap() else runCatching {
        (if(local!=null)local.inputStream() else if(p.uri==null)File(dir,p.name).inputStream() else requireNotNull(app.contentResolver.openInputStream(p.uri))).use(::fitsHeader)
    }.getOrDefault(emptyMap())
    val hint=app.getSharedPreferences("deepFrames",0).getString(p.name,null)?.let {runCatching {JSONArray(it)}.getOrNull()}
    val date=m["DATE-OBS"].orEmpty()
    val time=runCatching {Instant.parse(if(date.endsWith("Z"))date else date+"Z").toEpochMilli()}.getOrDefault(p.time)
    val night=Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDateTime().minusHours(12).toLocalDate().toString()
    val coords=if(m.containsKey("OBJCTRA")&&m.containsKey("OBJCTDEC"))"FITS α "+m["OBJCTRA"]+" δ "+m["OBJCTDEC"]
        else if(m.containsKey("RA")&&m.containsKey("DEC"))"FITS RA "+m["RA"]+"° DEC "+m["DEC"]+"°" else ""
    return Details(m["OBJECT"]?.takeIf {it.isNotBlank()}?:hint?.optString(0)?.takeIf {it.isNotBlank()}?:p.name.replaceFirst(Regex("^I-[0-9a-f]{8}_"),"").substringBefore('.').substringBefore('_'),
        (hint?.optString(1)?:m["IMAGETYP"]?:m["FRAME"]?:File(p.name).extension).uppercase().removeSuffix(" FRAME"),
        m["FILTER"]?:hint?.optString(3).orEmpty(),if(date.isNotBlank())date else tr("文件时间 ","Modified ")+localStamp(time),
        (m["EXPTIME"]?:hint?.optString(2))?.toDoubleOrNull()?.let {it.f(3)+"s"}.orEmpty(),coords,night)
}
internal fun Rig.importFrames(uris:List<Uri>,folder:Uri?=null){
    run("IMPORT"){
        val resolver=app.contentResolver
        val list=if(folder!=null)photos.list(folder) else uris.distinct().mapNotNull {uri->
            resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE),null,null,null)?.use {cur->
                if(cur.moveToFirst())Photo(cur.getString(0)?:"",0L,cur.getLong(1),uri).takeIf {photoName(it.name)} else null
            }
        }
        require(list.isNotEmpty()){tr("未找到支持的 FITS / RAW 文件","No supported FITS / RAW files")}
        var ok=0
        try{
            for(p in list){
                currentCoroutineContext().ensureActive()
                log(tr("导入","Import")+" "+(ok+1)+"/"+list.size+" · "+p.name)
                val tmp=File.createTempFile(".incoming",".part",dir)
                try {
                    val src=requireNotNull(p.uri)
                    check(dir.usableSpace-134217728L>p.bytes.coerceAtLeast(0)){"Storage"}
                    val size=requireNotNull(resolver.openInputStream(src)).use {source->tmp.outputStream().use {out->
                        val buf=ByteArray(131072)
                        var n=0L
                        while(true){
                            currentCoroutineContext().ensureActive()
                            val len=source.read(buf)
                            if(len<0)break
                            out.write(buf,0,len);n+=len
                        }; n
                    }}
                    check(size>0&&(p.bytes<=0||size==p.bytes))
                    val dst=File(dir,"I-"+java.util.UUID.randomUUID().toString().take(8)+"_"+p.name)
                    if(p.time>0)tmp.setLastModified(p.time)
                    java.nio.file.Files.move(tmp.toPath(),dst.toPath())
                    ok++
                }finally{tmp.delete()}
            }
        }finally{refresh()}
        log(tr("导入成功","Imported")+" $ok · FITS / RAW")
    }
}

internal fun Rig.exportBatch(tree:Uri,items:List<Photo>){
    run("EXPORT"){
        var count=0
        for(p in items){
            currentCoroutineContext().ensureActive()
            val file=photos.open(p)
            try{
                val res=app.contentResolver
                val root=Docs.buildDocumentUriUsingTree(tree,Docs.getTreeDocumentId(tree))
                val uri=requireNotNull(Docs.createDocument(res,root,file.mime(),file.name))
                copyVerified(file,requireNotNull(res.openOutputStream(uri))){requireNotNull(res.openInputStream(uri))}
                count++;log(tr("已导出并校验","Verified")+" $count / "+items.size)
            }finally{if(p.uri!=null){file.delete();file.parentFile?.delete()}}
        }
    }
}
private val thumbnailMutex=Mutex()
private val thumbnailCache=android.util.LruCache<String,Bitmap>(64)
@Composable internal fun Rig.Imports31(){
    val free=!busy&&!guiding
    var confirm by remember {mutableStateOf<(() ->Unit)?>(null)}
    fun launch(action:()->Unit){if(cfg.yes("night"))confirm=action else action()}
    var ser by remember {mutableStateOf(false)}
    var scan by remember {mutableStateOf("200")}
    var best by remember {mutableStateOf("40")}
    val movie=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null&&!busy&&!guiding)run("SER"){
            val folder=java.nio.file.Files.createTempDirectory(dir.toPath(),".ser").toFile()
            val staged=mutableListOf<File>()
            val prefix="SER-"+System.currentTimeMillis()+"_"
            try{
                val job=currentCoroutineContext().job
                val frames=requireNotNull(app.contentResolver.openInputStream(uri)).buffered(131072).use {input->
                    SerSequence(input).extract(folder,scan.toInt(),best.toInt()){i,n->
                        job.ensureActive()
                        if(i==1||i%10==0)log("SER · $i / $n")
                    }
                }
                for(f in frames){
                    job.ensureActive()
                    val out=File(dir,prefix+f.name.substringAfter('_'))
                    java.nio.file.Files.move(f.toPath(),out.toPath())
                    staged+=out
                }
                log("SER · "+staged.size+" FITS · "+prefix)
            }catch(e:Throwable){staged.forEach {it.delete()};throw e}
            finally{folder.deleteRecursively();refresh()}
        }
    }
    if(ser)Sheet(tr("行星视频导入","Planetary video"),{ser=false}){
        Label(tr("逐帧比较亮度梯度，保留较清晰的帧并另存 FITS。支持单色、常见 Bayer、RGB 和 BGR。每帧最多 32 MiB。时间戳不导入。叠加时选月面行星配准。","Ranks by image gradient and saves selected frames as FITS. Mono, Bayer, RGB, BGR up to 32 MiB per frame. Timestamps omitted. Choose Surface registration."),lines=7)
        OutlinedTextField(scan,{scan=it.filter(Char::isDigit).take(4)},label={Text(tr("从开头读取帧数","Read first N"))})
        OutlinedTextField(best,{best=it.filter(Char::isDigit).take(4)},label={Text(tr("保留帧数","Keep best N"))})
        Key(tr("选择 SER 文件","Open SER"),enabled=free&&(best.toIntOrNull()?:0) in 1..(scan.toIntOrNull()?:0)){ser=false;launch {movie.launch(arrayOf("*/*"))}}
    }
    val files=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){if(it.isNotEmpty()&&!busy&&!guiding)importFrames(it)}
    val folder=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){if(it!=null&&!busy&&!guiding)importFrames(emptyList(),it)}
    confirm?.let {act->AlertDialog(onDismissRequest={confirm=null},title={Text(tr("系统文件窗口可能亮屏","System picker may be bright"))},
        confirmButton={TextButton({confirm=null;act()}){Text(tr("继续","Continue"))}},dismissButton={TextButton({confirm=null}){Text(tr("取消","Cancel"))}})}
    Line {
        Key(tr("导入文件","Import files"),Modifier.weight(1f),true,free){launch {files.launch(arrayOf("*/*"))}}
        Key("SER",enabled=free){ser=true}
        Key(tr("导入目录","Import folder"),Modifier.weight(1f),enabled=free){launch {folder.launch(null)}}
    }
}

@Composable internal fun Rig.Thumb31(e:Entry31,m:Modifier){
    val night=cfg.yes("night")
    val key=e.id+if(night)"r" else "c"
    val free=!busy&&!guiding
    val bmp by produceState(thumbnailCache.get(key),key,free){
        value=thumbnailCache.get(key)
        if(value==null)value=withContext(Dispatchers.IO){
            thumbnailMutex.withLock{
                thumbnailCache.get(key)?.let{return@withLock it}
                val root=File(app.cacheDir,"wall31")
                val dst=File(root,"$key.jpg")
                val cached=android.graphics.BitmapFactory.decodeFile(dst.path)
                if(cached!=null){thumbnailCache.put(key,cached);return@withLock cached}
                if(!free||busy||guiding)return@withLock null
                ensureActive()
                val p=e.photo()
                runCatching{
                    val src=photos.open(p)
                    try{
                        val original=renderPreview(Frame.load(src),night,1f,true)
                        val f=320f/maxOf(original.width,original.height)
                        val thumb=Bitmap.createScaledBitmap(original,maxOf(1,(original.width*f).toInt()),maxOf(1,(original.height*f).toInt()),true)
                        thumbnailCache.put(key,thumb)
                        root.mkdirs()
                        runCatching{dst.outputStream().use{thumb.compress(Bitmap.CompressFormat.JPEG,86,it)}}
                        thumb
                    }finally{if(p.uri!=null){src.delete();src.parentFile?.delete()}}
                }.getOrNull()
            }
        }
    }
    Box(m.background(Ink),contentAlignment=Alignment.Center){
        bmp?.let{Image(it.asImageBitmap(),e.name,Modifier.fillMaxSize(),contentScale=androidx.compose.ui.layout.ContentScale.Fit)}
            ?:Label(e.name,dim,12,Modifier.padding(5.dp))
    }
}
