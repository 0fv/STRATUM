package sky.stratum

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import java.io.File
import java.net.ServerSocket
import java.net.InetAddress
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.*

// Device-local INDI replay, only packaged in the instrumentation APK.
suspend fun rafReplay(r:Rig, a:MainActivity, report:(String)->Unit, load:LoadProbe?=null) = withContext(Dispatchers.IO) {
    val cases = listOf(
        "2783" to "95b33021160b239ceb1a09d46a1b29cb60cb7dd47581feb126b337c219091754",
        "2784" to "24abd27b4a200f3170ea1579672944b807d0eb35bf21422a3937bb644f27f2eb")
    withContext(Dispatchers.Main) {
        a.setContent {
            ConsoleTheme(r.cfg.yes("night")) {
                r.Viewer(androidx.compose.ui.Modifier.fillMaxSize().safeDrawingPadding(), false) {}
            }
        }
    }
    val server = ServerSocket(0,2,InetAddress.getByName("127.0.0.1"))
    server.soTimeout=15000
    val ticks = java.util.concurrent.atomic.AtomicLong()
    val fixture = launch {
        server.accept().use { socket ->
            socket.soTimeout=60000
            val input=socket.getInputStream().bufferedReader()
            val out=socket.getOutputStream()
            fun send(s:String) = synchronized(out) { out.write((s+"\n").toByteArray()) }
            check(input.readLine().contains("getProperties"))
            val router=load?.let { launch {
                try { it.guide.route(input) }
                catch (e:java.net.SocketException) { if (isActive) throw e }
            } }
            val guider=load?.let { launch { it.guide.serve(server,::send) } }
            // The control link stays active while large RAW files use the BLOB socket.
            val connection="<defSwitchVector device='Fuji' name='CONNECTION' state='Ok' perm='ro' rule='OneOfMany'><defSwitch name='CONNECT'>On</defSwitch><defSwitch name='DISCONNECT'>Off</defSwitch></defSwitchVector>"
            send(connection)
            val requests=kotlinx.coroutines.channels.Channel<String>(16)
            val reader=launch {
                try {
                    while(isActive){
                        val line=load?.guide?.main?.receive() ?: input.readLine() ?: break
                        if(line.startsWith("<getProperties") && "device='Fuji'" in line && "name='CONNECTION'" in line)
                            send(connection)
                        else requests.send(line)
                    }
                } catch(e:java.net.SocketException){if(isActive)throw e}
                finally { requests.close() }
            }
            suspend fun next()=requests.receive()
            val switches = mapOf("CCD_CAPTURE_FORMAT" to listOf("FORMAT_1","FORMAT_2","FORMAT_3"),
                "CCD_TRANSFER_FORMAT" to listOf("FORMAT_FITS","FORMAT_NATIVE"),
                "CCD_COMPRESSION" to listOf("INDI_ENABLED","INDI_DISABLED"))
            for ((n,keys) in switches) {
                val body=keys.mapIndexed { i,k ->
                    val label=listOf("JPEG","RAW","RAW + JPEG")[i]
                    "<defSwitch name='$k' label='$label'>"+(if(i==0)"On" else "Off")+"</defSwitch>"
                }.joinToString("")
                send("<defSwitchVector device='Fuji' name='$n' state='Ok' perm='rw' rule='OneOfMany'>$body</defSwitchVector>")
            }
            send("<defNumberVector device='Fuji' name='CCD_EXPOSURE' state='Ok' perm='rw'><defNumber name='CCD_EXPOSURE_VALUE'>0</defNumber></defNumberVector>")
            suspend fun ack(n:String,i:Int) {
                val line=next()
                check("name='$n'" in line && "name='${switches.getValue(n)[i]}'>On" in line) { line }
                send(line.replace("newSwitchVector","setSwitchVector").replace(" device="," state='Ok' device="))
            }
            for ((id,_) in cases) {
                switches.keys.forEach { ack(it,1) }
                server.accept().use { image ->
                    val sub=image.getInputStream().bufferedReader()
                    check(sub.readLine().contains("getProperties") && sub.readLine().contains("enableBLOB"))
                    val blob=image.getOutputStream()
                    blob.write("<defBLOBVector device='Fuji' name='CCD1' state='Ok' perm='ro'><defBLOB name='CCD1'/></defBLOBVector>".toByteArray())
                    check(next().contains("CCD_EXPOSURE"))
                    delay(500)
                    val file=File(r.dir.parentFile,"$id.RAF")
                    check(file.exists())
                    val data=ByteArray(49152)
                    ticks.set(System.nanoTime())
                    send("<setNumberVector device='Fuji' name='CCD_EXPOSURE' state='Ok'><oneNumber name='CCD_EXPOSURE_VALUE'>0</oneNumber></setNumberVector>")
                    blob.write("<setBLOBVector device='Fuji' name='CCD1' state='Ok'><oneBLOB name='CCD1' format='.RAF' size='${file.length()}'>".toByteArray())
                    var sent=0L
                    file.inputStream().buffered().use { src ->
                        val encoder=Base64.getEncoder()
                        while(true) {
                            val n=src.read(data)
                            if(n<0) break
                            val encoded=encoder.encode(if(n==data.size) data else data.copyOf(n))
                            if(load!=null) load.guide.wire.write(blob,encoded) else blob.write(encoded)
                            sent+=encoded.size
                            // Cap Base64 wire throughput at 40 Mbit/s.
                            delay(sent/5000-(System.nanoTime()-ticks.get())/1000000)
                        }
                    }
                    blob.write("</oneBLOB></setBLOBVector>".toByteArray())
                    switches.keys.reversed().forEach { ack(it,0) }
                }
            }
            if(load!=null) load.guide.awaitFinish() else delay(500)
            guider?.cancelAndJoin()
            reader.cancel()
            router?.cancel()
            socket.shutdownInput()
            reader.join()
            router?.join()
        }
    }
    try {
        r.cfg["host"]="127.0.0.1"
        r.cfg["port"]=server.localPort.toString()
        r.cfg["cam"]="Fuji"
        r.cfg["captureFormat"]="RAW"
        r.cfg["engine"]="INTERNAL"
        r.cfg["night"]="0"
        r.connect()
        withTimeout(8000) { while(r.get("Fuji","CCD_EXPOSURE")==null) delay(100) }
        load?.start()
        for ((id,sha) in cases) {
            val f=load?.shot(id,ticks) ?: requireNotNull(r.shoot(.5))
            withTimeout(4000) { while (r.rawDrawNs < ticks.get()) delay(20) }
            val ms=(r.firstDrawNs-ticks.get())/1000000
            report("$id quickDrawMs=$ms rawDrawMs=${(r.rawDrawNs-ticks.get())/1000000} totalMs=${(System.nanoTime()-ticks.get())/1000000} ${r.lastTransfer}")
            if(ms>3000) report("$id preview over 3s")
            check(ms>0 && (load!=null || ms<=3000) && f.isRaf && f.w==1561 && f.h==1042)
            val file=r.selected!!
            val digest=MessageDigest.getInstance("SHA-256")
            file.inputStream().use { stream ->
                val b=ByteArray(65536)
                while(true) { val n=stream.read(b); if(n<0) break; digest.update(b,0,n) }
            }
            check(digest.digest().joinToString(""){"%02x".format(it)}==sha)
            val pixels=IntArray(f.w*f.h)
            renderPreview(f,false,1f).getPixels(pixels,0,f.w,0,0,f.w,f.h)
            check(pixels.count { kotlin.math.abs((it and 255)-((it shr 16) and 255))>8 } > pixels.size/100)
            report("$id SHA256 + X-Trans color OK")
        }
        load?.stop()
        fixture.join()
        delay(2500)
    } finally { r.disconnect(); server.close() }
}
