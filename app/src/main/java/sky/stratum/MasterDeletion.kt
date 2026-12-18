package sky.stratum

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class MasterImpact(
    val fits:File, val bytes:Long, val modified:Long, val metadataTime:Long,
    val projects:Set<String>, val dependents:Set<String>
)

// Project JSON can contain thousands of star lists on a single line.
private fun File.mentionsVersion(name:String):Boolean=bufferedReader().use { input ->
    val buffer=CharArray(16384)
    var tail=""
    while(true){
        val n=input.read(buffer)
        if(n<0) break
        val part=tail+String(buffer,0,n)
        if(name in part)return@use true
        tail=part.takeLast(name.length-1)
    }
    false
}

internal fun inspectMaster(root:File, fits:File):MasterImpact {
    val library=File(root,"masters")
    val meta=File(library,fits.nameWithoutExtension+".json")
    require(fits.parentFile==library && fits.extension=="fits" && fits.nameWithoutExtension.isNotBlank())
    require(!Files.isSymbolicLink(library.toPath()))
    require(meta.isFile&&!Files.isSymbolicLink(meta.toPath()))
    require(!Files.isSymbolicLink(fits.toPath())&&(!fits.exists()||fits.isFile))
    fun children(dir:File)=dir.listFiles()?:throw IOException(dir.name)
    val linked=children(library).filter { f ->
        f!=meta && f.extension=="json" && File(library,f.nameWithoutExtension+".fits").isFile &&
            f.mentionsVersion(fits.name)
    }.map { it.nameWithoutExtension }.toSet()
    val projects=children(root).filter { dir->
        dir!=library && dir.isDirectory && children(dir).any { f->
            (f.name=="calibration.json"||f.name.endsWith(".cal.json")||f.name=="project.json") &&
                f.mentionsVersion(fits.name)
        }
    }.map{it.name}.toSet()
    return MasterImpact(fits,fits.length(),fits.lastModified(),meta.lastModified(),projects,linked)
}

// Never follow paths in a project, input list or dependency record.
internal fun removeMasterVersion(root:File,approved:MasterImpact):Boolean {
    val fits=approved.fits
    check(inspectMaster(root,fits)==approved){"Master changed"}
    if(fits.exists()&&!fits.delete())throw IOException(fits.name)
    return File(fits.parentFile,fits.nameWithoutExtension+".json").delete()
}

@Composable internal fun Rig.DeleteMasterButton(file:File, kind:Int, onDeleted:()->Unit={}){
    var show by remember(file){mutableStateOf(false)}
    val free=!busy&&!guiding
    Key(tr("删除","Delete"),enabled=free){show=true}
    if(!show)return
    val result by produceState<Result<MasterImpact>?>(null,file){
        value=withContext(Dispatchers.IO){runCatching{inspectMaster(deep.root,file)}}
    }
    val impact=result?.getOrNull()
    val referenced=impact!=null&&(impact.projects.isNotEmpty()||impact.dependents.isNotEmpty())
    var understood by remember(file){mutableStateOf(false)}
    Sheet(tr("删除主帧版本？","Delete master version?"),{show=false}){
        Label(type31(kind)+" · "+file.name,white,15,bold=true,lines=3)
        if(impact==null){
            Label(if(result==null)tr("正在检查引用…","Checking references…")
                else tr("无法核对文件，请刷新主帧列表后重试。","Cannot verify files. Refresh the list and retry."),console.warning,lines=3)
        }else{
            if(impact.modified==0L)Label(tr("文件缺失，仅清理制作记录","File missing. Remove build record only."),console.warning)
            else Label(localStamp(impact.modified)+"  ·  "+(impact.bytes/1048576.0).f(2)+" MB",dim)
            Label(tr("永久删除此版本的 FITS 和制作记录。保留原片、其他主帧、工程和成片。此操作无法撤销。",
                "Permanently remove this FITS master and its build record. Originals, other masters, projects and results are kept. This cannot be undone."),lines=6)
            if(referenced){
                Label(tr("引用工程","Projects")+" × "+impact.projects.size+"   ·   "+tr("关联主帧","Dependent masters")+" × "+impact.dependents.size,console.warning,lines=3)
                Label(tr("已有成片不变。重新处理时需重建或更换该主帧。只想停止匹配可改用「停用」。",
                    "Existing results are unchanged. Reprocessing will require rebuilding or replacing this master. Disable it to stop matching instead."),lines=6)
                Key(tr("已了解引用影响","I understand the impact"),hot=understood){understood=!understood}
            }
        }
        Line{
            Key(tr("取消","Cancel"),Modifier.weight(1f)){show=false}
            Key(tr("永久删除","Delete permanently"),Modifier.weight(1f),enabled=free&&impact!=null&&(!referenced||understood),danger=true){
                if(impact!=null&&!busy&&!guiding){
                    show=false
                    run("MASTER"){
                        try {
                            check(!guiding&&deep.masterFiles.any{it.second==file})
                            val clean=deep.deleteVersion(impact)
                            cfg.batch(emptyMap(),setOf("skipMaster."+file.name))
                            deep.preferences31=deep.preferences31.filterValues{it!=file.name}
                            onDeleted()
                            log(if(clean)tr("已删除主帧","Master deleted")+" · "+file.name.take(10)
                                else tr("已删除主帧，制作记录清理失败","Master removed, metadata cleanup failed"))
                        } catch(e:Exception){
                            log(tr("! 删除失败，请刷新并重新确认","! Delete failed. Refresh and review again")+" · "+file.name.take(10))
                        }
                    }
                }
            }
        }
    }
}

