package sky.stratum

import android.content.Context
import java.io.File
import kotlinx.coroutines.*

internal suspend fun advancedChecks(r:Rig,context:Context,report:(String)->Unit){
    check(!r.online)
    r.cfg["lang"]="zh";r.cfg["night"]="0"
    val proj=r.deep
    suspend fun waitDone(){
        val begin=System.currentTimeMillis()
        withTimeout(180000){while(proj.running)delay(100)}
        report(proj.status+" · "+proj.linearInfo+"  "+(System.currentTimeMillis()-begin)+" ms")
        check(!proj.status.startsWith("!")&&!r.busy)
    }
    fun File.photo()=Photo(name,lastModified(),length())
    val frames=(1..4).map {i->
        val f=File(r.dir,"M31-23-$i.fits")
        context.assets.open("field.fits").use {input->f.outputStream().use {input.copyTo(it)}}
        f.photo()
    }
    r.refresh()
    proj.begin(frames,channels=true);waitDone()
    check(proj.mono.size==4)
    val config=LinearSettings(names=proj.mono.map {it.id},gains=listOf(1.1,1.0,.9))
    proj.settings(config)
    proj.runLinear(true);waitDone()
    check(proj.current!!.color&&proj.current!!.w==640&&proj.output==null)
    proj.runLinear(false);waitDone()
    val original=requireNotNull(proj.output)
    check(proj.current!!.color)
    proj.settings(config.copy(tool=3,formula="R;min(G,(R+B)/2);B"))
    proj.runLinear(false);waitDone()
    val updated=requireNotNull(proj.output)
    check(updated!=original&&original.isFile)
    repeat(5){
        proj.open(File(proj.root,proj.id))
        withTimeout(10000){while(proj.running)delay(1)}
        check(!r.busy&&proj.status=="已恢复工程")
        check(proj.output==updated&&proj.linear.tool==3&&proj.versions.size==2)
    }
    report("5 immediate reopens OK")
    proj.undoLinear();waitDone();check(proj.output==original)
    proj.settings(config.copy(tool=2,steps=4))
    proj.runLinear(false);waitDone()
    check(proj.output!=original)
    for(palette in 1..2){
        proj.settings(config.copy(palette=palette))
        proj.runLinear(false);waitDone()
        check(proj.current!!.color)
    }
    val live=r.reduction.rgb
    live.reset()
    repeat(5){k->
        live.offer(proj.current!!,20.0,false)
        withTimeout(30000){while(live.shown?.count!=k+1)delay(50)}
    }
    live.paused=true;live.offer(proj.current!!,20.0,false)
    live.paused=false;live.offer(proj.current!!,20.0,true)
    check(live.skipped==2&&live.shown!!.count==5)
    live.save()
    withTimeout(10000){while(live.saving)delay(100)}
    check(Frame.load(File(r.dir,live.message)).color)
    report("LIVE RGB · "+live.message+" · 5 accepted, 2 skipped")
    proj.settings(config.copy(zoom=2.0,fraction=.87))
    proj.integrate();waitDone()
    check(proj.output!=null&&proj.versions.isEmpty()&&proj.report.contains("Drizzle"))
    report(proj.report)
    val real=r.files.filter {it.name.startsWith("Light00")&&it.name.endsWith(".fits")}
    if(real.size>=5&&4107 in r.indexes.ready){
        proj.begin(real.take(5).map {it.photo()});waitDone()
        proj.integrate();waitDone()
        check(proj.current!!.color)
        val originalRgb=requireNotNull(proj.output)
        r.cfg["spectral"]="0"
        proj.settings(LinearSettings(tool=1))
        proj.runLinear(false);waitDone()
        val calibrated=requireNotNull(proj.output)
        check(calibrated!=originalRgb && calibrated.isFile && proj.current!!.color)
        val pcc=requireNotNull(Regex("""★\s+(\d+)\s+RGB\s+([\d.]+) / ([\d.]+) / ([\d.]+)""").find(proj.linearInfo)){proj.linearInfo}
        check(proj.linearInfo.startsWith("PCC") && pcc.groupValues[1].toInt()>=5)
        check((2..4).all { pcc.groupValues[it].toDouble() in .1..10.0 })
    }
    report("PSS "+android.os.Debug.getPss()+" KiB")
    report("ADVANCED OK")
}
