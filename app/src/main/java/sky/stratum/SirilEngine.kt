package sky.stratum

import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.provider.OpenableColumns
import android.system.Os
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import java.io.*
import java.nio.file.Files
import java.util.zip.*

internal enum class SirilSource { SINGLE, PROJECT, TREE, RGB, FILES }
internal fun File.sirilChild(name:String):File{
    require(name.isNotBlank()&&name!="."&&name!=".."&&'/' !in name&&'\\' !in name&&'\u0000' !in name){"Name · $name"}
    return File(this,name)
}

private fun File.makeDir():File=apply { check(isDirectory||mkdirs()){path} }
private fun File.logTail():String{
    if(!isFile)return ""
    return RandomAccessFile(this,"r").use{f->
        val data=ByteArray(f.length().coerceAtMost(6144).toInt())
        f.seek(f.length()-data.size);f.readFully(data)
        data.decodeToString().replace(Regex("\u001B\\[[0-9;]*m"),"").trim()
    }
}

internal class SirilEngine(private val project:DeepProject){
    private val rig=project.rig
    private val app=rig.app
    private val resolver=app.contentResolver
    private val history=File(app.noBackupFilesDir,"siril-runs")
    val commands by lazy {ssfCommands(app.assets.open("siril/commands.tsv").bufferedReader().use {it.readLines()})}
    var visible by mutableStateOf(false)
    // Optional compatibility with a user's own 0.32.12 assets. Never persist or export it.
    private var legacy by mutableStateOf<ByteArray?>(null)
    val usingLegacy get() = legacy != null
    fun clearLegacy(){ legacy=null }
    fun selectLegacy(input:InputStream){
        val bytes=input.readNBytesCompat(2524728)
        require(bytes.size==2524727 && java.security.MessageDigest.getInstance("SHA-256")
            .digest(bytes).joinToString(""){"%02x".format(it)} ==
            "1f4bff41f43e610a8cfc3133707255eddc992d15029b2ddabecee1aaae79bb31"){
            "STRATUM 0.32.12 · assets/siril/data.zip"
        }
        legacy=bytes
    }
    var script by mutableStateOf(defaultSsf)
    var mode by mutableStateOf(SirilSource.SINGLE)
    var tree by mutableStateOf<Uri?>(null)
    var xp by mutableStateOf(false)
    var gallery by mutableStateOf(listOf<Photo>())
    var log by mutableStateOf("")
    var message by mutableStateOf("")
    var run by mutableStateOf<File?>(null)
    var outputs by mutableStateOf(listOf<File>())
    var runs by mutableStateOf(listOf<File>())
    var selected by mutableStateOf<File?>(null)
    var exporting by mutableStateOf(false)
    fun open(files:List<Photo> = emptyList()){
        gallery=files
        if(files.isNotEmpty())mode=if(files.size==1)SirilSource.SINGLE else SirilSource.FILES
        else if(mode==SirilSource.FILES)mode=SirilSource.SINGLE
        visible=true
    }
    fun refresh(){
        runs=history.listFiles().orEmpty().filter{it.isDirectory&&File(it,"run.ssf").isFile}.sortedByDescending {it.name}
        if(run==null&&runs.isNotEmpty())show(runs.first())
    }
    fun show(dir:File){
        require(dir.parentFile==history&&dir.isDirectory)
        val listing=dir.walkTopDown().onEnter{!Files.isSymbolicLink(it.toPath())}
            .filter{!Files.isSymbolicLink(it.toPath())&&it.isFile}.sortedWith(compareBy<File>(
                {it.extension.lowercase() !in setOf("fit","fits","fts")},
                {it.parentFile?.name!="results"&&it.parentFile!=File(dir,"output")},
                {it.relativeTo(dir).path.length},{it.path})).toList()
        outputs=listing;selected=listing.firstOrNull();run=dir
        log=File(dir,"run.log").logTail()
        message=File(dir,"status.txt").takeIf{it.isFile}?.readText().orEmpty()
    }
    fun remove(dir:File){
        require(dir.parentFile==history&&dir==run)
        check(dir.deleteRecursively())
        outputs=emptyList();selected=null;run=null;log="";message=""
        refresh()
    }
    fun singleName()=gallery.singleOrNull()?.name?:project.output?.name?:project.item?.photo?.name.orEmpty()

    private fun environment(root:File):File{
        val native=File(app.applicationInfo.nativeLibraryDir)
        val links=File(root,"lib").makeDir()
        app.assets.open("siril/sonames").bufferedReader().useLines{lines->
            for(line in lines){
                val (apk,soname)=line.split(" ")
                val file=native.sirilChild(apk)
                check(file.isFile){"ARM64 · $apk"}
                Os.symlink(file.path,links.sirilChild(soname).path)
            }
        }
        // Keep the colour profiles independent of both current and personal legacy catalogues.
        val profiles=File(root,"icc").makeDir()
        val names=app.assets.list("siril/icc").orEmpty().filter{it.endsWith(".icc")}
        check(names.size==12){"Siril · incomplete ICC profiles"}
        for(name in names){
            app.assets.open("siril/icc/$name").use{src->
                profiles.sirilChild(name).outputStream().use{dst->src.copyTo(dst)}
            }
        }
        ZipInputStream(legacy?.inputStream() ?: app.assets.open("siril/data.zip").buffered()).use{zip->
            while(true){
                val entry=zip.nextEntry?:break
                val dst=File(root,entry.name)
                check(dst.canonicalPath.startsWith(root.canonicalPath+"/"))
                dst.parentFile!!.makeDir()
                if(!entry.isDirectory)dst.outputStream().use{zip.copyTo(it)}
            }
        }
        return native
    }

    private inner class Stage(val work:File,val job:Job){
        val inputs=mutableMapOf<File,Pair<Long,Long>>()
        private val buffer=ByteArray(256*1024)
        private fun copy(target:File,read:()->InputStream){
            job.ensureActive()
            check(inputs.size<50000&&target.createNewFile()){"Duplicate / 50000 · "+target.name}
            project.status="Siril · "+(inputs.size+1)+" · "+target.name
            var size=0L
            read().use{src->target.outputStream().use{dst->
                while(true){
                    job.ensureActive()
                    if(size%(8*1024*1024)==0L)check(work.usableSpace>64L*1024*1024){"Storage < 64 MiB"}
                    val n=src.read(buffer)
                    if(n<0)break
                    dst.write(buffer,0,n);size+=n
                }
            }}
            // Give inputs a distinct mtime so same-size, in-place edits are collected too.
            target.setLastModified(946684800000L)
            inputs[target]=size to target.lastModified()
        }
        fun photo(p:Photo,dst:File)=copy(dst){
            if(p.uri!=null)requireNotNull(resolver.openInputStream(p.uri)) else rig.dir.sirilChild(p.name).inputStream()
        }
        fun single(){
            val p=gallery.singleOrNull()
            val dst=File(work,"input.fit")
            if(p!=null){
                require(p.name.substringAfterLast('.').lowercase() in setOf("fit","fits","fts")){"FITS · "+p.name}
                photo(p,dst)
            }else copy(dst){
                (project.output?:File(project.path(requireNotNull(project.item){"input.fit ?"}))).inputStream()
            }
        }
        fun folder(uri:Uri,dst:File=work,id:String=Docs.getTreeDocumentId(uri),depth:Int=0){
            job.ensureActive()
            check(depth<=24){"Folder depth > 24"}
            val columns=arrayOf(Docs.Document.COLUMN_DOCUMENT_ID,Docs.Document.COLUMN_DISPLAY_NAME,Docs.Document.COLUMN_MIME_TYPE)
            val children=Docs.buildChildDocumentsUriUsingTree(uri,id)
            requireNotNull(resolver.query(children,columns,null,null,null)).use{c->
                while(c.moveToNext()){
                    val key=c.getString(0)
                    val target=dst.sirilChild(c.getString(1))
                    if(c.getString(2)==Docs.Document.MIME_TYPE_DIR){
                        check(target.mkdir()){target.name}
                        folder(uri,target,key,depth+1)
                    }else copy(target){requireNotNull(resolver.openInputStream(Docs.buildDocumentUriUsingTree(uri,key)))}
                }
            }
        }
        fun stage(){
            when(mode){
                SirilSource.SINGLE->single()
                SirilSource.PROJECT->{
                    val names=listOf("lights","darks","biases","flats","darkflats")
                    val group=project.chosen.filter{it.kind==0}
                    require(group.isNotEmpty()){"lights ?"}
                    for(shot in group+project.all.filter{it.selected&&it.kind in 1..4}){
                        val dir=File(work,names[shot.kind]).makeDir()
                        photo(shot.photo,dir.sirilChild(shot.photo.name))
                    }
                }
                SirilSource.RGB->{
                    val rgb=project.rgbInputs()
                    require(rgb.size==3){"B, G, R · ×3"}
                    rgb.forEachIndexed{i,shot->copy(File(work,"color_"+(i+1)+".fit")){File(project.path(shot)).inputStream()}}
                }
                SirilSource.TREE->folder(requireNotNull(tree){"Folder ?"})
                SirilSource.FILES->{
                    require(gallery.isNotEmpty()){"Files ?"}
                    for(p in gallery)photo(p,work.sirilChild(p.name))
                }
            }
            for(d in listOf("process","masters","results","catalogues"))File(work,d).makeDir()
            if(xp)for(s in rig.cfg["xpFiles"].lines().filter{it.isNotBlank()}){
                val uri=Uri.parse(s)
                val name=requireNotNull(resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null))
                    .use{check(it.moveToFirst());it.getString(0)}
                copy(File(work,"catalogues").sirilChild(name)){requireNotNull(resolver.openInputStream(uri))}
            }
        }
        fun collect(dest:File){
            work.walkTopDown().onEnter{!Files.isSymbolicLink(it.toPath())}.forEach{file->
                if(Files.isSymbolicLink(file.toPath())||!file.isFile)return@forEach
                if(inputs[file]==(file.length() to file.lastModified()))return@forEach
                val to=File(dest,file.relativeTo(work).path)
                to.parentFile!!.makeDir()
                check(file.renameTo(to)){file.name}
            }
        }
    }

    suspend fun execute(){
        val content=script.removePrefix("\uFEFF").replace("\r\n","\n").replace('\r','\n').trimEnd()+"\n"
        message="";log="";outputs=emptyList();selected=null;run=null
        checkSsf(content,commands)
        val root=File(app.noBackupFilesDir,"siril-staging")
        if(root.exists())check(root.deleteRecursively())
        val work=File(root,"work").makeDir()
        val stage=Stage(work,currentCoroutineContext().job)
        val dir=File(history,System.currentTimeMillis().toString()).makeDir()
        val source=File(dir,"run.ssf")
        source.writeText(content)
        val transcript=File(dir,"run.log")
        var status="! Siril"
        try{
            val native=environment(root)
            stage.stage()
            project.status="Siril 1.4.5 · SSF"
            val builder=ProcessBuilder(File(native,"libskyld.so").path,"--library-path",File(root,"lib").path,
                File(native,"libskyengine.so").path,"-d",work.path,"-s",source.path)
                .directory(work).redirectErrorStream(true).redirectOutput(transcript)
            builder.environment().apply{
                clear();put("HOME",File(root,"home").makeDir().path);put("LANG","C")
                put("PATH","/system/bin");put("TMPDIR",File(root,"tmp").makeDir().path)
                put("APPDIR",root.path);put("XDG_DATA_HOME",File(root,"data").path)
                put("STRATUM_CATALOGUES",File(work,"catalogues").path)
                put("STRATUM_ICC_DIR",File(root,"icc").path)
                put("GLIBC_TUNABLES","glibc.pthread.rseq=0")
                put("OPENBLAS_NUM_THREADS","2");put("OMP_NUM_THREADS","2")
            }
            val child=builder.start()
            try{
                while(child.isAlive){
                    delay(250);log=transcript.logTail()
                    check(root.usableSpace>48L*1024*1024){"Storage < 48 MiB"}
                }
                currentCoroutineContext().ensureActive()
                check(child.exitValue()==0){"Siril · exit "+child.exitValue()}
            }finally{
                if(child.isAlive)child.destroyForcibly()
                child.waitFor()
            }
            stage.collect(File(dir,"output"))
            status="✓ Siril 1.4.5"
            project.status=status
        }catch(e:Exception){
            status=if(e is CancellationException)rig.tr("已停止","Stopped") else "! "+e.message
            throw e
        }finally{
            root.deleteRecursively()
            File(dir,"status.txt").writeText(status)
            show(dir);refresh()
        }
    }
    fun export(uri:Uri?,zip:Boolean=false){
        val dir=checkNotNull(run)
        val files=outputs
        val src=checkNotNull(selected)
        exporting=true
        rig.scope.launch {
            try{
                if(uri==null){
                    require(src.extension.lowercase() in setOf("fit","fits","fts"))
                    val dst=File(rig.dir,"Deep-Siril-"+System.currentTimeMillis()+".fits")
                    val part=File(rig.dir,dst.name+".part")
                    try{src.copyTo(part);check(part.renameTo(dst))}finally{part.delete()}
                    rig.refresh();message="✓ "+dst.name
                }else{
                    requireNotNull(resolver.openOutputStream(uri,"wt")).buffered().use{out->
                        if(zip)ZipOutputStream(out).use{z->
                            z.setLevel(1)
                            for(file in files){
                                z.putNextEntry(ZipEntry(file.relativeTo(dir).path))
                                file.inputStream().use{it.copyTo(z)}
                                z.closeEntry()
                            }
                        }else src.inputStream().use{it.copyTo(out)}
                    }
                    message=rig.tr("已导出","Exported")
                }
            }catch(e:Exception){message="! "+e.message}
            finally{exporting=false}
        }
    }
}
