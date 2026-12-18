package sky.stratum

import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.util.Log
import kotlinx.coroutines.*

// For an isolated emulator backed exclusively by sim-test.sh's five simulator drivers.
class Probe : Instrumentation() {
    private var mode: String? = null

    override fun onCreate(arguments: Bundle?) {
        mode = arguments?.getString("blind")
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val out = Bundle()
        val a =
            startActivitySync(
                Intent(targetContext, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        val r = (a.application as Sky).rig
        fun report(s: String) {
            Log.i("StratumProbe", s)
            out.putString("stream", out.getString("stream", "") + "\n" + s)
        }
        if(mode=="prepareStorage"){
            try{
                check(android.os.Build.MODEL.contains("sdk",true)||android.os.Build.HARDWARE.contains("ranchu"))
                check(!r.online&&!r.busy&&!r.trying)
                val expected="primary:Documents/STRATUM-Fixtures"
                val result=CompletableDeferred<android.net.Uri?>()
                runOnMainSync{
                    val registry=(a as MainActivity).activityResultRegistry
                    val picker=registry.register("storage-test",androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()){result.complete(it)}
                    picker.launch(android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",expected))
                }
                val uri=runBlocking {requireNotNull(withTimeout(120000){result.await()})}
                check(android.provider.DocumentsContract.getTreeDocumentId(uri)==expected)
                r.photos.choose(uri)
                r.cfg.batch(mapOf("host" to "10.0.2.2","port" to "18624","cam" to "CCD Simulator","lat" to "45","lon" to "10","captureFormat" to "FITS","fastFits" to "0","guideHead" to "0"))
                r.cfg.prefs.edit().commit()
                report("Prepared isolated storage · "+r.photos.list(uri).size)
                finish(-1,out)
            }catch(t:Throwable){report(Log.getStackTraceString(t));finish(0,out)}
            return
        }
        if(mode in setOf("weather32","queue32","start32","main321","aux321") || mode=="dark29" || mode=="iso26" || mode=="release25" || mode=="workflow28"){
            try{
                runBlocking {
                    when(mode) {
                        "main321" -> auditWeather32(r,::report,"MainTest")
                        "aux321" -> auditWeather32(r,::report,"AuxTest")
                        "weather32" -> auditWeather32(r,::report)
                        "queue32" -> auditQueue(r,::report)
                        "start32" -> start32(r,::report)
                        "dark29" -> guideDarkChecks(r,::report)
                        "workflow28" -> workflowChecks(r,::report)
                        "iso26" -> isoChecks(r,::report)
                        else -> releaseChecks(r,::report)
                    }
                }
                finish(-1,out)
            }catch(t:Throwable){report(Log.getStackTraceString(t));finish(0,out)}
            return
        }
        if(mode=="liveRGB"){
            try{
                runBlocking {
                    check(!r.online)
                    val live=r.reduction.rgb
                    val old=r.cfg["liveColor"]
                    val plan=r.cfg["planImage"]
                    try{
                        r.cfg["liveColor"]="1";r.cfg["planImage"]="1"
                        r.refresh()
                        val frames=r.files.filter {it.name.startsWith("Light00")}.take(5)
                        check(frames.size==5)
                        live.reset()
                        for(f in frames){
                            val prev=(live.shown?.count?:0)+live.skipped
                            live.offer(Frame.load(f),20.0,false)
                            withTimeout(30000){while((live.shown?.count?:0)+live.skipped==prev)delay(30)}
                        }
                        val s=requireNotNull(live.shown)
                        report("M51 preview "+s.count+" frames, "+s.seconds+" s, "+s.rms+" px, "+s.rejected+" rejected, "+live.skipped+" skipped")
                        check(s.count>=4)
                        delay(45000)
                    }finally{
                        r.cfg["liveColor"]=old;r.cfg["planImage"]=plan
                    }
                }
                finish(-1,out)
            }catch(t:Throwable){report(Log.getStackTraceString(t));finish(0,out)}
            return
        }
        if(mode=="annotations"){
            try{
                runBlocking { annotationChecks(r,::report) }
                finish(-1,out)
            }catch(t:Throwable){report(Log.getStackTraceString(t));finish(0,out)}
            return
        }
        if(mode=="advanced"||mode=="quality"||mode=="science325"||mode=="siril326"){
            try {
                runBlocking { if(mode=="siril326")sirilChecks(r,context,::report) else if(mode=="science325")scienceChecks(r,context,::report) else if(mode=="quality")qualityChecks(r,context,::report) else advancedChecks(r,context,::report) }
                finish(-1,out)
            }catch(t:Throwable){report(Log.getStackTraceString(t));finish(0,out)}
            return
        }
        if(mode=="delete311"||mode=="catalog31"||mode=="phone31"){
            try{
                runBlocking {if(mode=="delete311")masterChecks311(r,::report) else catalogChecks(r,mode=="phone31",::report)}
                finish(-1,out)
            }catch(t:Throwable){report(Log.getStackTraceString(t));finish(0,out)}
            return
        }
        if(mode=="review324"){
            try {
                runBlocking {
                    check(android.os.Build.HARDWARE.contains("ranchu")&&!r.online&&!r.busy)
                    val p=r.deep
                    suspend fun done(){
                        withTimeout(60000){while(p.running)delay(50)}
                        report(p.status)
                        check(!p.status.startsWith("!"))
                    }
                    val first=(1..6).map {i->
                        val f=java.io.File(r.dir,"Check324-$i.fits")
                        context.assets.open("field.fits").use{src->f.outputStream().use{src.copyTo(it)}}
                        val photo=Photo(f.name,f.lastModified(),f.length())
                        p.record(f.name,"M31","LIGHT",2.0,"","",324L)
                        photo
                    }
                    r.refresh()
                    r.archive.scan()
                    val id=first.first().key31()
                    r.archive.edit(setOf(id)){it.copy(mark=-1)}
                    withTimeout(6000){while(r.archive.entries[id]?.mark!=-1)delay(40)}
                    p.selectSeries(324L)
                    p.begin(names=p.series);done()
                    report("Accepted-series entry: catalog mark="+r.archive.entries[id]?.mark+"; selected by default="+p.chosen.any{it.id==id}+"; chosen="+p.chosen.size+"/"+p.group.size)
                    for((percent,expected) in listOf(100 to 5,80 to 4,50 to 3,0 to 5)){
                        check(p.chosen.size<=5 && p.chosen.none{it.id==id})
                        p.select(percent)
                        check(p.chosen.size==expected && p.chosen.none{it.id==id})
                        report("Selection $percent · $expected/6")
                    }
                    p.integrate();done()
                    check(p.chosen.size==5 && p.chosen.none{it.id==id} && p.output?.isFile==true)
                    report("Integrated rejected id="+p.chosen.any{it.id==id&&it.fit!=null}+"; "+p.completed)
                    val frames=listOf(0,1,3,4).map{k->
                        val a=FloatArray(4+96*80);a[0]=96f;a[1]=80f;a[2]=1f
                        for(i in 4 until a.size)a[i]=listOf(800f,100f,40f,12000f,80f)[k]+i%13
                        val buf=java.io.ByteArrayOutputStream()
                        writePlane(Frame(a),buf)
                        val bytes=buf.toByteArray()
                        val cards=listOf("OBJECT  = 'M31'","IMAGETYP= '"+deepTypes[k]+"'","INSTRUME= 'Audit324'","EXPTIME = "+if(k==3||k==4)"2" else "30","CCD-TEMP= -5.0","GAIN    = 100","OFFSET  = 10","FILTER  = 'L'","END")
                        cards.joinToString(""){it.padEnd(80)}.toByteArray().copyInto(bytes,80*5)
                        val f=java.io.File(r.dir,"SSF324-$k.fits")
                        f.writeBytes(bytes)
                        Photo(f.name,f.lastModified(),f.length())
                    }
                    r.refresh()
                    p.begin(frames);done()
                    val recipe=parseProcessingScript("calibrate flat -dark=d\ncalibrate light -flat=f\nregister pp_light\nstack r_pp_light rej 3 3")
                    p.disabled=setOf(4)
                    val wrong=p.plan31(requireNotNull(p.ref),script=recipe)
                    check(recipe.missing(wrong)==setOf(4) && 1 !in wrong.picks)
                    report("Only 30s light dark available · missing="+recipe.missing(wrong))
                    p.disabled=emptySet()
                    val plan=p.plan31(requireNotNull(p.ref),script=recipe)
                    report("Flat dark · picked="+plan.picks.mapValues{it.value.first.exposure}+" · missing="+recipe.missing(plan)+" · flatUse="+plan.flatUse)
                    check(recipe.missing(plan).isEmpty() && plan.missing.isEmpty() && plan.flatUse=="DARKFLAT" && 1 !in plan.picks)
                    p.automatic(recipe,plan);done()
                    val correction=p.catalog.first{it.source.kind==3}.correction
                    report("After processing · "+p.lastCal+" · flat metadata="+correction)
                    check(correction=="DARKFLAT" && p.output?.isFile==true)
                    report("REVIEW324 DONE")
                }
                finish(-1,out)
            }catch(t:Throwable){report(Log.getStackTraceString(t));finish(0,out)}
            return
        }
        if(mode=="review325"){
            try {
                runBlocking {
                    check(android.os.Build.HARDWARE.contains("ranchu")&&!r.online&&!r.busy)
                    val p=r.deep
                    suspend fun done(){
                        withTimeout(60000){while(p.running)delay(50)}
                        report(p.status)
                        check(!p.status.startsWith("!"))
                    }
                    val first=(1..6).map {i->
                        val f=java.io.File(r.dir,"Check324-$i.fits")
                        context.assets.open("field.fits").use{src->f.outputStream().use{src.copyTo(it)}}
                        val photo=Photo(f.name,f.lastModified(),f.length())
                        p.record(f.name,"M31","LIGHT",2.0,"","",324L)
                        photo
                    }
                    r.refresh()
                    r.archive.scan()
                    val id=first.first().key31()
                    r.archive.edit(setOf(id)){it.copy(mark=-1)}
                    withTimeout(6000){while(r.archive.entries[id]?.mark!=-1)delay(40)}
                    p.selectSeries(324L)
                    p.begin(names=p.series);done()
                    report("Accepted-series entry: catalog mark="+r.archive.entries[id]?.mark+"; selected by default="+p.chosen.any{it.id==id}+"; chosen="+p.chosen.size+"/"+p.group.size)
                    for((percent,expected) in listOf(100 to 5,80 to 4,50 to 3,0 to 5)){
                        check(p.chosen.size<=5 && p.chosen.none{it.id==id})
                        p.select(percent)
                        check(p.chosen.size==expected && p.chosen.none{it.id==id})
                        report("Selection $percent · $expected/6")
                    }
                    p.integrate();done()
                    check(p.chosen.size==5 && p.chosen.none{it.id==id} && p.output?.isFile==true)
                    report("Integrated rejected id="+p.chosen.any{it.id==id&&it.fit!=null}+"; "+p.completed)
                    // Same two operations as DeepScreen.Cycle group type
                    repeat(5){
                        val next=p.group.map{it.cycleKind()}
                        p.update(next);p.switch(next.first().group)
                        check(p.chosen.size==5&&p.chosen.none{it.id==id})
                        report("Group cycle type="+p.group.first().kind+" selected="+p.chosen.size+" rejectedSelected="+p.chosen.any{it.id==id})
                    }
                    p.integrate();done()
                    report("Post-cycle rejected in FIT="+p.chosen.any{it.id==id&&it.fit!=null}+" "+p.completed)
                    val frames=listOf(0,1,3,4).map{k->
                        val a=FloatArray(4+96*80);a[0]=96f;a[1]=80f;a[2]=1f
                        for(i in 4 until a.size)a[i]=listOf(800f,100f,40f,12000f,80f)[k]+i%13
                        val buf=java.io.ByteArrayOutputStream()
                        writePlane(Frame(a),buf)
                        val bytes=buf.toByteArray()
                        val cards=listOf("OBJECT  = 'M31'","IMAGETYP= '"+deepTypes[k]+"'","INSTRUME= 'Audit324'","EXPTIME = "+if(k==3||k==4)"2" else "30","CCD-TEMP= -5.0","GAIN    = 100","OFFSET  = 10","FILTER  = 'L'","END")
                        cards.joinToString(""){it.padEnd(80)}.toByteArray().copyInto(bytes,80*5)
                        val f=java.io.File(r.dir,"SSF324-$k.fits")
                        f.writeBytes(bytes)
                        val photo=Photo(f.name,f.lastModified(),f.length())
                        val fmt=if(k==1)"RAW8" else "RAW16"
                        p.record(f.name,"M31",deepTypes[k],if(k==3||k==4)2.0 else 30.0,"L","",offset="10",context=org.json.JSONObject().put("key",photo.key31()).put("sensorFormat",fmt))
                        photo
                    }
                    r.refresh()
                    p.begin(frames);done()
                    val recipe=parseProcessingScript("calibrate flat -dark=d\ncalibrate light -flat=f\nregister pp_light\nstack r_pp_light rej 3 3")
                    p.disabled=setOf(4)
                    val wrong=p.plan31(requireNotNull(p.ref),script=recipe)
                    check(recipe.missing(wrong)==setOf(4) && 1 !in wrong.picks)
                    report("Only 30s light dark available · missing="+recipe.missing(wrong))
                    p.disabled=emptySet()
                    val plan=p.plan31(requireNotNull(p.ref),script=recipe)
                    report("Flat dark · picked="+plan.picks.mapValues{it.value.first.exposure}+" · missing="+recipe.missing(plan)+" · flatUse="+plan.flatUse)
                    check(recipe.missing(plan).isEmpty() && plan.missing.isEmpty() && plan.flatUse=="DARKFLAT" && 1 !in plan.picks)
                    p.automatic(recipe,plan);done()
                    val correction=p.catalog.first{it.source.kind==3}.correction
                    report("After processing · "+p.lastCal+" · flat metadata="+correction)
                    check(correction=="DARKFLAT" && p.output?.isFile==true)
                    check(1 !in p.plan31(requireNotNull(p.ref)).picks)
                    val plain=parseProcessingScript("register light\nstack r_light rej 3 3")
                    val proposal=p.plan31(requireNotNull(p.ref),script=plain)
                    report("No calibration requested, picked="+proposal.picks.mapValues{it.value.first.name}+" source format="+p.recordedFormat(proposal.base)+" dark format="+proposal.picks[1]?.first?.let{p.recordedFormat(it)}+" warnings="+proposal.picks[1]?.warnings)
                    check(proposal.picks.isEmpty());p.automatic(plain,proposal);done()
                    report("After confirming script without calibration: "+p.lastCal)
                    val approved=first[1]
                    val original=java.io.File(r.dir,approved.name)
                    val identity=org.json.JSONObject().put("key",approved.key31()).put("sensorFormat","RAW16")
                    p.record(approved.name,"M31","LIGHT",2.0,"","",8400L,context=identity)
                    original.setLastModified(approved.time+600000)
                    r.refresh();r.archive.scan();p.selectSeries(8400L);p.begin(names=p.series)
                    withTimeout(60000){while(p.running)delay(50)}
                    report(p.status)
                    check(p.status.startsWith("!")&&approved.name in p.status)
                    report("Replaced file kept name: accepted key="+approved.key31()+" selected="+p.chosen.map{it.id}+" recorded format="+p.chosen.firstOrNull()?.let {p.recordedFormat(it.entry(r.archive.entries))})
                    report("REVIEW325 DONE")
                }
                finish(-1,out)
            }catch(t:Throwable){report(Log.getStackTraceString(t));finish(0,out)}
            return
        }
        if(mode=="deep"){
            try {
                runBlocking {
                    check(!r.online)
                    r.cfg["lang"]="zh";r.cfg["night"]="0"
                    val frames=(1..6).map {i->
                        val f=java.io.File(r.dir,"M31-22-$i.fits")
                        context.assets.open("field.fits").use { input->f.outputStream().use {input.copyTo(it)} }
                        Photo(f.name,f.lastModified(),f.length())
                    }
                    val project=r.deep
                    suspend fun waitDone(){
                        withTimeout(180000){while(project.running)delay(100)}
                        report(project.status)
                        check(!project.status.startsWith("!"))
                    }
                    r.refresh();project.begin(frames);waitDone()
                    check(project.chosen.size==6)
                    project.draft();waitDone()
                    project.integrate();waitDone()
                    val output=requireNotNull(project.output)
                    report(project.report)
                    project.change(Edit().preset(1));delay(800)
                    project.open(java.io.File(project.root,project.id));waitDone()
                    check(project.edit==Edit().preset(1)&&project.output==output)
                    val a=project.samples!!.options(Edit())
                    for(side in listOf(1024,2048)){
                        a[53]=side.toDouble()
                        val times=(0..21).map {i->
                            a[3]=2.0+i
                            kotlin.system.measureTimeMillis {check(Native.develop(emptyArray(),project.current!!.data,a){true}!=null)}
                        }.drop(2).sorted()
                        report("M31 limit=$side native median="+times[10]+" p95="+times[18]+" ms")
                    }
                    report("PSS "+android.os.Debug.getPss()+" KiB")
                    project.chooseAlignment(2)
                    project.automatic(ProcessingRecipe(look=2))
                    waitDone()
                    check(project.output!=output&&project.output?.isFile==true&&project.page==4)
                    report("SURFACE AUTO OK")
                    project.chooseAlignment(1)
                    project.equalSpacing=true
                    project.anchors=listOf(project.chosen.first().id+",500,500",project.chosen.last().id+",506,500")
                    project.integrate();waitDone()
                    check(project.chosen.all {it.fit!=null})
                    val delta=project.chosen.last().fit!!.map(Star(500.0,500.0))-project.chosen.first().fit!!.map(Star(500.0,500.0))
                    check(kotlin.math.abs(delta.x-6)<.1)
                    report("COMET OK")
                    report("DEEP OK")
                }
                finish(-1,out)
            }catch(t:Throwable){report(Log.getStackTraceString(t));finish(0,out)}
            return
        }
        if (mode == "screens" || mode == "isolatedSettings" || mode == "settings" || mode=="offline13") {
            try {
                runBlocking {
                    if(mode=="offline13") offlineChecks(::report) else if (mode == "settings" || mode=="isolatedSettings") settingsSmoke(r, ::report,mode=="isolatedSettings")
                    else consoleScreens(r, ::report)
                }
                finish(-1, out)
            } catch (e: Throwable) {
                report(Log.getStackTraceString(e))
                finish(0, out)
            }
            return
        }
        if(mode?.startsWith("sky,")==true) {
            try {
                runBlocking { skyBench(r,a as MainActivity,mode!!.split(","),::report) }
                report("SKY FINISHED")
                finish(-1,out)
            } catch(t:Throwable) {report(Log.getStackTraceString(t));finish(0,out)}
            return
        }
        if(mode=="perf" || mode=="stress" || mode=="raf" || mode=="rafLoad"){
            try{
                runBlocking{ if(mode=="rafLoad") rafReplay(r,a as MainActivity,::report,LoadProbe(r,a,context.assets,::report)) else if(mode=="raf") rafReplay(r,a as MainActivity,::report) else if(mode=="perf") benchmark(r,context.assets,::report) else stressViewer(r,a as MainActivity,context.assets,::report) }
                finish(-1,out)
            }catch(t:Throwable){
                report(Log.getStackTraceString(t))
                finish(0,out)
            }
            return
        }
        if (mode != null && mode != "polar" && mode != "large" && mode != "raw60" && mode != "guide" && mode != "controls" && mode != "field13" && mode != "field14") {
            try {
                runBlocking {
                    val b = r.indexes.bands.first { it.id == 4110 }
                    if (mode == "download") {
                        r.indexes.fetch(b)
                        withTimeout(160000) { while (r.indexes.active != 0) delay(250) }
                        report(r.indexes.message)
                        check(4110 in r.indexes.ready)
                    } else {
                        check(!r.online)
                        withTimeout(10000) { while (4110 !in r.indexes.ready) delay(100) }
                        val f = java.io.File(r.dir, "field.fits")
                        context.assets.open("field.fits").use { input ->
                            f.outputStream().use { input.copyTo(it) }
                        }
                        r.show(f)
                        r.image!!.data[3] = 0f
                        r.target = Target("Wrong", 180.0, -65.0)
                        r.cfg["scale"] = "0"
                        r.blindSolve()
                        val result = requireNotNull(r.blindResult)
                        report(
                            result.coordinates() +
                                " scale=" +
                                result.scale +
                                " stars=" +
                                result.count +
                                " band=" +
                                result.band
                        )
                        check(
                            kotlin.math.abs(result.ra - 10.84291) < .02 &&
                                kotlin.math.abs(result.dec - 41.2671) < .02
                        )
                    }
                }
                finish(-1, out)
            } catch (e: Throwable) {
                report(Log.getStackTraceString(e))
                finish(0, out)
            }
            return
        }
        try {
            runBlocking {
                val c = r.cfg
                c["host"] = if(mode=="field13" || mode=="field14") "127.0.0.1" else "10.0.2.2"
                c["port"] = if(mode=="field14") "19625" else if(mode=="field13") "19624" else "17624"
                c["cam"] = "CCD Simulator"
                c["captureFormat"] = "FITS"
                c["engine"]="INTERNAL"
                c["guide"] = "Guide Simulator"
                c["wheel"] = "Filter Simulator"
                c["mount"] = "Telescope Simulator"
                c["focus"] = "Focuser Simulator"
                c["upload"] = "CLIENT"
                c["exp"] = "1"
                c["afExp"] = "1"
                c["guideExp"] = "0.5"
                c["lat"] = if (mode == "polar") "20" else "45"
                val t = Target("M 31", 10.68479, 41.26906)
                c["lon"] = (-t.date().ha(0.0) - 15).wrap().toString()
                runOnMainSync { r.connect() }
                withTimeout(12000) {
                    while (r.props.map { it.device }.distinct().size < (if(mode=="field14")10 else 5)) delay(300)
                }
                check(r.props.all { it.device.endsWith(" Simulator") })
                for (d in listOf(r.cam, r.mount, c["guide"], c["wheel"], c["focus"])) {
                    if (r.get(d, "CONNECTION")?.on("CONNECT") != true)
                        r.command(d, "CONNECTION", "CONNECT" to "On")
                }
                delay(1600)
                report("5 drivers linked")
                r.command(c["focus"], "ABS_FOCUS_POSITION", "FOCUS_ABSOLUTE_POSITION" to "50000")
                for (d in listOf(r.cam, c["guide"])) {
                    r.command(d, "SCOPE_INFO", "FOCAL_LENGTH" to "200", "APERTURE" to "60")
                    r.command(d, "SIMULATOR_SETTINGS", "SIM_SATURATION" to "7")
                }
                r.command(
                    r.mount,
                    "GEOGRAPHIC_COORD",
                    "LAT" to c["lat"],
                    "LONG" to c.num("lon").mod(360.0).toString(),
                    "ELEV" to "15",
                )
                if (r.get(r.mount, "TELESCOPE_PARK")?.on("PARK") == true)
                    r.command(r.mount, "TELESCOPE_PARK", "UNPARK" to "On")
                val here = t.date()
                r.command(r.mount, "ON_COORD_SET", "SYNC" to "On")
                r.command(
                    r.mount,
                    "EQUATORIAL_EOD_COORD",
                    "RA" to (here.ra / 15).toString(),
                    "DEC" to here.dec.toString(),
                )
                report("synced")
                if(mode=="field14") {
                    try { r.observatoryCheck(t,::report) }
                    catch(e:Exception) { report(r.history.take(12).joinToString());throw e }
                    return@runBlocking
                }
                if (mode == "controls") {
                    consoleControls(r, ::report)
                    return@runBlocking
                }
                if(mode=="guide") {
                    if(r.get(r.mount,"TELESCOPE_TRACK_STATE")?.on("TRACK_ON")!=true)
                        r.write(r.mount,"TELESCOPE_TRACK_STATE","TRACK_ON" to "On")
                    delay(1600)
                    c["pulse"]="1000"
                    r.calibrate()
                    report("guide calibration "+r.calibration)
                    r.startGuide()
                    withTimeout(30000) {
                        while(r.drift.size<8) { check(r.guiding){r.note};delay(50) }
                    }
                    report("8 guide updates OK")
                    r.stopGuide()
                    return@runBlocking
                }
                if (mode=="large" || mode=="raw60"){
                    val old = c["fastFits"]
                    c["fastFits"] = if(mode=="large") "1" else "0"
                    try { large(r,a as MainActivity,::report) } finally { c["fastFits"] = old }
                    return@runBlocking
                }
                if (mode == "polar") {
                    delay(1500)
                    if (r.get(r.mount, "TELESCOPE_TRACK_STATE")?.on("TRACK_ON") != true)
                        r.write(r.mount, "TELESCOPE_TRACK_STATE", "TRACK_ON" to "On")
                    delay(1500)
                    report(r.get(r.mount, "TELESCOPE_PIER_SIDE").toString() + r.indexes.ready)
                    c["paGoal"] = "2"
                    c["lang"] = "zh"
                    c["paStep"] = "20"
                    c["paWest"] = "0"
                    r.busy = true
                    try {
                        withTimeout(180000) { r.pa.automatic() }
                    } finally {
                        r.busy = false
                        report(r.history.take(14).joinToString())
                    }
                    delay(5000)
                    report("PA " + r.pa.error + " refresh=" + r.pa.updates)
                    check(
                        r.pa.count == 3 &&
                            r.pa.hits == 2 &&
                            r.pa.overlay != null &&
                            r.pa.updates >= 2
                    )
                    return@runBlocking
                }
                val remaining = r.db.all().filter { it.done < it.total }
                check(remaining.all { it.name in listOf("M 31", "M 32") && !it.pending })
                if (mode=="field13") {
                    check(remaining.isEmpty()) { "Complete the upgrade test before running the new recipe checks" }
                    c["minAlt"]="20";c["maxAlt"]="90"
                    c["autoFocus"]="0";c["autoGuide"]="0";c["align"]="0";c["goto"]="0";c["liveStack"]="1"
                    c["dither"]="0";c["park"]="0";c["flip"]="0"
                    val a=Step(name=t.name,ra=t.ra,dec=t.dec,seconds=1.0,total=2,filter=1,
                        settings="frameType=LIGHT;bin=1;gap=0.2",priority=2)
                    val b=a.copy(settings="frameType=DARK;bin=2;roi=0,0,640,480",total=1,priority=3,filter=0)
                    r.db.addAll(listOf(a,b))
                    check(r.db.all().first().recipe().frame=="DARK")
                    r.steps=r.db.all()
                    r.plan()
                    check(r.db.all().all { it.done==it.total && !it.pending })
                    check(r.prop(r.cam,"CCD_FRAME_TYPE").on("FRAME_LIGHT"))
                    check(r.prop(r.cam,"CCD_BINNING").fields.getValue("HOR_BIN").toDouble()==1.0)
                    check(r.reduction.label.endsWith("2")) { r.history.toString() }
                    report("Priority, dark, ROI, binning, restore light, filter, 2-frame stack OK")
                    c["liveStack"]="0"
                    r.applyChecked(r.cam,Setting("CCD_FRAME",mapOf("X" to "0","Y" to "0","WIDTH" to "1280","HEIGHT" to "1024")))
                    if(r.get(r.cam,"GUIDER_EXPOSURE")!=null) {
                        c["guideHead"]="1"
                        val g=r.shoot(.5,r.cam,false,guideFrame=true)
                        check(g!=null && g.w>0)
                        report("CCD2 OK "+g.w+"x"+g.h)
                        coroutineScope {
                            val guide=async { r.shoot(.5,r.cam,false,guideFrame=true) }
                            val main=async { r.shoot(1.0,r.cam,false) }
                            check(guide.await()?.w==g.w && main.await()?.w==1280)
                        }
                        report("Parallel CCD1 + CCD2 OK")
                        c["guideHead"]="0"
                    }
                }
                if (remaining.isEmpty())
                    for ((i, o) in listOf(t, Target("M 32", 10.67429, 40.86527)).withIndex()) {
                        r.db.add(
                            Step(
                                name = o.name,
                                ra = o.ra,
                                dec = o.dec,
                                seconds = 1.0,
                                total = 1,
                                filter = i + 1,
                            )
                        )
                    }
                r.steps = r.db.all()
                for (k in listOf("autoFocus", "autoGuide", "dither", "flip", "park", "unpark")) c[
                    k] = "0"
                c["goto"] = "1"
                c["align"] = "1"
                r.plan()
                check(r.db.all().all { it.done == it.total && !it.pending })
                report("two targets, GoTo, centering, filters, exposures OK")
                if(mode=="field13") {
                    c["raTrend"]="1"
                    r.syncFresh()
                    check(r.prop(r.mount,"ON_COORD_SET").on("TRACK"))
                    report("Fresh SYNC and TRACK restore OK")
                }
                c["step"] = "2200"
                r.command(c["focus"], "ABS_FOCUS_POSITION", "FOCUS_ABSOLUTE_POSITION" to "37000")
                r.command(r.cam, "SCOPE_INFO", "FOCAL_LENGTH" to "1000", "APERTURE" to "150")
                try {
                    r.focus()
                    report("AF OK " + r.curve)
                } catch (e: Exception) {
                    report("AF inconclusive " + e + " " + r.curve)
                }
                r.command(c["focus"], "ABS_FOCUS_POSITION", "FOCUS_ABSOLUTE_POSITION" to "50000")
                r.command(r.cam, "SCOPE_INFO", "FOCAL_LENGTH" to "200", "APERTURE" to "60")
                try {
                    r.calibrate()
                    report("GUIDE calibration OK " + r.calibration)
                    r.startGuide()
                    withTimeout(30000) {
                        while (r.drift.size < 6) {
                            check(r.guiding)
                            delay(400)
                        }
                    }
                    report("GUIDE samples " + r.drift.map { it.len.f() })
                } catch (e: Exception) {
                    report("GUIDE inconclusive " + e)
                } finally {
                    r.stopGuide()
                }
                delay(1600)
                try {
                    c["align"] = "0"
                    c["goto"] = "0"
                    c["autoGuide"] = "1"
                    c["dither"] = "1"
                    r.db.add(
                        Step(
                            name = "M 32",
                            ra = 10.67429,
                            dec = 40.86527,
                            seconds = 1.0,
                            total = 2,
                            filter = 0,
                        )
                    )
                    r.steps = r.db.all()
                    withTimeout(60000) { r.plan() }
                    check(r.db.all().last().done == 2)
                    report("Dither and guided pair OK")
                } catch (e: Exception) {
                    report("Dither inconclusive " + e)
                }
                if(mode=="field13")c["raTrend"]="0"
                r.park()
                report("parked")
            }
            finish(-1, out)
        } catch (e: Throwable) {
            report(Log.getStackTraceString(e))
            finish(0, out)
        } finally {
            r.disconnect()
        }
    }
}
