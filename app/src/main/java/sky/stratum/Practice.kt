package sky.stratum

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Slider
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.File
import kotlin.math.*

@Composable internal fun Rig.SimulatorKey(){
    var open by remember {mutableStateOf(false)}
    val available=!online&&!trying&&!busy&&!guiding&&!phd.connected
    Key(tr("离线模拟 · M31","Practice · M31")+"  ›",Modifier.fillMaxWidth(),enabled=available){open=true}
    if(!available)Label(tr("请先结束任务和导星，并断开 INDI、PHD2","Stop tasks and guiding, then disconnect INDI and PHD2"),dim,13,lines=3)
    if(!open||!available)return
    var step by remember {mutableIntStateOf(0)}
    var position by remember {mutableFloatStateOf(35f)}
    var error by remember {mutableFloatStateOf(7f)}
    var count by remember {mutableIntStateOf(3)}
    var done by remember {mutableIntStateOf(0)}
    var playing by remember {mutableStateOf(false)}
    var files by remember {mutableStateOf(listOf<String>())}
    var warning by remember {mutableStateOf("")}
    val hfr=1+(position-60).pow(2)/100
    LaunchedEffect(playing){
        if(playing)try {
            warning=""
            while(done<count){
                delay(2000)
                val file=withContext(Dispatchers.IO){
                    check(dir.usableSpace>134217728)
                    val dst=File(dir,"SIM-M31-"+System.currentTimeMillis()+".fits")
                    val tmp=File.createTempFile("practice",".part",dir)
                    try{
                        app.assets.open("practice.fits").use {a->tmp.outputStream().use {a.copyTo(it)}}
                        check(tmp.renameTo(dst))
                        refresh();dst
                    }finally{tmp.delete()}
                }
                files=files+file.name;done++
            }
            step=5
        }catch(e:CancellationException){throw e}
        catch(e:Exception){warning=e.message?:"!"}
        finally{if(isActive)playing=false}
    }
    Sheet(tr("模拟练习 · 不连接设备","Practice · no hardware"),{open=false}){
        Label(tr("独立练习，模拟数值。每帧使用相同的 M31 测试片，带 SIM 前缀保存在本机图库。","Isolated mock data. Each frame is a copy of the same M31 fixture, saved locally as SIM."),dim,lines=4)
        Gauge(step/5f)
        when(step){
            0->Key(tr("连接模拟相机与赤道仪","Connect simulated rig"),Modifier.fillMaxWidth(),true){step++}
            1->{
                Label(tr("调整极轴，误差小于 1′","Align to within 1′")+"    "+abs(error).toDouble().f()+"′")
                Slider(error,{error=it},valueRange=-10f..10f)
                Key(tr("确认极轴","Confirm alignment"),enabled=abs(error)<1){step++}
            }
            2->{
                Label(tr("调焦，让 HFR 接近最低值","Find minimum HFR")+"   "+hfr.toDouble().f())
                Slider(position,{position=it},valueRange=0f..100f)
                Key(tr("确认焦点","Confirm focus"),enabled=hfr<1.25){step++}
            }
            3->Key(tr("指向 M31 并校准导星","Go to M31 and calibrate guider"),Modifier.fillMaxWidth(),true){step++}
            4->{
                Label("M31    2 s × $count     RMS 0.6 px    $done / $count")
                Plot(List(24){.6*sin(it*1.4)})
                Line {
                    Key("−",enabled=done==0&&!playing&&count>1){count--}
                    Key("+",enabled=done==0&&!playing&&count<10){count++}
                    Key(if(playing)tr("暂停","Pause") else tr("执行 / 继续","Start / Resume"),Modifier.weight(1f),true){playing=!playing}
                }
            }
            else->{
                Label(tr("拍摄结束，模拟停放完成","Parked after capture")+"  ·  "+done)
                Key(tr("打开模拟片进行后期","Process simulated frames"),Modifier.fillMaxWidth(),true){open=false;deep.begin(names=files)}
            }
        }
        if(warning.isNotEmpty())Label(warning,accent)
    }
}
