package sky.stratum

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.*
import java.io.*

@Composable internal fun DeepProject.CatalogPanel(){
    val full=Modifier.fillMaxWidth()
    val scope=rememberCoroutineScope()
    var message by remember {mutableStateOf("")}
    var busy by remember {mutableStateOf(false)}
    val store=rig.indexes.dir
    val spectra=File(store,"response.csv")
    val catalog=File(store,"gaia-apass.csv")
    val use=rig.cfg["spectral"]=="1"
    fun importFile(target:File,uri:android.net.Uri?){
        if(uri==null)return
        scope.launch {
            busy=true
            try {
                val count=withContext(Dispatchers.IO){
                    val temp=File.createTempFile("catalog",".part",store)
                    try{
                        requireNotNull(rig.app.contentResolver.openInputStream(uri)).use {src->
                            temp.outputStream().buffered().use {out->
                                val buffer=ByteArray(65536);var total=0
                                while(true){
                                    ensureActive()
                                    val r=src.read(buffer);if(r<0)break
                                    total+=r;require(total<=32*1024*1024){"32 MiB"}
                                    out.write(buffer,0,r)
                                }
                            }
                        }
                        val n=if(target==spectra)readSpectra(temp).colors.size else validateCatalog(temp)
                        ensureActive()
                        check(temp.renameTo(target))
                        n
                    }finally{temp.delete()}
                }
                if(target==spectra)rig.cfg["xpUse"]="0"
                rig.cfg["spectral"]=if(target==spectra)"1" else "0"
                message="✓ "+target.name+" · ★ "+count
            }catch(e:Exception){message="! "+e.message}finally{busy=false}
        }
    }
    val pcc=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){importFile(catalog,it)}
    val spcc=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){importFile(spectra,it)}
    Line {
        Key("PCC",Modifier.weight(1f),!use,!busy){rig.cfg["spectral"]="0"}
        Key("SPCC CSV",Modifier.weight(1f),use&&rig.cfg["xpUse"]!="1",!busy&&spectra.isFile){rig.cfg["xpUse"]="0";rig.cfg["spectral"]="1"}
    }
    LibraryPanel()
    if(!use){
        Section(tr("星表光度校色 · 经验增益预设","PCC · APPROXIMATE GAIN PRESETS"))
        val cur=rig.cfg["spccProfile"].toIntOrNull()?.coerceIn(spccProfiles.indices)?:0
        spccProfiles.forEachIndexed {idx,p->Key(tr(p.zh,p.en),full,idx==cur){rig.cfg["spccProfile"]=idx.toString()}}
        Label("CSV · ra_deg,dec_deg,bp_rp / bv",lines=2)
        Key(tr("导入本地 Gaia / APASS 星表","Import Gaia / APASS CSV"),full,catalog.isFile,!busy){pcc.launch(arrayOf("*/*"))}
    }
    Label(tr("光谱校色使用本地 CSV。前六行依次为 nm、R、G、B、filter、white，每行标签后跟各波长的值。后续每行填赤经度、赤纬度和各波长能量通量。至少匹配 5 颗星。","SPCC CSV rows start with nm, R, G, B, filter, white followed by samples. Each star row has RA and Dec in degrees, then energy fluxes. Requires 5 matches."),lines=9)
    Key(tr("导入光谱与响应曲线","Import spectra and response"),full,spectra.isFile,!busy){spcc.launch(arrayOf("*/*"))}
    if(message.isNotEmpty())Label(message,lines=4)
}
