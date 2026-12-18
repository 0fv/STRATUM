package sky.stratum

import androidx.compose.runtime.Composable
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files

// STRATUM deep masters are planar FLOAT_IMG. Check just the header and storage
// extent, including FITS block padding. Never allocate the full image here.
internal fun masterProblem(file:File,source:Entry31,count:Int):String? {
    if(!file.isFile)return "MISSING"
    if(Files.isSymbolicLink(file.toPath())||Files.isSymbolicLink(file.parentFile!!.toPath()))return "READ"
    try {
        DataInputStream(file.inputStream().buffered()).use { input ->
            val fields=mutableMapOf<String,String>()
            val buf=ByteArray(80)
            for(i in 1..1440){
                input.readFully(buf)
                val card=String(buf,Charsets.US_ASCII)
                val key=card.take(8).trim()
                if(i==1&&key!="SIMPLE")return "HEADER"
                if(key!="END"){
                    if(card[8]=='=')fields[key]=card.substring(9).substringBefore('/').trim().trim('\'').trim()
                    continue
                }
                if(fields["SIMPLE"]!="T"||fields["BITPIX"]!="-32")return "HEADER"
                val w=fields["NAXIS1"]?.toIntOrNull()?:return "HEADER"
                val h=fields["NAXIS2"]?.toIntOrNull()?:return "HEADER"
                val c=when(fields["NAXIS"]){
                    "2"->1
                    "3"->fields["NAXIS3"]?.toIntOrNull()?:return "HEADER"
                    else->return "HEADER"
                }
                if(w !in 8..65536||h !in 8..65536||w.toLong()*h>268435456L||c !in listOf(1,3)||
                    "${w}×${h}×$c"!=source.shape)return "GEOMETRY"
                if(fields["IMAGETYP"]?.let{it!=deepTypes.getOrNull(source.kind)}==true ||
                    count>0&&fields["NCOMBINE"]?.let{it.toIntOrNull()!=count}==true)return "RECORD"
                fun padded(size:Long)=(size+2879)/2880*2880
                return if(file.length()<padded(80L*i)+padded(4L*w*h*c))"SHORT" else null
            }
        }
    } catch(_:java.io.EOFException){return "SHORT"}
      catch(_:IOException){return "READ"}
    return "HEADER"
}

@Composable internal fun Rig.MasterStatus(m:Master31,plan:CalPlan?){
    val k=m.source.kind
    val check=plan?.checks?.get(m.file)
    val disabled=cfg.yes("skipMaster."+m.file.name)
    val (status,color)=when {
        m.problem!=null->tr("文件异常","File error") to console.danger
        disabled->tr("已停用","Disabled") to dim
        plan==null->tr("文件正常 · 请选择亮场或计划","File OK · choose a light or plan") to dim
        k in plan.blocked->tr("本次已关闭","Excluded for this run") to dim
        check==null->tr("本次无需","Not needed") to dim
        check.errors.isNotEmpty()->tr("不匹配","Mismatch") to console.danger
        check.warnings.isNotEmpty()->tr("待确认","Review required") to console.warning
        else->tr("可用","Usable") to console.good
    }
    val details=when{
        m.problem!=null->listOf(m.problem)
        check==null->listOfNotNull(ageWarning(m.source,archive.life()))
        else->check.errors+check.warnings
    }
    val chosen=if(plan?.picks?.get(k)?.master?.file==m.file)tr(" · 本次推荐"," · Proposed")else ""
    Label(status+chosen,color,15,bold=true,lines=3)
    if(details.isNotEmpty())Label(details.distinct().joinToString(" · "){reason31(it)},color,lines=8)
}
