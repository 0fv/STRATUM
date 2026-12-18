package sky.stratum

import android.app.Instrumentation
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.*

// Loopback CCD2 driver with no CCD_EXPOSURE property. Exercise real INDI and FITS decoding.
internal suspend fun Instrumentation.guideDarkChecks(r:Rig,report:(String)->Unit)=coroutineScope {
    check(!r.online && !r.trying && !r.busy && !r.guiding)
    ServerSocket(0,2,InetAddress.getByName("127.0.0.1")).use { server ->
        server.soTimeout=8000
        val settings=mapOf("host" to "127.0.0.1","port" to server.localPort.toString(),
            "cam" to "Mock","guideHead" to "1","engine" to "INTERNAL",
            "captureFormat" to "FITS","guideExp" to "1")
        val old=settings.keys.associateWith {r.cfg[it]}
        val data=FloatArray(4+64*64){100f}
        data[0]=64f;data[1]=64f;data[2]=1f;data[3]=0f
        val bytes=ByteArrayOutputStream().also {writePlane(Frame(data),it)}.toByteArray()
        val encoded=Base64.encodeToString(bytes,Base64.NO_WRAP)
        try {
            r.cfg.batch(settings)
            runOnMainSync {r.connect()}
            server.accept().use { control ->
                control.soTimeout=10000
                val input=control.getInputStream().bufferedReader()
                val output=control.getOutputStream().bufferedWriter()
                fun emit(xml:String){output.write(xml+"\n");output.flush()}
                check("getProperties" in input.readLine())
                emit("""<defNumberVector device="Mock" name="GUIDER_EXPOSURE" state="Ok" perm="rw"><defNumber name="GUIDER_EXPOSURE_VALUE">0</defNumber></defNumberVector>""")
                emit("""<defSwitchVector device="Mock" name="GUIDER_FRAME_TYPE" state="Ok" perm="rw" rule="OneOfMany"><defSwitch name="FRAME_FLAT">On</defSwitch><defSwitch name="FRAME_DARK">Off</defSwitch></defSwitchVector>""")
                withTimeout(8000){while(r.get("Mock","GUIDER_FRAME_TYPE")==null)delay(30)}
                val mock=launch(Dispatchers.IO) {
                    fun switch(dark:Boolean){
                        val command=input.readLine()
                        val key=if(dark)"FRAME_DARK" else "FRAME_FLAT"
                        check("GUIDER_FRAME_TYPE" in command && "name='$key'>On" in command){command}
                        val other=if(dark)"FRAME_FLAT" else "FRAME_DARK"
                        emit("""<setSwitchVector device="Mock" name="GUIDER_FRAME_TYPE" state="Ok"><oneSwitch name="$key">On</oneSwitch><oneSwitch name="$other">Off</oneSwitch></setSwitchVector>""")
                    }
                    switch(true)
                    repeat(5) {
                        server.accept().use { image ->
                            image.soTimeout=8000
                            val request=image.getInputStream().bufferedReader()
                            repeat(2){check("name='CCD2'" in request.readLine())}
                            val stream=image.getOutputStream().bufferedWriter()
                            stream.write("""<defBLOBVector device="Mock" name="CCD2" state="Ok"><defBLOB name="CCD2"/></defBLOBVector>""")
                            stream.flush()
                            check("GUIDER_EXPOSURE" in input.readLine())
                            emit("""<setNumberVector device="Mock" name="GUIDER_EXPOSURE" state="Ok"><oneNumber name="GUIDER_EXPOSURE_VALUE">0</oneNumber></setNumberVector>""")
                            stream.write("""<setBLOBVector device="Mock" name="CCD2" state="Ok"><oneBLOB name="CCD2" format=".fits" size="${bytes.size}">$encoded</oneBLOB></setBLOBVector>""")
                            stream.flush()
                        }
                    }
                    switch(false)
                }
                withTimeout(30000){r.captureGuideDark();mock.join()}
                check(r.guideDarkInfo.startsWith("64×64") && r.prop("Mock","GUIDER_FRAME_TYPE").on("FRAME_FLAT"))
                report("5 CCD2 guide dark FITS, original FRAME_FLAT restored")
                r.clearGuideDark()
                r.disconnect()
            }
        }finally{
            if(r.trying)r.disconnect()
            r.cfg.batch(old)
        }
    }
    report("GUIDE DARK CHECKS OK")
}
