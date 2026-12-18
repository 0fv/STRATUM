package sky.stratum

import android.app.Instrumentation
import java.net.*
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.json.*

// Dedicated emulator only. Exercise the production plan and RPC paths without real equipment.
internal suspend fun Instrumentation.workflowChecks(r:Rig, report:(String)->Unit)=coroutineScope {
    check(!r.busy && !r.guiding && !r.trying && !r.online && !r.phd.connected && r.db.all().isEmpty())
    val cfg=r.cfg
    val loop=InetAddress.getByName("127.0.0.1")
    val indi=ServerSocket(0,1,loop)
    val phd=ServerSocket(0,1,loop)
    val stops=AtomicInteger()
    val profile=AtomicInteger(28)
    val companionShots=AtomicInteger()
    val guardTest=AtomicInteger()
    val exercised=AtomicInteger()
    val ditherShots=AtomicInteger()
    val ditherCalls=AtomicInteger()
    val exposures=AtomicInteger()
    val parks=AtomicInteger()
    val aborts=AtomicInteger()
    val options=mapOf("guideAbort" to "0","unpark" to "0","wheel" to "FlowTest","mount" to "FlowTest","host" to "127.0.0.1","port" to indi.localPort.toString(),"cam" to "FlowTest",
        "phdHost" to "127.0.0.1","phdPort" to phd.localPort.toString(),"engine" to "PHD2",
        "ditherPx" to "6.5","ditherEvery" to "1","guideExp" to "1","upload" to "LOCAL","captureFormat" to "FITS","autoGuide" to "1",
        "exp" to "1","iso" to "","gain" to "","watchMount" to "0","waitMinutes" to "0","weather" to "",
        "lastAlert" to "","alarmLog" to "","lastExp" to "")+
        listOf("flip","goto","autoFocus","park","dither","align","liveColor","liveStack","checkFrames").associateWith {"0"}
    val saved=options.keys.associateWith {cfg[it]}
    val job=Step(28,"M45",56.0,24.0,2.0,1,0)
    val target=r.target
    suspend fun awaitState(predicate:()->Boolean)=withTimeout(14000){while(!predicate())delay(30)}
    try {
        cfg.batch(options)
        indi.soTimeout=8000
        phd.soTimeout=8000
        runOnMainSync {r.connect()}
        indi.accept().use { camera->
            camera.soTimeout=22000
            val out=camera.getOutputStream().bufferedWriter()
            val input=camera.getInputStream().bufferedReader()
            fun emit(xml:String){out.write(xml+"\n");out.flush()}
            check("getProperties" in input.readLine())
            emit("""<defSwitchVector device="FlowTest" name="UPLOAD_MODE" state="Ok" perm="rw" rule="OneOfMany"><defSwitch name="UPLOAD_LOCAL">On</defSwitch></defSwitchVector>""")
            emit("""<defNumberVector device="FlowTest" name="CCD_EXPOSURE" state="Ok" perm="rw"><defNumber name="CCD_EXPOSURE_VALUE" min="0.001" max="600">0</defNumber></defNumberVector>""")
            emit("""<defSwitchVector device="FlowTest" name="TELESCOPE_PARK" state="Ok" perm="rw" rule="OneOfMany"><defSwitch name="UNPARK">On</defSwitch><defSwitch name="PARK">Off</defSwitch></defSwitchVector>""")
            emit("""<defSwitchVector device="FlowTest" name="CCD_ABORT_EXPOSURE" state="Ok" perm="rw" rule="AtMostOne"><defSwitch name="ABORT">Off</defSwitch></defSwitchVector>""")
            emit("""<defNumberVector device="FlowTest" name="FILTER_SLOT" state="Ok" perm="rw"><defNumber name="FILTER_SLOT_VALUE" min="1" max="5">1</defNumber></defNumberVector>""")
            emit("""<defSwitchVector device="AuxTest" name="UPLOAD_MODE" state="Ok" perm="rw" rule="OneOfMany"><defSwitch name="UPLOAD_LOCAL">On</defSwitch></defSwitchVector>""")
            emit("""<defSwitchVector device="AuxTest" name="CCD_FRAME_TYPE" state="Ok" perm="rw" rule="OneOfMany"><defSwitch name="FRAME_LIGHT">On</defSwitch></defSwitchVector>""")
            emit("""<defNumberVector device="AuxTest" name="CCD_EXPOSURE" state="Ok" perm="rw"><defNumber name="CCD_EXPOSURE_VALUE" min="0.001" max="600">0</defNumber></defNumberVector>""")
            fun slot(n:Int){emit("""<setNumberVector device="FlowTest" name="FILTER_SLOT" state="Ok"><oneNumber name="FILTER_SLOT_VALUE">$n</oneNumber></setNumberVector>""")}
            awaitState {r.online && r.get("FlowTest","CCD_EXPOSURE")!=null}
            val cameraServer=launch(Dispatchers.IO){
                try{
                    while(isActive) {
                        val cmd=input.readLine()?:break
                        if("CCD_FRAME_TYPE" in cmd && "newSwitchVector" in cmd){
                            val kind=listOf("LIGHT","DARK","FLAT").first{cmd.contains("FRAME_"+it+"'>On")}
                            val fields=listOf("LIGHT","DARK","FLAT").joinToString(""){"<oneSwitch name='FRAME_"+it+"'>"+(if(it==kind)"On" else "Off")+"</oneSwitch>"}
                            emit("<setSwitchVector device='FlowTest' name='CCD_FRAME_TYPE' state='Ok'>"+fields+"</setSwitchVector>")
                        }
                        if("TELESCOPE_PARK" in cmd && "newSwitchVector" in cmd)parks.incrementAndGet()
                        if("CCD_ABORT_EXPOSURE" in cmd && "newSwitchVector" in cmd) {
                            aborts.incrementAndGet()
                            emit("""<setNumberVector device="FlowTest" name="CCD_EXPOSURE" state="Idle"><oneNumber name="CCD_EXPOSURE_VALUE">0</oneNumber></setNumberVector>""")
                        }
                        if("CCD_EXPOSURE" in cmd && "newNumberVector" in cmd){
                            if("AuxTest" in cmd){
                                check(exposures.get()==1 && r.db.all().single().pending)
                                companionShots.incrementAndGet()
                                emit("""<setNumberVector device="AuxTest" name="CCD_EXPOSURE" state="Busy"><oneNumber name="CCD_EXPOSURE_VALUE">1</oneNumber></setNumberVector>""")
                                delay(250)
                                check(r.db.all().single().done==0)
                                emit("""<setNumberVector device="AuxTest" name="CCD_EXPOSURE" state="Ok"><oneNumber name="CCD_EXPOSURE_VALUE">0</oneNumber></setNumberVector>""")
                                continue
                            }
                            if(guardTest.get()==3) {
                                // Force a stale/invalid edit after the plan's preflight.
                                cfg["ditherPx"]=if(ditherShots.incrementAndGet()==1)"invalid" else "12"
                                emit("""<setNumberVector device="FlowTest" name="CCD_EXPOSURE" state="Ok"><oneNumber name="CCD_EXPOSURE_VALUE">0</oneNumber></setNumberVector>""")
                                continue
                            }
                            if(cfg.yes("guideAbort")) {
                                emit("""<setNumberVector device="FlowTest" name="CCD_EXPOSURE" state="Busy"><oneNumber name="CCD_EXPOSURE_VALUE">2</oneNumber></setNumberVector>""")
                                r.guideSpike=true
                            }
                            if(exposures.incrementAndGet()==1)emit("""<setNumberVector device="FlowTest" name="CCD_EXPOSURE" state="Ok"><oneNumber name="CCD_EXPOSURE_VALUE">0</oneNumber></setNumberVector>""")
                        }
                    }
                }catch(_:SocketException){}
            }
            val server=launch(Dispatchers.IO){
                phd.accept().use {socket->
                    socket.soTimeout=20000
                    val reader=socket.getInputStream().bufferedReader()
                    val writer=socket.getOutputStream().bufferedWriter()
                    fun send(obj:JSONObject){writer.write(obj.toString()+"\r\n");writer.flush()}
                    var state="Stopped"
                    try{
                        while(isActive){
                            val line=reader.readLine()?:break
                            val call=JSONObject(line)
                            val method=call.getString("method")
                            val result:Any=when(method) {
                                "get_profile" -> JSONObject().put("id",profile.get()).put("name","Stratum-Sim")
                                "get_current_equipment" -> JSONObject().put("camera",JSONObject().put("name","Simulator")).put("mount",JSONObject().put("name","On Camera"))
                                "get_connected","get_calibrated" -> true
                                "get_pixel_scale" -> 1.0
                                "get_app_state" -> state
                                "get_exposure_durations" -> JSONArray().put(1000)
                                "get_camera_frame_size" -> JSONArray().put(800).put(600)
                                "set_exposure" -> 0
                                "guide" -> {state="Guiding";0}
                                "dither" -> {
                                    check(state=="Guiding" && call.getJSONObject("params").getDouble("amount")==6.5)
                                    ditherCalls.incrementAndGet()
                                    0
                                }
                                "stop_capture" -> {stops.incrementAndGet();state="Stopped";0}
                                else -> error(method)
                            }
                            send(JSONObject().put("id",call.getInt("id")).put("result",result))
                            if(method=="guide" || method=="dither"){
                                when(guardTest.get()){
                                    1->{slot(2);awaitState {r.get("FlowTest","FILTER_SLOT")?.fields?.get("FILTER_SLOT_VALUE")=="2"};exercised.incrementAndGet()}
                                    2->{delay(3500);exercised.incrementAndGet()}
                                }
                                send(JSONObject().put("Event","SettleDone").put("Status",0))
                                delay(150)
                                repeat(5){send(JSONObject().put("Event","GuideStep").put("RADistanceRaw",0.1).put("DECDistanceRaw",0.2))}
                            }
                        }
                    }catch(_:SocketException){}
                }
            }
            r.db.add(job)
            r.steps=r.db.all()
            cfg.batch(mapOf("autoGuide" to "0","waitMinutes" to "10","park" to "1","unpark" to "1"))
            r.db.edit(job.copy(settings="startAt="+java.time.Instant.now().plusSeconds(600)))
            val pause=runCatching { withTimeout(4000){ r.plan() } }.exceptionOrNull()
            check(pause is IllegalStateException && parks.get()==0 && exposures.get()==0) { "Unexpected park: $pause" }
            report("Unparked gap paused without PARK or exposure")
            cfg.batch(options)
            for(test in 1..2){
                guardTest.set(test)
                val settings=if(test==2)"stopAt="+java.time.Instant.now().plusSeconds(5) else ""
                r.db.edit(job.copy(filter=1,settings=settings))
                r.steps=r.db.all()
                val failure=runCatching {withTimeout(14000){r.plan()}}.exceptionOrNull()
                val row=r.db.all().single()
                check(exercised.get()==test && exposures.get()==0 && !row.pending && row.done==0){"guard $test $row $failure "+r.history.take(7)}
                if(test==1)check(failure?.message?.contains("FILTER_SLOT")==true){"Slot · $failure"}
                if(test==2)check(failure==null && row.timedOut(System.currentTimeMillis())){"Deadline · $failure"}
                slot(1)
                awaitState {r.get("FlowTest","FILTER_SLOT")?.fields?.get("FILTER_SLOT_VALUE")=="1"}
                report("Guard $test during settling · zero commands, no pending marker")
            }
            guardTest.set(3)
            cfg["dither"]="1"
            r.db.edit(job.copy(total=3))
            r.steps=r.db.all()
            withTimeout(20000){r.plan()}
            check(ditherCalls.get()==2 && ditherShots.get()==3 && r.db.all().single().done==3)
            report("PHD2 · 3 shots and two 6.5 px dithers despite mid-plan edits to invalid and 12")
            for(d in listOf(-1,0,1,2)){
                cfg.batch(options)
                cfg["dither"]="1"
                val xml="<SequenceQueue><GuideStartDeviation enabled='true'>0.5</GuideStartDeviation><GuideDeviation enabled='true'>1.2</GuideDeviation><Job><Type>Light</Type><Count>3</Count><Exposure>2</Exposure><GuideDitherPerJob>$d</GuideDitherPerJob></Job></SequenceQueue>"
                val imported=readSequence(xml.byteInputStream(),job.target(),emptyMap()).single().copy(id=job.id)
                r.db.edit(imported)
                val before=ditherCalls.get()
                withTimeout(20000){r.plan()}
                check(r.db.all().single().done==3 && ditherCalls.get()-before==when(d){-1->0;2->1;else->2})
                report("ESQ dither=$d, global=1, frames=${r.db.all().single().done}, actual PHD2 dither calls=${ditherCalls.get()-before}")
            }
            cfg.batch(options)
            cfg["dither"]="1"
            val repeatRow=job.copy(settings="cycles=3;series=10000000-0000-0000-0000-000000000000;ditherN=1")
            r.db.edit(repeatRow)
            val beforeSeries=ditherCalls.get()
            withTimeout(20000){r.plan()}
            check(r.db.all().single().done==3 && ditherCalls.get()-beforeSeries==2)
            report("ESL series 1 frame x 3 cycles, ditherN=1, frames=${r.db.all().single().done}, actual PHD2 dither calls=${ditherCalls.get()-beforeSeries}")
            cfg.batch(options)
            cfg["dither"]="1"
            val multi=repeatRow.copy(settings=repeatRow.settings+";gap=2")
            r.db.edit(multi)
            val sibling=multi.copy(id=job.id+1,seconds=3.0)
            r.db.add(sibling)
            val prior=ditherCalls.get()
            val nshots=ditherShots.get()
            val span=kotlin.system.measureTimeMillis {withTimeout(30000){r.plan()}}
            report("ESL same target/series, 2 rows x 1 shot x 3 passes, N=1 gap=2s: shots="+(ditherShots.get()-nshots)+" dither="+(ditherCalls.get()-prior)+" elapsedMs="+span+" done="+r.db.all().map{it.done})
            check(ditherShots.get()-nshots==6&&ditherCalls.get()-prior==5&&span>=10000)
            r.db.remove(sibling)
            cfg.batch(options)
            val bad=job.copy(settings="pipeline=Track")
            r.db.edit(bad)
            val checkResult=runCatching { r.preflight(bad); bad.eligible(cfg,System.currentTimeMillis())?:"OK" }.getOrElse{"! "+it.message}
            val err=runCatching { withTimeout(2000){r.plan()} }.exceptionOrNull()
            check(checkResult=="! Ekos · Track" && err?.message=="Ekos · Track")
            check(runCatching{r.validatePlan(listOf(bad))}.exceptionOrNull()?.message==err?.message)
            report("Track requested, goto=off, preflight row=$checkResult, actual start=${err?.message}")

            cfg.batch(options)
            cfg["autoGuide"]="0"
            emit("""<defSwitchVector device="FlowTest" name="CCD_FRAME_TYPE" state="Ok" perm="rw" rule="OneOfMany"><defSwitch name="FRAME_LIGHT">On</defSwitch><defSwitch name="FRAME_DARK">Off</defSwitch><defSwitch name="FRAME_FLAT">Off</defSwitch></defSwitchVector>""")
            awaitState{r.get("FlowTest","CCD_FRAME_TYPE")!=null}
            r.db.edit(job.copy(settings="frameType=DARK"))
            r.db.add(sibling.copy(settings="frameType=FLAT"))
            report("Station off: DARK + FLAT preflight="+runCatching{r.validatePlan(r.db.all());"OK"}.getOrElse{it.toString()})
            val mixedStart=ditherShots.get()
            val mixed=runCatching {withTimeout(6000){r.plan()};"OK"}.getOrElse{it.toString()}
            report("DARK to FLAT without confirmation: "+mixed+" done="+r.db.all().map{it.recipe().frame to it.done}+" shots="+(ditherShots.get()-mixedStart))
            check(ditherShots.get()==mixedStart+1 && mixed!="OK")
            withTimeout(6000){r.plan()}
            check(ditherShots.get()==mixedStart+2)
            r.db.remove(sibling)
            emit("""<defSwitchVector device="FlowTest" name="CCD_CAPTURE_FORMAT" state="Ok" perm="rw" rule="OneOfMany"><defSwitch name="FORMAT_MONO16" label="MONO16">On</defSwitch></defSwitchVector>""")
            emit("""<defSwitchVector device="FlowTest" name="CCD_TRANSFER_FORMAT" state="Ok" perm="rw" rule="OneOfMany"><defSwitch name="FORMAT_FITS">On</defSwitch><defSwitch name="FORMAT_NATIVE">Off</defSwitch></defSwitchVector>""")
            awaitState{r.get("FlowTest","CCD_TRANSFER_FORMAT")!=null}
            val native=job.copy(settings="sensorFormat=MONO16;encoding=RAW")
            r.db.edit(native)
            report("MONO16 Native preflight="+runCatching{r.validatePlan(listOf(native));"OK"}.getOrElse{it.toString()})
            check(runCatching {r.validatePlan(listOf(native))}.isFailure)
            val failed=runCatching{withTimeout(4000){r.plan()};"OK"}.getOrElse{it.toString()}
            report("MONO16 Native start="+failed+" done="+r.db.all().single().done)
            cfg.batch(options)
            guardTest.set(0)
            for((i,action) in listOf("complete","guide retries","pause","abort","profile change","PHD2 loss").withIndex()){
                r.db.edit(if(action=="complete")job.copy(settings="pair="+cfg.cameraPair("AuxTest")) else job)
                r.steps=r.db.all()
                cfg["guideAbort"]=if(action=="guide retries")"1" else "0"
                val lastSuccess=r.lastSuccess
                val shots=exposures.get()
                val before=stops.get()
                r.run("PLAN"){plan()}
                awaitState { exposures.get()>shots || !r.busy }
                if(action=="guide retries"){
                    awaitState {!r.busy}
                    val row=r.db.all().single()
                    check(exposures.get()==shots+4 && aborts.get()==4 && row.done==0 && row.pending && r.lastSuccess==lastSuccess) {
                        "Guide retry count=${exposures.get()-shots}, aborts=$aborts, $row, ${r.history.take(8)}"
                    }
                    report("Four aborted exposures left done=0 and pending=true")
                    continue
                }
                check(exposures.get()==shots+1){"$action: "+r.history.take(8)}
                when(action){
                    "pause" -> r.stop()
                    "abort" -> r.abort()
                    "profile change" -> {profile.set(99);r.stop()}
                    "PHD2 loss" -> r.phd.simulateLinkLoss()
                }
                awaitState {!r.busy}
                val result=r.db.all().single()
                if(i==0){check(result.done==1 && !result.pending && companionShots.get()==1);report("Dual LOCAL: main and companion complete before counting")}else check(result.pending && result.done==0)
                if(action=="profile change"){
                    check(r.phd.needsReview && r.guiding && r.phd.connected && stops.get()==before)
                    check(r.startBlock()==PlanBlock.GUIDING)
                    profile.set(28)
                    r.phd.stop()
                    check(!r.guiding && !r.phd.needsReview && stops.get()==before+1)
                    report("Profile mismatch: no automatic stop. Explicit stop on restored profile confirmed")
                }else if(action=="PHD2 loss"){
                    check(r.phd.needsReview && r.guiding && !r.phd.connected && stops.get()==before)
                    check(r.startBlock()==PlanBlock.GUIDING)
                    r.phd.releaseStopped()
                    report("$action: unconfirmed, no blind stop or auto-resume")
                }else{
                    check(stops.get()==before+1 && !r.guiding && r.phd.state=="Stopped")
                    report("$action: one stop_capture, confirmed Stopped, pending="+result.pending)
                }
            }
            r.disconnect()
            camera.close()
            server.join()
            cameraServer.join()
            report("WORKFLOW CHECKS OK")
        }
    }finally{
        r.stop()
        awaitState {!r.busy}
        r.phd.detach()
        if(r.trying)r.disconnect()
        indi.close();phd.close()
        r.db.remove(job);r.steps=r.db.all()
        r.target=target
        cfg.batch(saved);cfg.prefs.edit().commit()
    }
}
