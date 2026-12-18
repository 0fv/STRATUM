package sky.stratum

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.*

internal data class SeqSelection(val rows:List<Shot>,val reference:String,val name:String)
// Siril cvPrepareH uses a top-down source→reference matrix. CFITSIO tiles are
// bottom-up and our sampler needs reference→source. F is self-inverse.
private fun product(a:List<Double>,b:List<Double>)=List(9){i->(0..2).sumOf{k->a[3*(i/3)+k]*b[3*k+i%3]}}
internal fun seqMatrix(h:List<Double>,height:Int,ref:List<Double>?=null):List<Double>{
    require(h.size==9&&h.all{it.isFinite()}&&height>0)
    fun sub(a:Int,b:Int,c:Int,d:Int)=h[a]*h[b]-h[c]*h[d]
    val inverse=listOf(sub(4,8,5,7),sub(2,7,1,8),sub(1,5,2,4),
        sub(5,6,3,8),sub(0,8,2,6),sub(2,3,0,5),
        sub(3,7,4,6),sub(1,6,0,7),sub(0,4,1,3))
    require(kotlin.math.abs((0..2).sumOf{h[it]*inverse[3*it]})>1e-12){"SEQ · singular H"}
    val f=listOf(1.0,0.0,0.0,0.0,-1.0,height-1.0,0.0,0.0,1.0)
    val m=product(product(f,if(ref==null)inverse else product(inverse,ref)),f)
    return m.map{(it/m[8]).also{v->require(v.isFinite()){"SEQ · H"}}}
}
private val numbered=Regex("""^(.+?)([0-9]+)\.(?:fits?|fts)$""",RegexOption.IGNORE_CASE)
private fun Shot.parts()=requireNotNull(numbered.matchEntire(photo.name.replaceFirst(Regex("^I-[a-f0-9]{8}_"),""))){"FITS · "+photo.name}.groupValues

internal fun selectionText(group:List<Shot>,ref:String):Pair<String,String>{
    require(group.isNotEmpty())
    val rows=group.map {it to it.parts()}.sortedBy {it.second[2].toInt()}
    val prefix=rows.first().second[1]
    val digits=rows.first().second[2].length
    require(prefix.none {it in "'/\\\n\r"} && digits in 1..9 && rows.all {it.second[1]==prefix && it.second[2].length==digits} && rows.distinctBy {it.second[2]}.size==rows.size){"FITS · prefix + 00001"}
    val start=rows.first().second[2].toInt()
    val count=group.count {it.selected}
    val index=rows.indexOfFirst {it.first.id==ref&&it.first.selected}
    return prefix to buildString {
        appendLine("# Siril sequence · STRATUM")
        appendLine("S '$prefix' $start "+rows.size+" $count $digits $index 6 0 0 0")
        appendLine("L "+group.first().meta[2])
        for((s,parts)in rows)appendLine("I "+parts[2].toInt()+" "+if(s.selected)"1" else "0")
        if(index>=0 && rows.filter{it.first.selected}.all{it.first.fit!=null&&it.first.fitRef==ref}){
            for((shot,_) in rows){
                val fit=shot.fit?.takeIf{shot.fitRef==ref}
                val h=if(fit!=null)seqMatrix(fit.matrix()+1.0,shot.meta[1].toInt()) else List(9){0.0}
                appendLine("R0 0 0 0 0 0 "+(fit?.hits?:0)+" H "+h.joinToString(" "))
            }
        }
    }
}

internal fun selectionFile(text:String,group:List<Shot>):SeqSelection{
    val lines=text.lines().map {it.trim()}.filter {it.isNotEmpty()&&!it.startsWith('#')}
    require(lines.none {it.startsWith("T")}){"SEQ · FITS"}
    val s=lines.single {it.startsWith("S ")}
    val name=s.substringAfter("'").substringBefore("'")
    val options=s.substringAfterLast("'").trim().split(Regex("""\s+""")).map(String::toInt)
    require(options.size>=6&&options[5] in 1..6&&options.drop(6).all {it==0}){"SEQ · v6 FITS"}
    val width=options[3].also {require(it in 0..9)}
    val list=lines.filter {it.startsWith("I ")}
    require(list.size==options[1]&&list.size==group.size&&options[4] in -1 until list.size){"SEQ · "+list.size+" / "+group.size}
    val byName=group.associateBy {s->s.parts().let {it[1]+it[2]}}
    val rows=list.map {line->
        val fields=line.split(Regex("""\s+"""))
        require(fields.size==3&&fields[2] in listOf("0","1"))
        val key=name+fields[1].toInt().toString().padStart(width,'0')
        requireNotNull(byName[key]){"SEQ · $key"}.copy(selected=fields[2]=="1",fit=null,failure="",fitRef="")
    }
    require(rows.distinctBy {it.id}.size==list.size&&rows.count {it.selected}==options[2])
    val reference=rows.getOrNull(options[4])?.takeIf{it.selected}?.id.orEmpty()
    val matrices=lines.filter{it.startsWith("R") && it.contains(" H ")}.groupBy{it.substringBefore(' ')}
    if(matrices.isEmpty()||reference.isEmpty())return SeqSelection(rows,reference,name)
    require(lines.none{it.startsWith("D")}){"SEQ · distortion map"}
    val layer=listOf("R1","R0","R*","R2").firstNotNullOfOrNull{matrices[it]}?:error("SEQ · layer")
    require(layer.size==rows.size){"SEQ · H × "+layer.size}
    val values=layer.map{it.substringAfter(" H ").trim().split(Regex("""\s+""")).map(String::toDouble)}
    val hRef=values[options[4]]
    val fits=rows.mapIndexed{i,shot->
        if(!shot.selected)return@mapIndexed shot
        val h=seqMatrix(values[i],shot.meta[1].toInt(),hRef)
        val w=shot.meta[0].toDouble();val height=shot.meta[1].toDouble()
        for(x in listOf(0.0,w))for(y in listOf(0.0,height)){
            val d=h[6]*x+h[7]*y+1
            require(d>1e-5 && kotlin.math.abs((h[0]*x+h[1]*y+h[2])/d)<1e6 && kotlin.math.abs((h[3]*x+h[4]*y+h[5])/d)<1e6){"SEQ · H bounds"}
        }
        val fit=Fit(Registration(h[0],h[3],h[2],h[5]),0.0,0,h.take(8).toDoubleArray())
        shot.copy(fit=fit,fitRef=reference)
    }
    return SeqSelection(fits,reference,name)
}

@Composable internal fun DeepProject.SequenceTools(){
    val scope=rememberCoroutineScope()
    var status by remember(id,active){mutableStateOf("")}
    var output by remember {mutableStateOf("")}
    val resolver=rig.app.contentResolver
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null&&!running)scope.launch{
            val original=group
            runCatching{
                val seq=withContext(Dispatchers.IO){
                    val bytes=requireNotNull(resolver.openInputStream(uri)).use {it.readNBytesCompat(8388609)}
                    require(bytes.size<8388609){"SEQ · 8 MiB"}
                    selectionFile(bytes.decodeToString(),original)
                }
                check(!running&&original==group)
                alignment=0;reference=seq.reference;update(seq.rows)
                status="✓ "+seq.name+" · "+chosen.size+" · H × "+chosen.count{it.fit!=null}
            }.onFailure{status="! "+it.message}
        }
    }
    val writer=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->
        if(uri!=null&&output.isNotEmpty())scope.launch{
            runCatching {withContext(Dispatchers.IO){
                requireNotNull(resolver.openOutputStream(uri,"wt")).bufferedWriter().use {it.write(output)}
            }}.onSuccess{status="✓ .seq"}.onFailure{status="! "+it.message}
        }
    }
    Line{
        Key(tr("读取 .seq","Open .seq"),Modifier.weight(1f),enabled=!running){picker.launch(arrayOf("*/*"))}
        Key(tr("导出 .seq","Save .seq"),Modifier.weight(1f),enabled=!running){runCatching{
            val (prefix,data)=selectionText(group,reference)
            output=data;writer.launch(prefix+".seq")
        }.onFailure{status="! "+it.message}}
    }
    Label(tr("当前组需同前缀编号 FITS。交换选片、参考帧与有效 H 矩阵。更换参考帧后重新配准。","Numbered FITS. Selection, reference and valid H matrices. Changing reference triggers registration."),dim,lines=4)
    if(status.isNotBlank())Label(status,lines=4)
}
