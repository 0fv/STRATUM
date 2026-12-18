package sky.stratum

import android.app.Instrumentation
import java.net.*
import kotlinx.coroutines.*

internal suspend fun Instrumentation.auditWeather32(r:Rig,report:(String)->Unit,failure:String="RAIN")=coroutineScope {
    check(android.os.Build.HARDWARE.contains("ranchu") || android.os.Build.MODEL.contains("sdk",true))
    check(!r.busy && !r.guiding && !r.trying && !r.online && r.db.all().isEmpty())
    val l=Entry31("L","L.fits",1,100,"",1,"2026-12-14","M31",0,30.0,"1","CCD","A","C","100","10",-10.0,
        shape="640×480×1",bin="1x1",roi="0,0",cfa="MONO",optical="X",angle=0.0)
    fun shot(e:Entry31)=Shot(e.photo(),listOf("640","480","1","","CCD","M31","LIGHT","30","100",e.temp.toString(),"1","1x1","0,0","10"),
        0,1.0,1.0,1.0,1.0,1.0,1.0,emptyList(),emptyList(),context31=e.json().toString())
    val light=listOf(l,l.copy(id="L2",name="L2.fits",temp=-10.1))
    report("Only temperature differs -10.0/-10.1 C: catalog groups="+light.groupBy{it.series()}.size+" deep groups="+light.map{shot(it)}.groupBy{it.group}.size)
    check(light.map{shot(it)}.groupBy{it.group}.size==1)
    val cfg=r.cfg
    val server=ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))
    val options=mapOf("host" to "127.0.0.1","port" to server.localPort.toString(),"cam" to "MainTest",
        "upload" to "LOCAL","captureFormat" to "FITS","weather" to "WeatherTest","guide" to "GuideTest","focus" to "FocusTest","rotator" to "RotatorTest","guideHead" to "0","engine" to "INTERNAL")+
        listOf("guideAbort","autoGuide","watchMount","flip","goto","autoFocus","park","dither","align","liveColor","liveStack","checkFrames").associateWith {"0"}
    val saved=options.keys.associateWith {cfg[it]}
    cfg.batch(options)
    val job=Step(311,"M45",56.0,24.0,30.0,1,0,settings="pair="+cfg.cameraPair("AuxTest")+";sensorFormat=MONO16")
    try {
        server.soTimeout=10000
        runOnMainSync {r.connect()}
        server.accept().use { c->
            c.soTimeout=12000
            val out=c.getOutputStream().bufferedWriter()
            val input=c.getInputStream().bufferedReader()
            fun emit(xml:String){out.write(xml+"\n");out.flush()}
            check("getProperties" in input.readLine())
            for(d in listOf("MainTest","AuxTest")){
                emit("""<defSwitchVector device="$d" name="UPLOAD_MODE" state="Ok" perm="rw" rule="OneOfMany"><defSwitch name="UPLOAD_LOCAL">On</defSwitch></defSwitchVector>""")
                emit("""<defSwitchVector device="$d" name="CCD_FRAME_TYPE" state="Ok" perm="rw" rule="OneOfMany"><defSwitch name="FRAME_LIGHT">On</defSwitch></defSwitchVector>""")
                emit("""<defNumberVector device="$d" name="CCD_EXPOSURE" state="Ok" perm="rw"><defNumber name="CCD_EXPOSURE_VALUE" min="0.001" max="600">0</defNumber></defNumberVector>""")
                emit("""<defSwitchVector device="$d" name="CCD_ABORT_EXPOSURE" state="Ok" perm="rw" rule="AtMostOne"><defSwitch name="ABORT">Off</defSwitch></defSwitchVector>""")
            }
            emit("""<defSwitchVector device="MainTest" name="CCD_CAPTURE_FORMAT" state="Ok" perm="rw" rule="OneOfMany"><defSwitch name="RAW8">On</defSwitch><defSwitch name="MONO16">Off</defSwitch></defSwitchVector>""")
            for((d,n) in listOf("GuideTest" to "CCD_ABORT_EXPOSURE","FocusTest" to "FOCUS_ABORT_MOTION","RotatorTest" to "ROTATOR_ABORT_MOTION")){
                emit("""<defSwitchVector device="$d" name="$n" state="Ok" perm="rw" rule="AtMostOne"><defSwitch name="ABORT">Off</defSwitch></defSwitchVector>""")
            }
            emit("""<defLightVector device="WeatherTest" name="WEATHER_STATUS" state="Ok"><defLight name="RAIN">Ok</defLight></defLightVector>""")
            withTimeout(6000){while(r.get("WeatherTest","WEATHER_STATUS")==null)delay(50)}
            r.db.add(job)
            val events=mutableListOf<String>()
            val listening=launch(Dispatchers.IO) {
                try{
                    while(isActive){
                        val cmd=input.readLine()?:break
                        if("newSwitchVector" in cmd && "CCD_CAPTURE_FORMAT" in cmd){
                            check("name='MONO16'>On" in cmd)
                            events.add("FORMAT MONO16")
                            emit("""<setSwitchVector device="MainTest" name="CCD_CAPTURE_FORMAT" state="Ok"><oneSwitch name="RAW8">Off</oneSwitch><oneSwitch name="MONO16">On</oneSwitch></setSwitchVector>""")
                        }
                        if("newNumberVector" in cmd && "CCD_EXPOSURE" in cmd){
                            val d=if("AuxTest" in cmd)"AuxTest" else "MainTest"
                            events.add("EXPOSE "+d)
                            emit("""<setNumberVector device="$d" name="CCD_EXPOSURE" state="Busy"><oneNumber name="CCD_EXPOSURE_VALUE">30</oneNumber></setNumberVector>""")
                            if(events.count{it.startsWith("EXPOSE")}==2){
                                events.add("$failure Alert")
                                if(failure!="RAIN")emit("""<setNumberVector device="$failure" name="CCD_EXPOSURE" state="Alert"><oneNumber name="CCD_EXPOSURE_VALUE">0</oneNumber></setNumberVector>""")
                                else emit("""<setLightVector device="WeatherTest" name="WEATHER_STATUS" state="Alert"><oneLight name="RAIN">Alert</oneLight></setLightVector>""")
                            }
                        }
                        if("newSwitchVector" in cmd && "_ABORT_" in cmd)
                            events.add("ABORT "+cmd.substringAfter("device='").substringBefore("'"))
                    }
                }catch(_:SocketException){}
            }
            val error=runCatching { withTimeout(7000){r.plan()} }.exceptionOrNull()
            delay(1200)
            r.disconnect()
            c.close()
            listening.join()
            val row=r.db.all().single()
            report("Mock INDI events: "+events.joinToString()+"; error="+error?.message+" done="+row.done+" pending="+row.pending)
            check(row.pending && row.done==0 && events.first()=="FORMAT MONO16")
            val expected=if(failure=="RAIN")listOf("MainTest","AuxTest","GuideTest","FocusTest","RotatorTest")
                else listOf(if(failure=="MainTest")"AuxTest" else "MainTest")
            check(error?.message?.contains(if(failure=="RAIN")"WEATHER" else "ALERT")==true)
            check(events.filter{it.startsWith("ABORT")}.sorted()==expected.map{"ABORT $it"}.sorted())
        }
    }finally{
        if(r.trying)r.disconnect()
        server.close()
        r.db.remove(job);r.steps=r.db.all()
        cfg.batch(saved)
    }
}
