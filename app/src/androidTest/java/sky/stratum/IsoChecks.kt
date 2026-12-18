package sky.stratum

import android.app.Instrumentation
import kotlinx.coroutines.*
import java.net.*
import org.json.JSONObject

// A loopback-only INDI fixture. No physical camera, INDI server or existing queue needed.
internal suspend fun Instrumentation.isoChecks(r:Rig,report:(String)->Unit)=coroutineScope {
    check(!r.online&&!r.trying&&!r.busy&&!r.guiding)
    val c=r.cfg
    val before=r.db.all()
    val saved=(fields+listOf("cam","host","port","upload","exp","count","slot","lastExp","rank","captureFormat","engine")).associateWith {c[it]}
    fun verify(msg:String,ok:Boolean){check(ok){msg};report(msg)}
    try{
        c.batch(fields.associateWith { "" }+mapOf("cam" to "TestISO","host" to "127.0.0.1","engine" to "INTERNAL",
            "exp" to "30","count" to "5","frameType" to "LIGHT","iso" to "1600","captureFormat" to "FITS",
            "upload" to "LOCAL","slot" to "0","rank" to "0"))
        val named=c.capturePreset(r.target)
        val legacy=JSONObject(named).apply {remove("iso")}.toString()
        c.loadCapturePreset(legacy)
        verify("Legacy template inherits camera ISO",c["iso"].isEmpty())
        c["gain"]="200";c["exp"]="0.5";c.loadCapturePreset(named)
        val job=c.draft(r.target)
        verify("Named template restores 30 s ISO 1600 and clears gain",job.seconds==30.0&&job.recipe()["iso"]=="1600"&&c["gain"].isEmpty())
        c["iso"]="800"
        val first=c.draft(r.target)
        verify("Per-job ISO independent of current draft",job.recipe()["iso"]=="1600"&&first.recipe()["iso"]=="800")
        ServerSocket(0,1,InetAddress.getByName("127.0.0.1")).use { server->
            server.soTimeout=8000
            c["port"]=server.localPort.toString()
            runOnMainSync {r.connect()}
            server.accept().use {sock->
                sock.soTimeout=15000
                val reader=sock.getInputStream().bufferedReader()
                val writer=sock.getOutputStream().bufferedWriter()
                check(reader.readLine().contains("getProperties"))
                fun emit(xml:String){writer.write(xml+"\n");writer.flush()}
                emit("""<defSwitchVector device="TestISO" name="CCD_ISO" state="Ok" perm="rw" rule="OneOfMany"><defSwitch name="ISO0" label="200">On</defSwitch><defSwitch name="ISO1" label="800">Off</defSwitch><defSwitch name="ISO2" label="1600">Off</defSwitch></defSwitchVector>""")
                emit("""<defSwitchVector device="TestISO" name="UPLOAD_MODE" state="Ok" perm="rw" rule="OneOfMany"><defSwitch name="UPLOAD_LOCAL">On</defSwitch></defSwitchVector>""")
                emit("""<defNumberVector device="TestISO" name="CCD_EXPOSURE" state="Ok" perm="rw"><defNumber name="CCD_EXPOSURE_VALUE" min="0.001" max="600">0</defNumber></defNumberVector>""")
                withTimeout(8000){while(!r.online||r.get("TestISO","CCD_EXPOSURE")==null)delay(40)}
                r.preflight(first);r.preflight(job)
                verify("Unsupported ISO 3200 blocked at preflight",runCatching {r.preflight(job.copy(settings="iso=3200"))}.isFailure)
                val wire=java.util.concurrent.CopyOnWriteArrayList<String>()
                val driver=launch(Dispatchers.IO){
                    repeat(6){
                        val cmd=reader.readLine()
                        if("CCD_ISO" in cmd){
                            val idx=(0..2).single {cmd.contains("name='ISO$it'>On")}
                            wire.add("ISO"+idx)
                            val selected=if(it==5)2 else idx // Last write deliberately rejected.
                            val body=(0..2).joinToString("") {n->"<oneSwitch name='ISO$n'>"+(if(n==selected)"On" else "Off")+"</oneSwitch>"}
                            emit("<setSwitchVector device='TestISO' name='CCD_ISO' state='Ok'>"+body+"</setSwitchVector>")
                        }else{
                            check(cmd.contains("CCD_EXPOSURE")&&cmd.contains(">30.0<")){cmd}
                            wire.add("SHOT")
                            emit("""<setNumberVector device="TestISO" name="CCD_EXPOSURE" state="Ok"><oneNumber name="CCD_EXPOSURE_VALUE">0</oneNumber></setNumberVector>""")
                        }
                    }
                }
                withTimeout(20000){
                    r.manualShot()
                    r.manualShot()
                    verify("Manual and repeat exposure use ISO 800 with no redundant write",wire==listOf("ISO1","SHOT","SHOT"))
                    r.prepare(job)
                    r.shoot(job.seconds,mode="LOCAL",sensitivity=job.recipe())
                    verify("Planned frame switches to ISO 1600 before exposure",wire.takeLast(2)==listOf("ISO2","SHOT"))
                    verify("Stale setting rejected before exposure",runCatching {r.shoot(first.seconds,mode="LOCAL",sensitivity=first.recipe())}.isFailure)
                    val e=runCatching {r.manualShot()}.exceptionOrNull()
                    driver.join()
                    verify("Incorrect ISO readback blocks exposure",e?.message?.contains("CCD_ISO")==true&&wire==listOf("ISO1","SHOT","SHOT","ISO2","SHOT","ISO1"))
                }
                r.disconnect()
            }
        }
        verify("Existing queue intact",r.db.all()==before)
        report("ISO CHECKS OK")
    }finally{
        if(r.trying)r.disconnect()
        c.batch(saved);c.prefs.edit().commit()
    }
}
