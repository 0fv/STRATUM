package sky.stratum

import android.app.Instrumentation
import android.os.SystemClock
import android.view.MotionEvent
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import kotlinx.coroutines.*

// Run on a disposable AVD only. Exercise the real accessibility actions, including offscreen tabs.
private fun nodes(n: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
    yield(n)
    for (i in 0 until n.childCount) n.getChild(i)?.let { yieldAll(nodes(it)) }
}

private suspend fun Instrumentation.activate(label: String, forward: Boolean = true) {
    repeat(12) { attempt ->
        if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
        val all = uiAutomation.rootInActiveWindow?.let { nodes(it).toList() }.orEmpty()
        if (all.any { it.isSelected && nodes(it).any { n -> n.text?.toString() == label } }) return
        val button = all.firstOrNull { it.isClickable && nodes(it).any { n -> n.text?.toString() == label } }
        if (button != null && button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
        if (attempt > 1) {
            all.firstOrNull { it.className.toString().contains("HorizontalScroll") }?.performAction(
                if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            )
        }
        delay(200)
    }
    error("Missing action $label: " + uiAutomation.rootInActiveWindow?.let { nodes(it)
        .filter { n -> n.isClickable || n.isScrollable }.map { n -> n.className.toString() + ":" + n.text }.toList() })
}

private suspend fun Instrumentation.snapshot(name: String) {
    delay(180)
    waitForIdleSync()
    uiAutomation.waitForIdle(160, 2500)
    if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
    val bitmap = requireNotNull(uiAutomation.takeScreenshot())
    val dir = File(targetContext.getExternalFilesDir(null), "console").apply { mkdirs() }
    File(dir, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    bitmap.recycle()
}

suspend fun Instrumentation.consoleScreens(r: Rig, report: (String) -> Unit) {
    check(!r.online)
    val cfg = r.cfg
    val before = listOf("lang", "night", "marks", "exp", "host", "port", "cam", "captureFormat").associateWith { cfg[it] }
    try {
        cfg["lang"] = "zh"
        cfg["night"] = "0"
        cfg["marks"] = "0"
        cfg["exp"] = "120"
        cfg["host"] = "10.0.2.2"
        cfg["port"] = "17624"
        cfg["cam"] = "CCD Simulator"
        cfg["captureFormat"] = "FITS"
        val fixture = File(r.dir, "M31.fits")
        context.assets.open("field.fits").use { input -> fixture.outputStream().use { input.copyTo(it) } }
        r.refresh()
        val zh = listOf("设备","拍摄","目标","对焦","极轴","导星","计划","图库","校准","设置")
        val en = listOf("Rig","Capture","Targets","Focus","Polar","Guide","Plan","Files","Calibration","Setup")
        for ((i, pair) in listOf("zh" to "0", "en" to "0", "zh" to "1", "en" to "1").withIndex()) {
            val (lang, night) = pair
            val pages = if (lang == "zh") zh else en
            cfg["lang"] = lang
            cfg["night"] = night
            waitForIdleSync()
            val order = if (i % 2 == 0) pages.indices.toList() else pages.indices.reversed().toList()
            for (j in order) {
                activate(pages[j], i % 2 == 0)
                if (i == 0 && j == 1) {
                    r.show(fixture)
                    withTimeout(6000) { while (r.rawDrawNs == 0L) delay(50) }
                }
                snapshot("$lang-$night-0${j+1}")
                val code = if (lang == "zh") en[j].uppercase() else "SYS  /  " + (j + 1).toString().padStart(2,'0')
                val labels = nodes(requireNotNull(uiAutomation.rootInActiveWindow)).mapNotNull { it.text?.toString() }.toList()
                check(code in labels) { "Page $code missing in $labels" }
            }
            report("$lang night=$night 10 tabs OK")
        }
        cfg["marks"] = "1"
        activate("Capture")
        snapshot("markers")
        check(r.image!!.stars.isNotEmpty())
        report("FITS stars " + r.image!!.stars.size)
        zoomCheck()
        report("Pinch and reset OK")
        report("Double tap 3x / reset OK")
    } finally {
        before.forEach { (k, v) -> cfg[k] = v }
    }
}

// Probe has verified the names of all five simulators before calling this.
suspend fun Instrumentation.consoleControls(r: Rig, report: (String) -> Unit) {
    val c = r.cfg
    c["lang"] = "zh"
    c["night"] = "0"
    c["exp"] = "8"
    val file = File(r.dir, "M31.fits")
    context.assets.open("field.fits").use { input -> file.outputStream().use { input.copyTo(it) } }
    r.show(file)
    activate("拍摄")
    for (action in listOf("暂停", "中止")) {
        activate("曝光")
        withTimeout(6500) { while (!r.busy || r.get(r.cam, "CCD_EXPOSURE")?.state != "Busy") delay(60) }
        delay(1800)
        snapshot(if (action == "暂停") "running" else "aborting")
        activate(action)
        withTimeout(3000) { while (r.busy) delay(60) }
        check("暂停" in r.note) { r.note }
        withTimeout(if (action == "暂停") 11000 else 3700) {
            while (r.get(r.cam, "CCD_EXPOSURE")?.state == "Busy") delay(80)
        }
        report("$action OK: " + r.note)
    }
}

private suspend fun Instrumentation.zoomCheck() {
    val root = requireNotNull(uiAutomation.rootInActiveWindow)
    val rect = android.graphics.Rect()
    root.getBoundsInScreen(rect)
    val wide = rect.width() > rect.height()
    val x = rect.width() * if (wide) .40f else .5f
    val y = rect.height() * if (wide) .43f else .31f
    val start = SystemClock.uptimeMillis()
    val props = Array(2) { i -> MotionEvent.PointerProperties().apply {
        id = i
        toolType = MotionEvent.TOOL_TYPE_FINGER
    } }
    fun send(action: Int, count: Int, span: Float) {
        val coords = Array(count) { i -> MotionEvent.PointerCoords().apply {
            this.x = x + (if (i == 0) -span else span)
            this.y = y
            pressure = 1f
            size = 1f
        } }
        val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, count, props, coords,
            0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { check(uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
    }
    send(MotionEvent.ACTION_DOWN, 1, 60f)
    send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, 60f)
    for (i in 1..12) {
        delay(18)
        send(MotionEvent.ACTION_MOVE, 2, 60f + i * 9)
    }
    send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, 168f)
    send(MotionEvent.ACTION_UP, 1, 168f)
    snapshot("zoom")
    val ratio = nodes(requireNotNull(uiAutomation.rootInActiveWindow)).mapNotNull { it.text?.toString() }
        .first { it.endsWith("×") && (it.dropLast(1).toDoubleOrNull() ?: 0.0) > 1.0 }
    activate(ratio)
    snapshot("reset")
    check(nodes(requireNotNull(uiAutomation.rootInActiveWindow)).any { it.text?.toString() == "1.0×" })
    for (expected in listOf("3.0×","1.0×")) {
        repeat(2) {
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
                val e = MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0)
                e.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                try { check(uiAutomation.injectInputEvent(e,true)) } finally { e.recycle() }
            }
            delay(85)
        }
        snapshot(if(expected=="3.0×") "doubleTap" else "doubleReset")
        check(nodes(requireNotNull(uiAutomation.rootInActiveWindow)).any { it.text?.toString()==expected })
    }
}

// Disposable ARM64 emulator only. Synthetic 96×80 FITS include all five frame types.
internal suspend fun Instrumentation.catalogChecks(r:Rig,phone:Boolean,report:(String)->Unit){
    check(android.os.Build.HARDWARE.contains("ranchu")&&!r.online&&!r.busy)
    val prefix=if(phone)"phone" else "tablet"
    r.cfg["lang"]="zh";r.cfg["night"]="0"
    if(!phone){
        val data=deepTypes.indices.map{k->
            val array=FloatArray(4+96*80)
            array[0]=96f;array[1]=80f;array[2]=1f
            for(i in 4 until array.size)array[i]=listOf(800f,100f,40f,12000f,80f)[k]+i%13
            val buf=java.io.ByteArrayOutputStream()
            writePlane(Frame(array),buf)
            val bytes=buf.toByteArray()
            val cards=listOf("OBJECT  = 'M31'","IMAGETYP= '"+deepTypes[k]+"'","INSTRUME= 'Test31'","EXPTIME = "+listOf("30","30","0.001","2","2")[k],
                "CCD-TEMP= -5.0","GAIN    = 100","OFFSET  = 10","FILTER  = 'L'","END")
            cards.joinToString(""){it.padEnd(80)}.toByteArray().copyInto(bytes,80*5)
            bytes
        }
        for(i in 0 until 1000){
            val f=File(r.dir,"Wall31-$i.fits")
            if(!f.exists()){
                val bytes=data[if(i<988)0 else 1+(i-988)/3].copyOf()
                if(i in 988..990 || i in 997..999){
                    val t=listOf("-4.9","-5.0","-5.1")[i%3]
                    "CCD-TEMP= $t".padEnd(80).toByteArray().copyInto(bytes,80*9)
                }
                f.writeBytes(bytes)
            }
        }
    }
    r.refresh()
    val elapsed=kotlin.system.measureTimeMillis{r.archive.scan()}
    val rows=r.archive.entries.values.filter{it.name.startsWith("Wall31-")}
    check(rows.size==1000&&rows.map{it.kind}.toSet()==(0..4).toSet())
    report("1000 frames, five types, scan ${elapsed}ms")
    val test=rows.single{it.name=="Wall31-0.fits"}
    if(!phone){
        r.archive.edit(setOf(test.id)){it.copy(mark=1,kind=2)}
        withTimeout(12000){while(r.archive.entries[test.id]?.mark!=1)delay(50)}
        r.archive.scan()
    }
    check(r.archive.entries[test.id]?.let{it.mark==1&&it.kind==2}==true)
    report("Room mark & type persisted")
    if(!phone){
        val flats=rows.filter{it.kind==3}
        val worker=r.masterWorker
        for(mode in listOf(FlatMode.BIAS,FlatMode.DARK_FLAT,FlatMode.NONE,FlatMode.AUTO)){
            val proposal=resolve31(flats.first(),mode,emptyList(),rows,emptyList())
            check(proposal.missing.isEmpty())
            worker.manufacture(flats,proposal,2)
            withTimeout(30000){while(worker.running)delay(30)}
            check(!worker.status.startsWith("!")){worker.status}
            val m=worker.catalog.first{it.source.kind==3}
            check(m.file.exists()&&m.correction==proposal.flatUse&&m.inputs.size==3)
            report("Master $mode -> "+m.correction+" x"+m.count+" deps="+m.deps.size)
            delay(120)
        }
    }
    if(!phone){
        val deep=r.deep
        suspend fun done(){
            withTimeout(60000){while(deep.running)delay(50)}
            check(!deep.status.startsWith("!")){deep.status}
        }
        deep.begin(listOf(rows.first{it.kind==0&&it.id!=test.id}.photo()),initialMode=FlatMode.BIAS)
        done()
        val plan=deep.plan31(requireNotNull(deep.ref))
        check(plan.flat?.master?.correction=="BIAS"&&!plan.needs(4)&&plan.picks[1]?.origin=="LIB")
        val pinned=mapOf(3 to plan.flat!!.key)
        deep.preferences31=pinned
        deep.integrate(plan);done()
        val used=deep.lastCal
        check(used.contains("BIAS")&&used.contains(plan.flat!!.master!!.file.name))
        deep.open(File(deep.root,deep.id));done()
        check(deep.lastCal==used&&deep.flatOverride==FlatMode.BIAS&&deep.preferences31==pinned)
        val restored=deep.plan31(requireNotNull(deep.ref))
        check(restored.flat?.key==pinned[3])
        val dark=deep.catalog.first{it.source.kind==1}
        check(dark.count==3 && dark.minTemp== -5.1 && dark.maxTemp== -4.9 && dark.source.temp== -5.0)
        report("Master dark persisted 3 inputs, min/mean/max -5.1/-5.0/-4.9")
        val recipe=parseProcessingScript("stack dark rej w 3 3 -32b\ncalibrate flat -bias=b\ncalibrate light -dark=d -flat=f\nregister pp_light\nstack r_pp_light rej mad 2.5 3.5")
        deep.automatic(recipe,restored.copy(picks=restored.picks+(1 to plan.picks.getValue(1))));done()
        val built=deep.catalog.first{it.source.kind==1 && it.file!=dark.file}
        val hdr=built.file.inputStream().use(::fitsHeader)
        val result=requireNotNull(deep.output).inputStream().use(::fitsHeader)
        check(hdr["SIGLOW"]?.toDouble()==3.0 && hdr["SIGHIGH"]?.toDouble()==3.0)
        check(result["SIGLOW"]?.toDouble()==2.5 && result["SIGHIGH"]?.toDouble()==3.5)
        report("FITS thresholds verified, dark 3/3 and light 2.5/3.5")
        delay(450)
        check(!deep.status.startsWith("!")){deep.status}
        check(deep.lastCal.contains(pinned.getValue(3)))
        report("Pinned master restored and reused by SSF with no second bias subtraction")
        deep.close()
        report("Light only -> gallery dark + Bias-corrected master flat, reopened OK")
    }
    r.requestedPage=7
    delay(2300)
    snapshot("$prefix-wall")
    val scroll=kotlin.system.measureTimeMillis{
        for(i in listOf(40,130,367,675,900,996,0)){
            withContext(Dispatchers.Main){r.wall.grid.scrollToItem(i)}
            delay(190)
        }
    }
    report("7 grid jumps ${scroll}ms, PSS ${android.os.Debug.getPss()} KiB")
    activate("全选")
    delay(350);check(r.wall.selected.size>=1000)
    activate("标记")
    delay(200);check(r.wall.tools=="mark")
    runOnMainSync{r.wall.tools="";r.wall.selected=emptySet()}
    delay(350)
    val real=r.archive.entries.values.first{it.name=="M31.fits"}
    val p=real.photo()
    r.show(r.photos.open(p),p)
    runOnMainSync{r.wall.current=real.id;r.wall.open=true}
    delay(1300);snapshot("$prefix-preview")
    activate("锁定")
    delay(200);check(r.wall.locked)
    activate("返回")
    delay(300)
    r.requestedPage=9
    delay(1400);snapshot("$prefix-desk")
    activate("主帧管理")
    delay(400);check(r.wall.deskTab==2);snapshot("$prefix-masters")
    activate("匹配检查")
    delay(350);check(r.wall.deskTab==3)
    r.cfg["night"]="1";delay(1000);snapshot("$prefix-match")
    r.cfg["night"]="0"
    activate("补拍计划")
    delay(400)
    check(r.wall.deskTab==4)
    snapshot("$prefix-reshoot")
    report("$prefix gallery / select / mark / zoom lock / calibration / night OK")
}

// Exercise only our synthetic versions on a disposable emulator.
internal suspend fun Instrumentation.masterChecks311(r:Rig,report:(String)->Unit){
    check(android.os.Build.HARDWARE.contains("ranchu")&&!r.online&&!r.busy)
    r.cfg["lang"]="zh";r.cfg["night"]="0"
    val prefix=if(targetContext.resources.configuration.smallestScreenWidthDp>=600)"tablet" else "phone"
    val id=System.currentTimeMillis().toString()
    val base=File(r.dir,"Test311-$id.fits")
    val pixels=FloatArray(96*80+4){100f}
    pixels[0]=96f;pixels[1]=80f;pixels[2]=1f;pixels[3]=0f
    val buf=java.io.ByteArrayOutputStream()
    writePlane(Frame(pixels),buf)
    val data=buf.toByteArray()
    val cards=listOf("OBJECT  = 'M31'","INSTRUME= 'Test311'","EXPTIME = 30","CCD-TEMP= -5.0","GAIN    = 100","OFFSET  = 10","FILTER  = 'L'","END")
    cards.joinToString(""){it.padEnd(80)}.toByteArray().copyInto(data,80*5)
    base.writeBytes(data)
    val photo=Photo(base.name,base.lastModified(),base.length())
    val context=org.json.JSONObject().put("key",photo.key31()).put("device","A").put("cooling","C")
    r.deep.record(base.name,"M31","LIGHT",30.0,"L","",offset="10",context=context)
    r.refresh();r.archive.scan()
    val light=r.archive.entries.getValue(photo.key31())
    check(light.kind==0)
    r.wall.selected=setOf(light.id)
    val dir=File(r.deep.root,"masters").apply{mkdirs()}
    val raw=File(r.dir,"Dark311-$id.fits").apply{writeBytes(data)}
    val shot=Shot(Photo(raw.name,raw.lastModified(),raw.length()),listOf("96","80","1","","Test311","M31","DARK","30","100","-5","L","1x1","0,0","10"),1,1.0,1.0,1.0,1.0,1.0,1.0,emptyList(),emptyList(),context31=context.toString())
    fun version(label:String,s:Shot,order:Int,dep:List<String> = emptyList()):File{
        val f=File(dir,"$label-$id.fits")
        raw.copyTo(f)
        val j=s.json().put("sources",org.json.JSONArray(listOf(s.id))).put("deps",org.json.JSONArray(dep))
        File(dir,"$label-$id.json").apply{writeText(j.toString());setLastModified(id.toLong()+order*1000)}
        return f
    }
    val main=version("match",shot,3)
    val other=version("other",shot.copy(meta=shot.meta.toMutableList().apply{set(7,"60")}),2,listOf(main.name))
    val bad=version("short",shot,1).apply{writeText("short")}
    val history=File(File(r.deep.root,"test311-$id").apply{mkdirs()},"calibration.json")
    history.writeText(org.json.JSONArray(listOf(main.name)).toString())
    r.deep.refresh()
    check(r.deep.catalog.first().file==main)
    val plan=resolve31(light,FlatMode.AUTO,emptyList(),emptyList(),r.deep.catalog)
    check(plan.picks[1]?.master?.file==main&&plan.picks[1]?.warnings?.isEmpty()==true){"$light "+plan.checks[main]}
    check(plan.checks.getValue(other).errors.any{it.startsWith("EXP")})
    check("SHORT" in plan.checks.getValue(bad).errors)
    report("$prefix match, exposure mismatch and truncated file identified")
    r.wall.deskTab=2;r.requestedPage=9
    delay(1800);snapshot("$prefix-status")
    fun labels()=nodes(requireNotNull(uiAutomation.rootInActiveWindow)).mapNotNull{it.text?.toString()}.toList()
    check(labels().any{"可用" in it}){labels().toString()}
    activate("停用");delay(500)
    check(r.cfg.yes("skipMaster."+main.name))
    activate("启用");delay(500)
    check(!r.cfg.yes("skipMaster."+main.name))
    activate("删除");delay(500);snapshot("$prefix-delete")
    check(labels().any{main.name in it})
    activate("取消");delay(400)
    check(main.isFile&&raw.isFile)
    activate("删除");delay(550)
    activate("已了解引用影响");delay(300);activate("永久删除")
    withTimeout(8000){while(main.exists()||r.busy)delay(100)}
    r.deep.refresh()
    check(!File(dir,main.nameWithoutExtension+".json").exists()&&r.deep.catalog.none{it.file==main})
    check(history.isFile&&other.isFile&&bad.isFile&&raw.isFile&&base.isFile)
    val after=resolve31(light,FlatMode.AUTO,emptyList(),emptyList(),r.deep.catalog)
    check(1 !in after.picks)
    snapshot("$prefix-removed")
    report("Disable / enable, cancel, referenced delete, refresh and retention OK")
}

internal suspend fun Instrumentation.start32(r:Rig,report:(String)->Unit){
    check(android.os.Build.HARDWARE.contains("ranchu")&&!r.online&&!r.busy)
    val prefix=if(targetContext.resources.configuration.smallestScreenWidthDp>=600)"tablet" else "phone"
    r.cfg["lang"]="zh";r.cfg["night"]="0";r.requestedPage=0
    delay(2200);snapshot("$prefix-home32")
    activate("连接设备  ›");delay(500);snapshot("$prefix-start32")
    activate("已有照片");delay(500);snapshot("$prefix-photos32")
    activate("01   导入照片  ›");delay(1000)
    check(r.wall.tools=="import")
    report("$prefix onboarding -> import OK")
}
internal suspend fun Instrumentation.auditQueue(r:Rig, report:(String)->Unit) {
    check(android.os.Build.HARDWARE.contains("ranchu")&&!r.online&&!r.busy&&r.db.all().isEmpty())
    r.cfg["lang"]="zh";r.cfg["night"]="0"
    val f=File(r.dir,"Audit311-Light.fits")
    context.assets.open("field.fits").use { input->f.outputStream().use {input.copyTo(it)} }
    val photo=Photo(f.name,f.lastModified(),f.length())
    r.deep.record(f.name,"M31","LIGHT",30.0,"1","",offset="10",context=org.json.JSONObject().put("key",photo.key31()).put("device","Audit311").put("cooling","C"))
    r.refresh();r.archive.scan()
    val l=r.archive.entries.getValue(photo.key31())
    r.wall.selected=setOf(l.id)
    val d=job31(l,1,10,l.exposure,0)
    r.db.add(d);r.steps=r.db.all()
    val original=listOf(d.copy(total=30))
    check(!r.appendReshoots(original,original) && r.db.all().size==1)
    report("Before: "+r.steps)
    r.wall.deskTab=4;r.requestedPage=9
    delay(1800)
    suspend fun click(text:String){
        repeat(9){
            uiAutomation.clearCache()
            val all=uiAutomation.rootInActiveWindow?.let{nodes(it).toList()}.orEmpty()
            val key=all.firstOrNull { it.isClickable && nodes(it).any { n->n.text?.toString()?.startsWith(text)==true } }
            if(key!=null && key.performAction(AccessibilityNodeInfo.ACTION_CLICK)){delay(600);return}
            all.firstOrNull{it.isScrollable&&!it.className.toString().contains("Horizontal")}?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            delay(450)
        }
        error("Missing "+text+" / "+nodes(requireNotNull(uiAutomation.rootInActiveWindow)).mapNotNull{it.text}.toList())
    }
    click("加入草稿")
    click("核对补拍计划")
    snapshot("audit-queue")
    report("Review: "+nodes(requireNotNull(uiAutomation.rootInActiveWindow)).mapNotNull{it.text}.toList())
    click("仅追加到计划")
    delay(900)
    report("After: "+r.db.all()+" total="+r.db.all().sumOf{it.total})
    check(r.db.all().map{it.total}==listOf(10,20))
    r.db.all().forEach{r.db.remove(it)}
    r.steps=r.db.all()
}
