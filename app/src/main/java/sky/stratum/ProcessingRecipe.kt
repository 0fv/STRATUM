package sky.stratum

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

internal data class StackParams(val method:Int=2,val lo:Double=3.0,val hi:Double=3.0)

internal data class ProcessingRecipe(
    val masterStacks:Map<Int,StackParams> = emptyMap(),
    val method:Int=2,val lo:Double=3.0,val hi:Double=3.0,
    val scale:Double=0.0,val drop:Double=1.0,val mosaic:Boolean=false,
    val masters:Set<Int> = emptySet(),val pcc:Boolean=false,val look:Int=0,val jpeg:Boolean=false,
    val notes:List<String> = emptyList(),
    val biasForFlat:Boolean=false,val biasForLight:Boolean=false,
    val darkForFlat:Boolean=false,val scriptedLights:Boolean=false,
    val channels:String="",val drizzleFlat:String=""
){
    val requiredMode get()=when {
        darkForFlat->FlatMode.DARK_FLAT
        biasForFlat->FlatMode.BIAS
        else->null
    }
    // A flat dependency must not implicitly become a light correction.
    val excluded get()=if(scriptedLights)setOf(1,3)-masters else emptySet()
    fun missing(plan:CalPlan):Set<Int>{
        val required=masters.toMutableSet()
        val expected=when {
            darkForFlat->4 to "DARKFLAT"
            biasForFlat->2 to "BIAS"
            else->null
        }
        if(expected!=null && plan.flat?.master?.correction==expected.second &&
            (expected.first!=2 || !biasForLight))required.remove(expected.first)
        val absent=required-plan.picks.keys
        return if(expected!=null && plan.flat!=null && plan.flatUse!=expected.second)absent+expected.first else absent
    }
}

// Translate the preprocessing subset to operations on the selected group.
// File names are only sequence labels. No script-supplied path is accessed.
internal fun parseProcessingScript(script:String):ProcessingRecipe {
    require(script.length in 1..65536)
    var recipe=ProcessingRecipe(scriptedLights=true)
    var calibrated=false
    var lightFlat=""
    val commands=script.lines().map{it.substringBefore('#').trim().lowercase().replace(Regex("""\s+""")," ")}.filter{it.isNotEmpty()}
    val extract=commands.indexOfFirst{it.startsWith("seqextract_")}
    if(extract>=0){
        val tail=commands.drop(extract)
        val dual=tail.first()=="seqextract_haoiii pp_light -resample=ha"
        require(dual || tail.first()=="seqextract_ha pp_light -upscale"){"SSF · seqextract"}
        val ops=tail.filterNot{it.startsWith("load ")||it.startsWith("save ")||it=="close"}
        require(ops.size==(if(dual)9 else 4) && ops[1]=="register ha_pp_light" && ops[2].startsWith("stack r_ha_pp_light ")){"SSF · Ha"}
        if(dual){
            require(ops[2].endsWith(" -out=results_00001") && ops[3]=="mirrorx_single results_00001" &&
                ops[4]=="register oiii_pp_light" && ops[5]==ops[2].replace("r_ha_","r_oiii_").replace("00001","00002") &&
                ops[6]=="mirrorx_single results_00002" && ops[7]=="register results -transf=shift -interp=none"){"SSF · Ha/OIII"}
            val a="\$r_results_00001\$";val b="\$r_results_00002\$"
            require(ops[8]=="pm $b*mad($a)/mad($b)-mad($a)/mad($b)*median($b)+median($a)"){"SSF · pm"}
        }else require(ops[3]=="mirrorx -bottomup"){"SSF · Ha"}
        val prefix=commands.take(extract)
        require(prefix.any{it.startsWith("calibrate light ")} && prefix.none{it.startsWith("register ")})
        val shared=parseProcessingScript((prefix+listOf("register pp_light",ops[2].replace("r_ha_","r_"))).joinToString("\n"))
        val channel=if(dual)"Ha + OIII" else "Ha"
        return shared.copy(channels=channel,notes=listOf("Bayer → $channel · FITS · "+if(dual)"MAD / median" else "×1")+shared.notes)
    }
    var registered=false
    var registeredName=""
    var stacked=false
    val masters=mutableSetOf<Int>()
    val notes=linkedSetOf<String>()
    for((line,raw) in script.lines().withIndex()){
        val text=raw.substringBefore('#').trim()
        if(text.isEmpty())continue
        val words=text.lowercase().split(Regex("""\s+"""))
        val args=words.drop(1)
        val name=args.firstOrNull().orEmpty()
        fun option(key:String)=args.firstOrNull {it.startsWith("-$key=")}?.substringAfter('=')
        fun unsupported():Nothing=error("SSF · "+(line+1)+" · "+text.take(80))
        when(words.first()){
            "requires"->{
                fun version(v:String):Int {
                    val fields=v.split('.')
                    if(fields.size !in 2..3)unsupported()
                    val parts=fields.map{it.toIntOrNull()?.takeIf{n->n in 0..999}?:unsupported()}
                    return parts[0]*1000000+parts[1]*1000+parts.getOrElse(2){0}
                }
                if(args.size !in 1..2 || version(name)>1004005 || args.size==2 && version(args[1])<=1004005)unsupported()
            }
            "cd","convert","load","save","close"->notes+="Android · FITS"
            "mirrorx"->if(name=="-bottomup")notes+="mirrorx" else unsupported()
            "calibrate"->{
                if(registered || name !in listOf("flat","light"))unsupported()
                if(name=="light"){if(calibrated)unsupported();calibrated=true}
                for(a in args.drop(1))when{
                    a.endsWith("=")->unsupported()
                    a.startsWith("-bias=")->{
                        if(name=="flat" && recipe.darkForFlat || name=="light" && 1 in masters)unsupported()
                        masters+=2
                        recipe=if(name=="flat")recipe.copy(biasForFlat=true) else recipe.copy(biasForLight=true)
                    }
                    a.startsWith("-dark=")->if(name=="flat"){
                        if(recipe.biasForFlat)unsupported()
                        recipe=recipe.copy(darkForFlat=true)
                        masters+=4
                    }else{
                        if(recipe.biasForLight)unsupported()
                        masters+=1
                    }
                    a.startsWith("-flat=")&&name=="light"->{if(lightFlat.isNotBlank())unsupported();lightFlat=a.substringAfter("=");masters+=3}
                    a in listOf("-cc=dark","-cfa","-equalize_cfa","-debayer")->notes+=a
                    else->unsupported()
                }
            }
            "register"->{
                if(name=="colors"){
                    val pipeline=commands.filterNot{it.startsWith("requires ")||it.startsWith("cd ")||it.startsWith("convert ")}
                    if(pipeline.size!=3||pipeline[0]!="register colors -2pass"||pipeline[1]!="seqapplyreg colors -framing=min"||
                        pipeline[2].substringBefore(" -out=")!="rgbcomp r_colors_00003 r_colors_00002 r_colors_00001"||
                        pipeline[2].substringAfter(" -out=","").contains(' '))unsupported()
                    return recipe.copy(channels="RGB",notes=listOf("RGB · 3 → R / 2 → G / 1 → B"))
                }
                if(registered||stacked||name !in listOf("light","pp_light"))unsupported()
                registered=true
                registeredName=name
                if(name=="light" && calibrated)unsupported()
                if(args.size>1 && "-drizzle" !in args)unsupported()
                if(args.drop(1).map{it.substringBefore('=')}.distinct().size!=args.size-1)unsupported()
                option("flat")?.let{
                    if(it.isBlank()||lightFlat.isNotBlank()&&it!=lightFlat)unsupported()
                    masters+=3
                    recipe=recipe.copy(drizzleFlat=it)
                    notes+="Drizzle · FLAT ×1 · $it"
                }
                for(a in args.drop(1))if(a !in setOf("-drizzle","-kernel=square") &&
                    !a.startsWith("-scale=")&&!a.startsWith("-pixfrac=")&&!a.startsWith("-flat="))unsupported()
                if("-drizzle" in args){
                    val scale=option("scale")?.toDouble()?:1.0
                    val drop=option("pixfrac")?.toDouble()?:1.0
                    require(scale in 1.0..2.0 && drop in .2..1.0){"Drizzle"}
                    recipe=recipe.copy(scale=scale,drop=drop,mosaic=true)
                }
            }
            "stack"->{
                if(stacked)unsupported()
                val kind=when(name){
                    "bias"->2
                    "dark"->1
                    "pp_flat"->3
                    "darkflat","dark_flat"->4
                    "r_light","r_pp_light"->if(registered && name=="r_"+registeredName)0 else unsupported()
                    else->unsupported()
                }
                if(kind!=0 && kind in recipe.masterStacks)unsupported()
                val subtype=args.getOrNull(2)?.takeIf{args[1] in setOf("rej","mean") && it.toDoubleOrNull()==null}
                val shift=if(subtype!=null)1 else 0
                val mode=when(subtype?:args.getOrNull(1)){
                    "rej","mean","w","winsorized"->2; "sig","s","sigma"->1; "mad","a"->5; "lin","l","linear"->7
                    "med","median"->if(shift==0)3 else unsupported()
                    else->unsupported()
                }
                val lo=if(mode==3)3.0 else args.getOrNull(2+shift)?.toDoubleOrNull()?:unsupported()
                val hi=if(mode==3)3.0 else args.getOrNull(3+shift)?.toDoubleOrNull()?:unsupported()
                if(lo !in 1.5..6.0||hi !in 1.5..6.0)unsupported()
                for(a in args.drop(if(mode==3)2 else 4+shift))when{
                    a.startsWith("-out=")||a=="-32b"->Unit
                    // Native masters normalize only flats, multiplicatively.
                    kind in setOf(1,2,4) && a=="-nonorm"->Unit
                    kind==3 && a=="-norm=mul"->Unit
                    kind==0 && a in listOf("-output_norm","-norm=addscale","-rgb_equal")->notes+=a
                    else->unsupported()
                }
                if(kind!=0){
                    recipe=recipe.copy(masterStacks=recipe.masterStacks+(kind to StackParams(mode,lo,hi)))
                    notes+="$name · ${StackMethod.from(mode).name} $lo / $hi "+if(kind==3)"-norm=mul" else "-nonorm"
                    continue
                }
                recipe=recipe.copy(method=mode,lo=lo,hi=hi)
                stacked=true
            }
            "pcc"->{if(!stacked||args.isNotEmpty())unsupported();recipe=recipe.copy(pcc=true)}
            else->unsupported()
        }
    }
    require(stacked){"SSF · register + stack"}
    require(recipe.requiredMode==null || 3 in masters){"SSF · calibrate light -flat=…"}
    return recipe.copy(masters=masters,notes=notes.toList())
}

@Composable internal fun DeepProject.AutomaticProcessing(){
    val full=Modifier.fillMaxWidth()
    var show by remember { mutableStateOf(false) }
    var templates by remember{mutableStateOf(false)}
    var template by remember(id){mutableStateOf("")}
    var options by remember(id) { mutableStateOf(ProcessingRecipe()) }
    var issue by remember { mutableStateOf("") }
    val scope=rememberCoroutineScope()
    var originalSsf by remember(id){mutableStateOf("")}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)scope.launch {
            originalSsf="";template=""
            runCatching {withContext(Dispatchers.IO){
                val bytes=requireNotNull(rig.app.contentResolver.openInputStream(uri)).use {it.readNBytesCompat(65537)}
                require(bytes.size<=65536)
                originalSsf=bytes.decodeToString().removePrefix("\uFEFF")
                parseProcessingScript(originalSsf)
            }}.onSuccess { options=it;template="SSF";issue="" }.onFailure {issue="! "+it.message}
        }
    }
    var review by remember{mutableStateOf(false)}
    if(review)Review31({review=false},options)
    if(item?.kind!=0)return
    Key(tr("一键出片 · 当前组","Auto process · current group"),full,true,chosen.isNotEmpty()){show=true}
    if(show)rig.Sheet(tr("自动处理","Auto process"),{show=false}){
        Label(tr("保留当前选片。匹配主帧、校准、配准、叠加，再做背景提取与拉伸。保存新的线性 FITS 和可编辑工程。","Uses the current selection. Matches masters, calibrates, registers, stacks and develops a new linear FITS and editable project."),lines=6)
        Label((ref?.target?:"")+" · "+chosen.size+" × "+(ref?.seconds?:0.0).f(1)+" s · "+StackMethod.from(options.method).label+" "+options.lo+" / "+options.hi,accent,lines=3)
        val base=ref
        if(options.channels=="RGB")Label(tr("跨组读取 3 张已选单色亮场，按文件名顺序为 B、G、R，裁剪到共同画幅。","Three selected mono lights across groups. Filename order B, G, R. Crops to overlap.")+" "+rgbInputs().take(3).joinToString{it.photo.name},accent,lines=6)
        if(options.channels.startsWith("Ha"))Label(tr("仅限 Bayer。逐帧提取，共用配准网格。","Bayer only. Extracted per frame on one registration grid."),accent,lines=3)
        if(base!=null&&options.channels!="RGB")rig.Match31(plan31(base,script=options))
        if(options.channels!="RGB")Line {for((i,name) in listOf(tr("自然","Natural"),tr("星云","Nebula"),tr("星系","Galaxy")).withIndex())
            Key(name,Modifier.weight(1f),options.look==i){options=options.copy(look=i)}
        }
        if(options.channels.isBlank())Key(tr("光度校色 · 需盲解索引和 RGB","Photometric color · requires index and RGB"),full,options.pcc){options=options.copy(pcc=!options.pcc)}
        Key(tr("同时保存 JPEG 到相册","Also export JPEG to Pictures"),full,options.jpeg){options=options.copy(jpeg=!options.jpeg)}
        Key(tr("内置 Siril 脚本","Bundled Siril scripts")+" · "+template.ifBlank{"1.4.5"},full,templates){templates=!templates}
        if(templates)for(name in listOf("Mono_Preprocessing","OSC_Preprocessing","OSC_Preprocessing_BayerDrizzle","OSC_Extract_Ha","OSC_Extract_HaOIII","RGB_Composition")){
            Key(name.replace('_',' '),full,template==name){
                runCatching{rig.app.assets.open("ssf/$name.ssf").bufferedReader().use{parseProcessingScript(it.readText())}}
                    .onSuccess{options=it;template=name;templates=false;issue="";originalSsf=""}
                    .onFailure{issue="! "+it.message}
            }
        }
        Line {
            Key(tr("读取 Siril 预处理 .ssf","Read Siril .ssf"),Modifier.weight(1f)){picker.launch(arrayOf("*/*"))}
            Key(tr("重置","Reset")){options=ProcessingRecipe();issue="";template="";templates=false;originalSsf=""}
        }
        if(options.notes.isNotEmpty())Label(tr("映射到本组与本机算法。忽略脚本路径、输出命名及翻转，以下选项由本机流程替代。","Maps to this group. Paths, output names and flips ignored. Local processing replaces these options.")+" "+options.notes.joinToString()+" · Drizzle ×"+options.scale,console.warning,lines=8)
        if(issue.isNotBlank())Label(issue,console.warning,lines=4)
        Key(tr("用 Siril 原引擎编辑和运行 SSF","Open native Siril SSF editor"),full){
            if(originalSsf.isNotBlank())siril.script=originalSsf
            else if(template.isNotBlank()&&template!="SSF")siril.script=rig.app.assets.open("ssf/$template.ssf").bufferedReader().use{it.readText()}
            if(template.isNotBlank()||originalSsf.isNotBlank())siril.mode=if(template.startsWith("RGB"))SirilSource.RGB else SirilSource.PROJECT
            show=false;siril.open()
        }
        Key(tr("开始处理","Process"),full,true,issue.isBlank()&&chosen.isNotEmpty()){
            if(options.channels=="RGB"){
                if(rgbInputs().size!=3)issue=tr("请在工程中仅选中 3 张单色亮场","Select exactly three mono lights in the project")
                else {show=false;automatic(options)}
            }else{show=false;review=true}
        }
    }
}
