package sky.stratum

import android.os.*
import android.view.*
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import java.io.*
import java.net.*
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.*
import kotlinx.coroutines.*

private fun File.hash9():String {
    val md=MessageDigest.getInstance("SHA-256")
    inputStream().use { stream ->
        val b=ByteArray(65536)
        while(true){val n=stream.read(b);if(n<0)break;md.update(b,0,n)}
    }
    return md.digest().joinToString(""){"%02x".format(it)}
}
private fun ms(start:Long,end:Long=System.nanoTime())=if(end>start)(end-start)/1000000 else -1
private fun gaps(values:List<Long>)=values.zipWithNext{a,b->b-a}.joinToString(",")

suspend fun skyBench(r:Rig,a:MainActivity,args:List<String>,report:(String)->Unit)=withContext(Dispatchers.IO){
    val mode=args[1].substringBefore("@")
    val local=mode in listOf("B","C")
    val phd=mode in listOf("D","E","R")
    val solve=mode in listOf("C","E","S")
    val wire=SharedWire(args[2].toInt())
    val guide=GuideReplay(wire,args[3].toLong(),args[1].substringAfter("@","640").toInt())
    if(local) report("INTERNAL ${guide.width}x${guide.height} fits=${guide.fitsSize}")
    val root=r.dir.parentFile!!
    val files=args.drop(5).map { name ->
        require(name.matches(Regex("[a-zA-Z0-9_\\-]+[.][a-zA-Z0-9]+")))
        File(root,name).also {check(it.isFile)}
    }
    val cases=List(args[4].toInt()){files}.flatten()
    val hashes=files.associateWith{it.hash9()}
    val start=AtomicLong()
    val times=CopyOnWriteArrayList<Long>()
    val arrivals=CopyOnWriteArrayList<Long>()
    val frames=CopyOnWriteArrayList<Int>()
    val ui=CopyOnWriteArrayList<Long>()
    val listener=Window.OnFrameMetricsAvailableListener { _,metrics,_ ->
        ui.add(metrics.getMetric(FrameMetrics.TOTAL_DURATION)/1000000)
    }
    withContext(Dispatchers.Main){
        a.setContent{r.Viewer(Modifier.fillMaxSize().safeDrawingPadding(),false){}}
        a.window.addOnFrameMetricsAvailableListener(listener,Handler(Looper.getMainLooper()))
    }
    val server=ServerSocket(0,8,InetAddress.getByName("127.0.0.1"))
    server.soTimeout=180000
    val ctrl=java.util.concurrent.atomic.AtomicReference<Socket>()
    val exposure=kotlinx.coroutines.channels.Channel<Unit>(1)
    val driver=launch {
        server.accept().use { socket ->
            ctrl.set(socket)
            val reader=socket.getInputStream().bufferedReader()
            check(reader.readLine().contains("getProperties"))
            val out=socket.getOutputStream()
            fun emit(s:String)=synchronized(out){out.write((s+"\n").toByteArray())}
            launch { while(isActive){delay(5000);emit("<setNumberVector device='Fuji' name='PING' state='Ok'><oneNumber name='PING'>1</oneNumber></setNumberVector>")} }
            val router=launch {
                try{guide.route(reader)}catch(e:SocketException){if(isActive)throw e}
            }
            val guideJob=if(local)launch{guide.serve(server,::emit)} else null
            if(guideJob!=null) launch { guide.awaitFinish(); guideJob.cancelAndJoin() }
            emit("<defNumberVector device='Mount' name='EQUATORIAL_EOD_COORD' state='Ok' perm='rw'><defNumber name='RA'>1</defNumber><defNumber name='DEC'>45</defNumber></defNumberVector>")
            emit("<defNumberVector device='Fuji' name='CCD_EXPOSURE' state='Ok' perm='rw'><defNumber name='CCD_EXPOSURE_VALUE'>0</defNumber></defNumberVector>")
            emit("<defSwitchVector device='Fuji' name='CCD_TRANSFER_FORMAT' state='Ok' perm='rw' rule='OneOfMany'><defSwitch name='FORMAT_FITS'>On</defSwitch><defSwitch name='FORMAT_NATIVE'>Off</defSwitch></defSwitchVector>")
            while(isActive){
                val line=guide.main.receive()
                if("CCD_EXPOSURE" in line) exposure.send(Unit) else if("CCD_TRANSFER_FORMAT" in line) {
                    emit(line.replace("newSwitchVector","setSwitchVector").replace(" device="," state='Ok' device="))
                }
            }
        }
    }
    val queue=kotlinx.coroutines.channels.Channel<File>(1)
    val imageDriver=launch {
        for(file in queue){
            server.accept().use { s ->
                val read=s.getInputStream().bufferedReader()
                check("Fuji" in read.readLine() && "enableBLOB" in read.readLine())
                val out=s.getOutputStream()
                out.write("<defBLOBVector device='Fuji' name='CCD1' state='Ok' perm='ro'><defBLOB name='CCD1'/></defBLOBVector>".toByteArray())
                exposure.receive()
                delay(500)
                start.set(System.nanoTime())
                val control=ctrl.get().getOutputStream()
                synchronized(control){control.write("<setNumberVector device='Fuji' name='CCD_EXPOSURE' state='Ok'><oneNumber name='CCD_EXPOSURE_VALUE'>0</oneNumber></setNumberVector>\n".toByteArray())}
                out.write("<setBLOBVector device='Fuji' name='CCD1' state='Ok'><oneBLOB name='CCD1' format='.${file.extension}' size='${file.length()}'>".toByteArray())
                val b=ByteArray(49152)
                val encoder=Base64.getEncoder()
                file.inputStream().buffered().use { src ->
                    while(true){
                        val n=src.read(b)
                        if(n<0)break
                        wire.write(out,encoder.encode(if(n==b.size)b else b.copyOf(n)))
                    }
                }
                out.write("</oneBLOB></setBLOBVector>".toByteArray())
            }
        }
    }
    try {
        r.cfg["host"]="127.0.0.1";r.cfg["port"]=server.localPort.toString()
        r.cfg["cam"]="Fuji";r.cfg["guide"]="Guide";r.cfg["mount"]="Mount"
        r.cfg["guideExp"]=(guide.guideMs/1000.0).toString();r.cfg["pulse"]="500"
        r.cfg["engine"]=if(phd)"PHD2" else "INTERNAL"
        r.cfg["phdHost"]="10.0.2.2";r.cfg["phdPort"]="4418"
        r.cfg["night"]="0";r.cfg["quick"]="1"
        r.connect()
        withTimeout(10000){while(r.get("Fuji","CCD_TRANSFER_FORMAT")==null)delay(50)}
        if(phd){
            r.phd.connect(true)
            check(r.phd.profile.startsWith("Stratum-Sim · Simulator/On Camera"))
            r.phd.sample={i,t,at->frames.add(i);times.add((t*1000).roundToLong());arrivals.add(at/1000000)}
        }
        if(local||phd){r.engine.begin();report("GUIDING $mode ${r.phd.profile}")}
        if(mode=="R"){
            r.phd.starImage()
            check(r.phd.star!=null)
            r.phd.pause(true)
            delay(1000)
            check(!r.phd.ready)
            r.phd.pause(false)
            r.phd.settle()
            report("PHD2 pause resume OK")
            r.phd.dither()
            report("PHD2 dither OK")
            val last=frames.last()
            r.phd.simulateLinkLoss()
            withTimeout(3000){while(r.phd.connected)delay(10)}
            check(!r.phd.ready)
            r.phd.settle()
            check(frames.last()>last)
            report("PHD2 reconnected $last to ${frames.last()}")
        }
        var prior:Frame?=null
        suspend fun checkSky(f:Frame,tag:String){
            val before=System.nanoTime()
            try{
                val w=r.blindSolve(f,false)
                val m=w.plate!!
                val pa=atan2(-m.b,-m.d)*180/PI
                report("WCS $tag ${f.source?.name} ${ms(before)} ${w.center.ra} ${w.center.dec} ${hypot(m.a,m.c)*3600/f.bin} $pa ${r.lastShard}")
            }catch(e:CancellationException){throw e}
            catch(e:Exception){report("MISS $tag ${ms(before)} ${e.message}")}
        }
        for((idx,file) in cases.withIndex()){
            val label="$mode-${wire.mbps}-${guide.guideMs}-$idx-${file.name}"
            val first=max(0,(if(local)guide.exposures.size else times.size)-1)
            val cpu=Process.getElapsedCpuTime()
            val before=System.nanoTime()
            val pulses=guide.pulses
            ui.clear()
            r.cfg["captureFormat"]=if(file.isRaw())"RAW" else "FITS"
            queue.send(file)
            val current=async{r.shoot(.5)!!}
            if(solve && prior!=null){
                delay(250)
                checkSky(prior,"overlap-$label")
                report("OVERLAP $label ${current.isActive}")
            }
            val f=current.await()
            withTimeout(8000){while(r.rawDrawNs<start.get())delay(10)}
            val quick=ms(start.get(),r.firstDrawNs)
            val raw=ms(start.get(),r.rawDrawNs)
            val hash=r.selected!!.hash9()==hashes[file]
            report("PHOTO $label quick=$quick raw=$raw hash=$hash stars=${f.stars.size} ${r.lastTransfer}")
            check(hash)
            if(solve)checkSky(f,label)
            val ts=if(local)guide.exposures.drop(first).map{it/1000000} else times.drop(first)
            val rms=sqrt(r.drift.map{it.len*it.len}.average())
            report("GUIDE $label elapsed=${ms(before)} cpu=${Process.getElapsedCpuTime()-cpu} pssKiB=${Debug.getPss()} uiMax=${ui.maxOrNull()} over100=${ui.count{it>100}} rmsPx=$rms pulses=${guide.pulses-pulses} frames=${frames.drop(first).joinToString(",")} gaps=${gaps(ts)} received=${gaps(arrivals.drop(first))}")
            check(!(local||phd)||r.guiding)
            prior?.source?.delete()
            prior=f
        }
        prior?.source?.delete()
        if(local)guide.commandsDone()
        if(phd||local)r.engine.stop()
    }finally{
        queue.close()
        driver.cancel();imageDriver.cancel()
        ctrl.get()?.close();server.close()
        r.phd.detach();r.disconnect()
        withContext(NonCancellable+Dispatchers.Main){a.window.removeOnFrameMetricsAvailableListener(listener)}
    }
}
