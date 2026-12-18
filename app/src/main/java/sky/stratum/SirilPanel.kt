package sky.stratum

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.*
import java.util.Date

@Composable internal fun DeepProject.SirilSheet(){
    val s=siril
    val scope=rememberCoroutineScope()
    val full=Modifier.fillMaxWidth()
    val selectTree=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->
        if(uri!=null){s.tree=uri;s.mode=SirilSource.TREE}
    }
    val selectScript=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)scope.launch{
            runCatching{withContext(Dispatchers.IO){
                val bytes=requireNotNull(rig.app.contentResolver.openInputStream(uri)).use{it.readNBytesCompat(1048577)}
                require(bytes.size<=1048576){"SSF > 1 MiB"}
                bytes.decodeToString(throwOnInvalidSequence=true).removePrefix("\uFEFF")
            }}.onSuccess{s.script=it;s.message=""}.onFailure{s.message="! "+it.message}
        }
    }
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        if(uri!=null&&s.selected!=null)s.export(uri)
    }
    val zip=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){uri->
        if(uri!=null&&s.selected!=null)s.export(uri,true)
    }
    var templates by remember{mutableStateOf(false)}
    var lookup by remember{mutableStateOf(false)}
    var query by remember{mutableStateOf("")}
    var search by remember{mutableStateOf("")}
    var page by remember{mutableIntStateOf(0)}
    var history by remember{mutableStateOf(false)}
    var deleting by remember(s.run){mutableStateOf(false)}
    var loading by remember{mutableStateOf(false)}
    fun update(action:()->Unit){
        loading=true
        scope.launch{
            try{withContext(Dispatchers.IO){action()}}
            catch(e:Exception){s.message="! "+e.message}
            finally{loading=false}
        }
    }
    val selectLegacy=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)update{
            requireNotNull(rig.app.contentResolver.openInputStream(uri)).use{s.selectLegacy(it)}
            s.message=""
        }
    }
    LaunchedEffect(s){if(!running)update{s.refresh()}}
    rig.Sheet("Siril 1.4.5 · SSF",{if(!running)s.visible=false}){
        if(!running&&!s.exporting&&!loading){
            Strip31{
                Key(tr("单帧","Frame"),hot=s.mode==SirilSource.SINGLE){s.mode=SirilSource.SINGLE}
                if(s.gallery.isNotEmpty())Key(tr("图库","Files")+" ×"+s.gallery.size,hot=s.mode==SirilSource.FILES){s.mode=SirilSource.FILES}
                Key(tr("工程","Project"),hot=s.mode==SirilSource.PROJECT){s.mode=SirilSource.PROJECT}
                Key("B G R",hot=s.mode==SirilSource.RGB){s.mode=SirilSource.RGB}
                Key(tr("手机目录","Folder"),hot=s.mode==SirilSource.TREE){selectTree.launch(null)}
            }
            Label(when(s.mode){
                SirilSource.SINGLE->"input.fit ← "+s.singleName().ifBlank{tr("请选一张 FITS","Select a FITS")}
                SirilSource.PROJECT->tr("本组已选亮场和工程内已选校准帧","Selected lights in this group and selected calibration frames")+" · lights ×"+chosen.count{it.kind==0}+
                    listOf("darks","biases","flats","darkflats").mapIndexed{i,name->" · $name ×"+all.count{it.selected&&it.kind==i+1}}.joinToString("")
                SirilSource.TREE->(s.tree?.lastPathSegment?:"?")+" · "+tr("复制整个目录，保留相对路径。星表放在 catalogues/ 下。","Copies the entire tree with relative paths. Put local star catalogues under catalogues/.")
                SirilSource.RGB->"B / G / R · "+rgbInputs().joinToString {it.photo.name}
                SirilSource.FILES->tr("保留原文件名","Keeps original names")+" · "+s.gallery.take(4).joinToString {it.name}
            },dim,lines=4)
            if(rig.cfg["xpFiles"].isNotBlank())Key(tr("附加已选 Gaia XP 分区","Include selected Gaia XP tiles"),full,s.xp){s.xp=!s.xp}
            Strip31{
                Key(tr("打开 .ssf","Open .ssf")){selectScript.launch(arrayOf("*/*"))}
                Key(tr("模板","Templates"),hot=templates){templates=!templates}
                Key("PixelMath"){s.script=defaultSsf;s.mode=SirilSource.SINGLE}
                Key(tr("命令","Commands")+" · "+s.commands.size,hot=lookup){lookup=!lookup}
            }
            if(s.usingLegacy){
                Key(tr("本次使用旧注释表 · 恢复内置表","Legacy annotations · Restore built-in tables"),full,true){s.clearLegacy()}
            }else if(lookup){
                Key(tr("打开自有旧注释表 · 0.32.12 data.zip","Open personal 0.32.12 data.zip"),full){
                    selectLegacy.launch(arrayOf("*/*"))
                }
            }
            if(templates)for(file in rig.app.assets.list("ssf").orEmpty().filter{it.endsWith(".ssf")}){
                Key(file.removeSuffix(".ssf").replace('_',' '),full){
                    s.script=rig.app.assets.open("ssf/$file").bufferedReader().use{it.readText()}
                    if(s.mode!=SirilSource.TREE)s.mode=if(file.startsWith("RGB"))SirilSource.RGB else SirilSource.PROJECT
                    templates=false
                }
            }
            if(lookup){
                OutlinedTextField(query,{query=it},full,singleLine=true,label={Text("pm / seqapplyreg / platesolve …")})
                val hits=s.commands.filterKeys{it.contains(query.trim(),true)}
                Label(tr("源码命令表，搜索后点击添加。部分命令需要本地数据。","Source registry. Search and tap to append. Some commands require local data.")+" · "+hits.size,dim,lines=3)
                for((name,usage)in hits.entries.sortedBy{!it.key.startsWith(query,true)}.take(6)){
                    Key(name+if(name in externalSsf)" · ×" else "",enabled=name !in externalSsf){
                        s.script=s.script.trimEnd()+"\n"+name+" ";lookup=false
                    }
                    SelectionContainer{Label(usage,dim,lines=12)}
                }
            }
            OutlinedTextField(s.script,{s.script=it},full,minLines=5,maxLines=10,
                textStyle=LocalTextStyle.current.copy(fontFamily=FontFamily.Monospace),label={Text("SSF · UTF-8")})
            Label(tr("仅运行可信脚本和素材。使用相对路径，离线在副本上运行。Python、StarNet、外部解算器和在线查询不可用。请预留副本及输出空间。","Trusted scripts and data only. Runs on local copies with relative paths. No Python, StarNet, external solvers or online queries. Allow space for copies and output."),console.warning,lines=6)
            Key(tr("本机运行","Run locally"),full,true,!rig.busy&&!rig.guiding&&s.script.isNotBlank()){
                runCatching{checkSsf(s.script,s.commands)}.onSuccess{
                    page=0;search="";history=false;deleting=false;runSiril()
                }.onFailure{s.message="! "+it.message}
            }
        }else{
            LinearProgressIndicator(full,color=accent)
            if(running){
                Label(status,accent,lines=3)
                Key(tr("停止","Stop"),full,danger=true){stop()}
            }
        }
        if(s.message.isNotBlank())Label(s.message,if(s.message.startsWith("!"))console.warning else accent,lines=4)
        if(s.log.isNotEmpty())SelectionContainer{Label(s.log.takeLast(1800).lines().takeLast(12).joinToString("\n"),dim,lines=24)}
        if(!running&&!loading&&!s.exporting&&s.runs.isNotEmpty()){
            Key(tr("历史结果","Run history")+" · "+s.runs.size,full,history){history=!history}
            if(history)Strip31{for(dir in s.runs)Key(java.text.DateFormat.getDateTimeInstance().format(Date(dir.name.toLong())),hot=dir==s.run){
                history=false;page=0;search="";update{s.show(dir)}
            }}
            val dir=s.run
            if(dir!=null){
                val selected=s.selected
                if(selected!=null){
                    Label(selected.relativeTo(dir).path+" · "+selected.length()+" B",accent,lines=3)
                    Strip31{
                        Key(tr("另存","Save as")){save.launch(selected.name)}
                        if(selected.extension.lowercase() in setOf("fit","fits","fts"))Key(tr("存入图库","To Files")){s.export(null)}
                        Key(tr("全部 ZIP","All ZIP")){zip.launch("Siril-"+dir.name+".zip")}
                        Key(tr("载入脚本","Reuse SSF")){s.script=dir.resolve("run.ssf").readText()}
                    }
                }
                val results=remember(dir,s.outputs,search){s.outputs.filter{it.relativeTo(dir).path.contains(search,true)}}
                if(s.outputs.size>8)OutlinedTextField(search,{search=it;page=0},full,singleLine=true,label={Text(tr("查找输出","Find outputs"))})
                for(f in results.drop(page*8).take(8))Key(f.relativeTo(dir).path,full,f==selected){s.selected=f}
                if(results.size>8)Line{
                    Key("‹",enabled=page>0){page--}
                    Label((page+1).toString()+" / "+((results.size+7)/8))
                    Key("›",enabled=(page+1)*8<results.size){page++}
                }
                Key(if(deleting)tr("确认删除本次全部结果","Confirm delete all results of this run") else tr("删除本次记录及文件","Delete run and files"),full,danger=deleting){
                    if(deleting){page=0;search="";update{s.remove(dir)}}else deleting=true
                }
            }
        }
    }
}
