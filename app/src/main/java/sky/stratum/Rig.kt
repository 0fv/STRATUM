package sky.stratum

import android.content.Intent
import androidx.compose.runtime.*
import androidx.room.Room
import java.io.*
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

class Rig(val app: Sky) {
    val cfg = Settings(app)
    val observations = ObservationBook(app, cfg["watchList"])

    fun tr(c: String, e: String) = if (cfg["lang"] == "zh") c else e

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val indexes = IndexStore(this)
    internal val shardHistory = mutableMapOf<String,String>()
    internal var lastShard: String? = null
    var blindResult by mutableStateOf<BlindResult?>(null)
    @Volatile var solvingBlind = false
    val dir = File(app.getExternalFilesDir(null) ?: app.filesDir, "FITS").apply { mkdirs() }
    internal val photos = PhotoStorage(this)
    internal val archive=Archive(this)
    internal val wall=WallState()
    private val store = Room.databaseBuilder(app, Store::class.java, "night.db").addMigrations(upgradeQueue).build()
    val db = store.steps()

    private val queueLock=Any()
    private fun <T> updateQueue(change:()->T):T = synchronized(queueLock) {
        val result=change()
        val rows=db.all()
        androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot { steps=rows }
        result
    }
    internal suspend fun appendReshoots(original:List<Step>, approved:List<Step>):Boolean =
        withContext(Dispatchers.IO) {
            updateQueue { store.runInTransaction(java.util.concurrent.Callable {
                val queue=db.all()
                val fresh=outstanding31(original,queue)
                if(busy || guiding || queue.any{it.pending} || fresh.isEmpty() || fresh!=approved) false else {
                    db.addAll(fresh)
                    true
                }
            }) }
        }
    var steps by mutableStateOf(listOf<Step>())
    var files by mutableStateOf(listOf<File>())
    var targets by mutableStateOf(listOf<Target>())
    var moving by mutableStateOf<Orbit?>(null)
    var target:Target
        get()=chosenTarget
        set(value) { moving=null;chosenTarget=value }
    private var chosenTarget by mutableStateOf(Target("M 31", 10.68479, 41.26906, "Andromeda"))
    var selected by mutableStateOf<File?>(null)
    var image by mutableStateOf<Frame?>(null)
    var solution by mutableStateOf<Solution?>(null)
    val pa = PolarAssistant(this)
    internal var dualFocus by mutableStateOf(DualFocus())
    internal var guideFocus by mutableStateOf<GuideFocusRun?>(null)
    val survey = Survey(this)
    var calibration by mutableStateOf<Pair<Star, Star>?>(null)
    var drift by mutableStateOf(listOf<Star>())
    var focusSamples by mutableStateOf(emptyList<FieldSample>())
    var curve by mutableStateOf(listOf<Pair<Int, Double>>())
    var props by mutableStateOf(listOf<Prop>())
    var online by mutableStateOf(false)
    var trying by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var stationMode by mutableStateOf(StationMode())
    init { cfg.deviceChange={ stationMode=StationMode() } }
    internal var periodHint by mutableStateOf<PeriodHint?>(null)
    var periodicReady by mutableStateOf(false)
    @Volatile private var watchingStation:Observatory?=null
    var guiding by mutableStateOf(false)
    var note by mutableStateOf("STRATUM   /   01")
    var history by mutableStateOf(listOf<String>())
    private var connection: Job? = null
    private var task: Job? = null
    internal var mountPress by mutableStateOf<MountPress?>(null)
    private var nudgeJob: Job? = null
    private var guideJob: Job? = null
    @Volatile private var client: Indi? = null
    private val channels = ConcurrentHashMap<String, Channel<File>>()

    init {
        scope.launch {
            refresh()
            updateQueue { Unit }
            val cn =
                mapOf(
                    "M 31" to "仙女座星系",
                    "M 42" to "猎户座大星云",
                    "M 45" to "昴星团",
                    "M 33" to "三角座星系",
                    "M 51" to "涡状星系",
                    "M 1" to "蟹状星云",
                    "M 27" to "哑铃星云",
                    "M 57" to "环状星云",
                    "M 8" to "礁湖星云",
                    "NGC 7000" to "北美洲星云",
                )
            targets =
                app.assets.open("sky.tsv").bufferedReader().useLines { seq ->
                    seq.map {
                            val v = it.split('\t')
                            Target(
                                v[0],
                                v[1].toDouble(),
                                v[2].toDouble(),
                                (cn[v[0]] ?: "") + " " + v[3],
                                v[4].toInt(), v[5].toDoubleOrNull(),
                            )
                        }
                        .toList()
                }
        }
    }

    fun refresh() {
        files =
            dir.listFiles()
                ?.filter { it.isFile && photoName(it.name) }
                ?.map { it to it.lastModified() }
                ?.sortedByDescending { it.second }
                ?.map { it.first }
                .orEmpty()
    }

    internal val reduction=Reduction(this)
    internal val deep=DeepProject(this)
    internal val masterWorker by lazy {DeepProject(this)}
    val journal = Journal(app.filesDir,scope)
    internal val alarms=AlertCenter(this)
    var requestedPage by mutableIntStateOf(-1)

    @Synchronized
    fun log(msg: String) {
        journal.record(msg)
        androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
            note = msg
            history = (listOf(msg) + history).take(60)
        }
    }

    fun queue(change: Steps.() -> Unit) {
        scope.launch {
            updateQueue { db.change() }
        }
    }

    var editOpen by mutableStateOf(false)
    var undoId by mutableLongStateOf(0L)
    var addedId by mutableLongStateOf(0L)
    var activeJob by mutableStateOf("")
    var lastSuccess by mutableLongStateOf(0L)
    internal var queueEditor by mutableStateOf<JobDraft?>(null)
    fun add(tiles: List<Target> = listOf(target), replace: Step? = null, draft:CaptureFields=cfg):Boolean {
        runCatching {
            val rows = tiles.map { draft.draft(it) }
            require(rows.isNotEmpty())
            if (replace == null) queue {
                val id=insertRows(rows).first()
                addedId=id
                undoId=if(rows.size==1)id else 0L
                if(rows.size==1)scope.launch {
                    delay(12000)
                    if(undoId==id)undoId=0L
                }
            }
            else {
                require(replace.done == 0 && !replace.pending)
                val next=rows.single()
                val prev=replace.recipe()
                val meta=prev.values.filterKeys { it in importFields && (next.recipe().light || it !in ekosLimitFields) }
                require(prev["series"].isBlank() || (prev["cycles"]==next.recipe()["cycles"] && replace.priority==next.priority &&
                    listOf("startAt","stopAt","after","before","sunMax","moonMin","moonMax","altFloor").all { next.recipe()[it]==prev[it] })) { "ESL · group" }
                val updated=next.copy(id=replace.id,settings=Recipe(next.recipe().values+meta).pack())
                queue { edit(updated) }
            }
            log(tr("已提交序列", "Submitted") + " × " + rows.size)
        }.onFailure { log("! " + (it.message ?: tr("检查序列参数","Check sequence"))) ;return false }
        return true
    }

    fun connect() {
        val host = cfg["host"].trim()
        val port = cfg["port"].toIntOrNull() ?: return
        if (trying || host.isEmpty()) return
        trying = true
        app.startForegroundService(Intent(app, Session::class.java))
        connection =
            scope.launch {
                while (isActive) {
                    // The property connection never opts in to any BLOB streams.
                    val c = Indi(dir, {}, { _, _, file -> file.delete() })
                    client = c
                    try {
                        log(tr("正在连接 ", "Connecting ") + host)
                        c.connect(host, port)
                        online = true
                        log("INDI  /  " + host)
                        coroutineScope {
                            val ui = launch {
                                var last = System.nanoTime()
                                while (isActive) {
                                    props = c.props.values.sortedBy { it.key }
                                    delay(400)
                                    if (System.nanoTime() - last > 20_000_000_000L) {
                                        last = System.nanoTime()
                                        if (c.probe()) {
                                            repeat(30) {
                                                if (c.lastSeen < last) {
                                                    delay(400)
                                                    props = c.props.values.sortedBy { it.key }
                                                }
                                            }
                                            if (c.lastSeen < last) c.close()
                                        }
                                    }
                                }
                            }
                            try {
                                c.listen()
                            } finally {
                                ui.cancel()
                            }
                        }
                    } catch (e: Exception) {
                        if (isActive) log(tr("断线，任务暂停，重新连接中", "Link lost · paused · retrying"))
                    } finally {
                        if(online && isActive && trying)alarms.raise("INDI",tr("连接中断，请核对设备与曝光","Link lost · check devices and exposures"))
                        c.close()
                        if (client === c) {
                            stationMode=StationMode()
                            dualFocus = DualFocus()
                            focusMemory=null
                            guideDark=null
                            guideDarkInfo=""
                            online = false
                            props = emptyList()
                            stop()
                            calibration = null
                        }
                    }
                    delay(4000)
                }
            }
    }

    fun disconnect() {
        val press = mountPress
        if (press != null) {
            press.release()
            val pending = task
            scope.launch(Dispatchers.Main) {
                pending?.join()
                if (client === press.link) disconnect()
            }
            return
        }
        connection?.cancel()
        stop()
        if(external && !guiding)phd.detach()
        client?.close()
        online = false
        trying = false
        props = emptyList()
        app.stopService(Intent(app, Session::class.java))
        log(tr("已断开", "Disconnected"))
    }

    internal fun conn() = requireNotNull(client?.takeIf { it.live }) { "INDI" }

    internal fun prop(d: String, n: String) = requireNotNull(conn().props["$d/$n"]) { "$d / $n" }

    fun get(d: String, n: String) = props.firstOrNull { it.device == d && it.name == n }

    fun write(d: String, n: String, vararg args: Pair<String, String>) {
        if(d==guider && n in setOf(guidePrefix+"_FRAME",guidePrefix+"_BINNING")){
            if(guiding || busy)return
            calibration=null
            guideInfo=""
        }
        scope.launch {
            runCatching { conn().set(d, n, *args) }.onFailure { log(it.message ?: "INDI") }
        }
    }

    val phd = PhdGuide(this)
    val external get() = cfg["engine"]=="PHD2"
    private val internalGuide = InternalGuide(this)
    val engine:GuideEngine get()=if(external) phd else internalGuide

    internal suspend fun endLocal() {
        stopGuide()
        guideJob?.join()
    }

    private var ditherStep = 0
    internal fun localDither(amount: Double) {
        ditherStep = (ditherStep + 1) % 25
        ditherTarget = spiralTarget(ditherStep, amount)
        stable = 0
    }

    fun stopGuide() {
        if(external)return
        guideJob?.cancel()
        guiding = false
    }

    fun stop() {
        mountPress?.release()
        task?.cancel()
        if (task?.isCompleted == true) busy = false
        stopGuide()
    }

    val head get() = cfg.yes("guideHead") && !external
    val guider get() = if(head) cam else cfg["guide"]
    val guidePrefix get()=if(head)"GUIDER" else "CCD"
    var guideScale by mutableDoubleStateOf(0.0)
    var guideRisk by mutableIntStateOf(0)
    @Volatile internal var guideSpike = false
    @Volatile internal var jobGuideLimits:GuideLimits?=null
    var guideDarkInfo by mutableStateOf("")
    private data class DarkKey(val device:String,val prefix:String,val seconds:Double,
                               val geometry:List<Map<String,String>?>)
    private data class GuideDark(val key:DarkKey,val w:Int,val h:Int,val data:FloatArray)
    @Volatile private var guideDark:GuideDark?=null
    private fun darkKey(seconds:Double):DarkKey {
        val values=conn().props
        val controls=listOf("GAIN","OFFSET","ISO").associateWith { key->
            val p=values["$guider/${guidePrefix}_$key"]?:sensitivityProp(guider,key.lowercase(),values::get)
            p?.sensitivityValue(key.lowercase())?:p?.fields?.toString().orEmpty()
        }
        return DarkKey(guider,guidePrefix,seconds,geometry()+listOf(controls))
    }

    // Multi-frame Blink viewer state
    internal var blinkList by mutableStateOf(listOf<Photo>())
    internal var blinkIndex by mutableIntStateOf(0)
    internal var blinkPlaying by mutableStateOf(false)

    internal fun startBlink(items: List<Photo>) {
        if (items.size < 2) return
        blinkList = items
        blinkIndex = 0
        blinkPlaying = true
        val p = items[0]
        run("BLINK") { show(photos.open(p), p) }
    }

    fun stepBlink(delta: Int) {
        val list = blinkList
        if (list.size < 2 || busy) return
        blinkIndex = (blinkIndex + delta).mod(list.size)
        val p = list[blinkIndex]
        scope.launch {
            runCatching { show(photos.open(p), p) }
        }
    }

    fun stopBlink() {
        blinkPlaying = false
        blinkList = emptyList()
        blinkIndex = 0
    }

    suspend fun captureGuideDark() {
        check(!guiding && guideAvailable(cam,guider,head,external))
        val seconds = cfg.num("guideExp").also { require(it in .01..30.0) { "0.01–30 s" } }
        val control=conn()
        val key=darkKey(seconds)
        val type=prop(key.device,key.prefix+"_FRAME_TYPE")
        val original=type.fields.keys.singleOrNull {type.on(it)}
        require(!type.writeOnly && original!=null && "FRAME_DARK" in type.fields) {
            tr("无法确认导星暗场模式","Cannot verify guide dark mode")
        }
        val frames = mutableListOf<Frame>()
        try {
            applyChecked(key.device,Setting(type.name,mapOf("FRAME_DARK" to "On")),8000)
            repeat(5) { idx ->
                check(control===conn() && darkKey(seconds)==key) { "Guide geometry" }
                log(tr("导星暗场 ", "Guide dark ") + "${idx + 1}/5")
                val f=requireNotNull(shoot(seconds,key.device,keep=false,guideDark=true))
                if(frames.isNotEmpty())check(f.w==frames[0].w && f.h==frames[0].h) { "DARK SIZE" }
                frames+=f
            }
        } finally {
            if(original!="FRAME_DARK")withContext(NonCancellable) {
                check(control===conn()) { "Guide connection" }
                applyChecked(key.device,Setting(type.name,mapOf(original to "On")),8000)
            }
        }
        val w = frames[0].w; val h = frames[0].h; val n = w * h
        val median = FloatArray(n)
        val buf = FloatArray(frames.size)
        for (i in 0 until n) {
            for (k in frames.indices) buf[k] = frames[k].data[4 + i]
            buf.sort()
            median[i] = buf[buf.size / 2]
        }
        currentCoroutineContext().ensureActive()
        check(control===conn() && darkKey(seconds)==key) { "Guide geometry" }
        guideDark=GuideDark(key,w,h,median)
        guideDarkInfo = "${w}×${h} · ${seconds.f(2)}s"
        log(tr("导星暗场已生效 ", "Guide dark active ") + guideDarkInfo)
    }

    fun clearGuideDark() {
        guideDark=null;guideDarkInfo=""
        log(tr("已清除导星暗场", "Guide dark cleared"))
    }

    private fun subtractGuideDark(frame:Frame,seconds:Double):Frame {
        val master=guideDark ?: return frame
        if(master.key!=darkKey(seconds) || frame.w!=master.w || frame.h!=master.h) {
            clearGuideDark()
            return frame
        }
        val dark=master.data
        val n = frame.w * frame.h
        val out = frame.data.copyOf()
        for (i in 0 until n) out[4 + i] = max(0f, out[4 + i] - dark[i])
        return Frame(out, frame.source)
    }

    internal fun startGuideFocus(loop: Boolean) {
        if (busy || guideFocusBlock() != null) return
        val session = GuideFocusRun(guider, head, cfg.num("guideExp"), loop)
        guideFocus = session
        run(tr("导星镜对焦", "Guide focus")) {
            try {
                val control = conn()
                val device = session.device
                val upload = control.props["$device/UPLOAD_MODE"]
                val original = upload?.fields?.keys?.singleOrNull { upload.on(it) }
                val channel = exposureChannel(session.head, guideFrame = true, guideDark = false)
                val stream = imageLink(control, device, blob = channel.blob)
                try {
                    session.acquire {
                        withTimeout((session.seconds * 1000).toLong() + 20000) {
                            check(control === conn() && device == guider && head == session.head &&
                                !guiding && !phd.connected && (head || device != cam)) { "Guide camera changed" }
                            val raw = requireNotNull(shoot(session.seconds, device, keep = false,
                                guideStream = stream, guideFrame = true))
                            subtractGuideDark(raw, session.seconds)
                        }
                    }
                } finally {
                    stream.close()
                    if (original != null && original != "UPLOAD_CLIENT" && client === control &&
                        control.live && control.props["$device/UPLOAD_MODE"]?.on("UPLOAD_CLIENT") == true) {
                        withContext(NonCancellable) {
                            control.setAndAwait(upload, 3500, original to "On")
                        }
                    }
                }
                log(tr("导星镜对焦结束", "Guide focus complete") + " × " + (session.reading?.number ?: 0))
            } finally {
                session.finish()
            }
        }
    }

    private fun patchFitsMeta(file: File, seconds: Double, meta:ExposureMetadata) {
        if (!file.name.endsWith(".fits", true) || file.name.endsWith(".fits.fz", true)) return
        val keys = mutableListOf<String>()
        val vals = mutableListOf<String>()
        fun add(k: String, v: String) { if (v.isNotBlank()) { keys += k; vals += v } }
        add("OBJECT", target.name)
        add("EXPTIME", seconds.f(4))
        add("IMAGETYP",meta.frame)
        add("SWCREATE", "STRATUM")
        meta.filter?.let { add("FILTER", "F$it") }
        meta.focal?.let { add("FOCALLEN", it.f(2)) }
        add("OBJCTRA", fitsAngle(target.ra,true))
        add("OBJCTDEC", fitsAngle(target.dec,false))
        add("OFFSET",meta.offset)
        cfg["lat"].toDoubleOrNull()?.let { add("SITELAT", it.f(6)) }
        cfg["lon"].toDoubleOrNull()?.let { add("SITELONG", it.f(6)) }
        get(mount, "TELESCOPE_PIER_SIDE")?.let { p ->
            when {
                p.on("PIER_WEST") -> add("PIERSIDE", "WEST")
                p.on("PIER_EAST") -> add("PIERSIDE", "EAST")
            }
        }
        get(cfg["rotator"], "ABS_ROTATOR_ANGLE")?.fields?.get("ANGLE")?.toDoubleOrNull()?.let {
            add("ROTATANG", it.f(2))
        }
        runCatching { Native.patchFitsHeader(file.path, keys.toTypedArray(), vals.toTypedArray()) }
    }

    // Never send cleanup to a replacement connection. An unchanged revision
    // can mean the exposure was sent but Busy has not arrived yet.
    private class PairRun(val link:Indi,val main:Prop,val other:Prop) {
        val sent=ConcurrentHashMap.newKeySet<String>()
        val issued=ConcurrentHashMap.newKeySet<String>()
        @Synchronized fun abort(p:Prop):Boolean {
            if(p.device in sent)return true
            if(!link.tryStop(p.device,"CCD_ABORT_EXPOSURE"))return false
            sent.add(p.device)
            return true
        }
    }
    @Volatile private var activePair:PairRun?=null

    private fun auxiliaryStops()=buildList {
        if(!external)add(guider to (guidePrefix+"_ABORT_EXPOSURE"))
        add(cfg["focus"] to "FOCUS_ABORT_MOTION")
        add(cfg["rotator"] to "ROTATOR_ABORT_MOTION")
    }.filter { it.first.isNotBlank() && it != (cam to "CCD_ABORT_EXPOSURE") }.distinct()

    fun abort() {
        val link=client
        val pair=activePair
        val primary=cam
        val axes=auxiliaryStops() + (mount to "TELESCOPE_ABORT_MOTION")
        stop()
        if (external && phd.connected) scope.launch { runCatching { phd.stop() } }
        if(link!=null)scope.launch {
            if(pair!=null && pair.link===link){
                pair.abort(pair.main)
                pair.abort(pair.other)
            }else link.tryStop(primary,"CCD_ABORT_EXPOSURE")
            for((d,n) in axes)link.tryStop(d,n)
        }
    }

    internal fun runNudge(label: String, block: suspend Rig.() -> Unit) {
        if (busy) return
        run(label, block)
        nudgeJob = task
    }

    internal fun stopMount() {
        val press = mountPress
        press?.release()
        nudgeJob?.cancel()
        val link = press?.link ?: client ?: return
        val device = press?.device ?: mount
        scope.launch {
            if (!link.abortMount(device)) {
                val message = tr("赤道仪停止未确认，请立即检查设备", "Mount stop unconfirmed. Check hardware now.")
                alarms.raise("MOUNT", message)
                log("! $message")
            } else log(tr("赤道仪已停止手动运动", "Manual motion stopped"))
        }
    }

    fun run(label: String, block: suspend Rig.() -> Unit) {
        if (busy) return
        busy = true
        val press = mountPress
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                log(label)
                block(this@Rig)
            } catch (e: TimeoutCancellationException) {
                alarms.raise(label,tr("超时，已暂停", "Timeout · paused"))
                log(tr("超时，已暂停", "Timeout · paused"))
            } catch (e: CancellationException) {
                log(if(phd.needsReview)tr("已暂停 · PHD2 停止未确认，请核对主机","Paused · verify PHD2 on host")
                    else tr("已暂停，请核对设备", "Paused · check devices"))
            } catch (e: Exception) {
                val error=e.message?:e.javaClass.simpleName
                alarms.raise(if("WEATHER" in error)"WEATHER" else label,error)
                log("!  " + error)
            } finally {
                if (
                    label == "PA" &&
                        pa.count < 3 &&
                        pa.status.isNotEmpty() &&
                        note.startsWith("!")
                )
                    pa.status = tr("已暂停", "Paused") + "   " + pa.count + " / 3"
            }
        }
        task = job
        // A cancellation before dispatch skips the body, including its finally.
        job.invokeOnCompletion {
            if (task === job) {
                if (press != null && mountPress === press) mountPress = null
                busy = false
            }
        }
        job.start()
    }

    suspend fun command(
        d: String,
        n: String,
        vararg args: Pair<String, String>,
        timeout: Long = 90000,
    ): Prop {
        currentCoroutineContext().ensureActive()
        val link = conn()
        val p = requireNotNull(link.props["$d/$n"]) { "$d / $n" }
        require(p.state != "Busy") { "$n BUSY" }
        if (n == "GUIDER_EXPOSURE" || n == "TELESCOPE_TIMED_GUIDE_WE" || n == "TELESCOPE_TIMED_GUIDE_NS" ||
            n == "CCD_TRANSFER_FORMAT" || n == "CCD_CAPTURE_FORMAT" || n == "CCD_COMPRESSION" ||
            (n == "CCD_EXPOSURE" && d == cfg["guide"])) {
            return link.setAndAwait(p,timeout,*args)
        }
        link.set(d, n, *args)
        return withTimeout(timeout) {
            var r = prop(d, n)
            while (r.rev == p.rev || r.state == "Busy") {
                delay(150)
                r = prop(d, n)
            }
            check(r.state != "Alert") { "$n ALERT" }
            r
        }
    }

    internal var viewKey31 by mutableStateOf("")
    internal var viewInfo by mutableStateOf<Details?>(null)
    fun show(f:File)=show(f,Photo(f.name,f.lastModified(),f.length()))
    internal fun show(f: File, photo:Photo) {
        viewKey31=""
        viewInfo=runCatching {details(photo,f)}.getOrNull()
        photos.trim()
        val start = System.nanoTime()
        val frame = try { Frame.load(f) } catch(e:IllegalArgumentException) {
            selected=f
            image=null
            solution=null
            blindResult=null
            error(tr("原片已保留，可从图库导出。无法解码 ","Original retained for export. Cannot decode ")+f.extension)
        }
        val read = System.nanoTime()
        frame.stars
        lastTransfer += " readStatsMs=${(read-start)/1000000} starsMs=${(System.nanoTime()-read)/1000000}"
        selected = f
        solution = null
        blindResult = null
        image = frame
        viewKey31=photo.key31()
    }

    val cam
        get() = cfg["cam"]

    val mount
        get() = cfg["mount"]

    private suspend fun imageLink(control: Indi, dev: String, ch: Channel<File>? = null, raf: Boolean = false, blob:String="CCD1"): Indi {
        val channelKey="$dev/$blob"
        val link = Indi(dir, {}, { source, key, file ->
            if (source != dev || key != blob) file.delete()
            else if ((ch ?: channels[channelKey])?.trySend(file)?.isSuccess != true) {
                if (ch == null) file.delete() else refresh()
            }
        })
        try {
            if (raf) link.onPreview = { bytes -> scope.launch(Dispatchers.Default) {
                val bitmap = runCatching { quickBitmap(bytes) }.getOrNull()
                synchronized(channels) {
                    if (bitmap != null && channels[channelKey] === ch && link.live) quick = bitmap
                }
            } }
            link.connectImage(control, dev, blob)
            scope.launch {
                try {
                    link.listen(images = true)
                } catch (e: Exception) {
                    if (link.live) (ch ?: channels[channelKey])?.close(IOException("$blob / " + e.message,e))
                } finally {
                    link.close()
                }
            }
            withTimeout(8000) {
                while (link.props[channelKey] == null) {
                    check(link.live && control.live) { "$blob link" }
                    delay(30)
                }
            }
            return link
        } catch (e: Exception) {
            link.close()
            throw e
        }
    }

    // Only touch a known, writable FITS compression switch on a large integer frame.
    private fun canCompress(control: Indi, dev: String): Boolean {
        fun property(name: String) = control.props["$dev/$name"]
        val option = property("CCD_COMPRESSION") ?: return false
        val bits = property("CCD_INFO")?.fields?.get("CCD_BITSPERPIXEL")?.toDoubleOrNull()
        val frame = property("CCD_FRAME")?.fields ?: return false
        val w = frame["WIDTH"]?.toDoubleOrNull() ?: return false
        val h = frame["HEIGHT"]?.toDoubleOrNull() ?: return false
        return option.writable && option.on("INDI_DISABLED") && "INDI_ENABLED" in option.fields &&
            property("CCD_TRANSFER_FORMAT")?.on("FORMAT_FITS") == true &&
            (bits == 8.0 || bits == 16.0) && w*h >= 20000000
    }

    var quick by mutableStateOf<android.graphics.Bitmap?>(null)
    @Volatile var firstDrawNs = 0L
    @Volatile var rawDrawNs = 0L
    @Volatile var lastTransfer = ""

    suspend fun shoot(
        seconds: Double,
        dev: String = cam,
        keep: Boolean = true,
        mode: String = "CLIENT",
        stamp: ((File) -> Unit)? = null,
        guideStream: Indi? = null,
        guideFrame: Boolean = false,
        sensitivity: Recipe? = null,
        guideDark:Boolean=false,
        planStep:Step?=null,
        abortOnDrift:Boolean=false,
        beforeExposure:(()->Unit)?=null,
        format:String=planStep?.recipe()?.format(cfg)?:cfg["captureFormat"],
    ): Frame? {
        require(seconds in .001..86400.0)
        if(keep && !guideFrame)cfg["lastExp"]=java.math.BigDecimal.valueOf(seconds).stripTrailingZeros().toPlainString()
        require(!guideDark || (!keep && dev==guider))
        val channel=exposureChannel(head,guideFrame,guideDark)
        val second=channel==ExposureChannel.HEAD
        val blob=channel.blob
        val channelKey="$dev/$blob"
        val upload = conn().props["$dev/UPLOAD_MODE"]
        require(mode in setOf("CLIENT", "BOTH", "LOCAL"))
        require(mode != "LOCAL" || upload != null) { "UPLOAD_LOCAL" }
        val use =
            if (mode == "BOTH" && upload?.fields?.containsKey("UPLOAD_BOTH") != true) "CLIENT"
            else mode
        if (use != mode) log(tr("仅保存到本机", "Client storage only"))
        if (use != "LOCAL")
            require(dir.usableSpace > 128L * 1024 * 1024) { tr("存储不足", "Low storage") }
        val folder = if (keep && use != "LOCAL") photos.tree else null
        if (folder != null) try {
            photos.checkFolder(folder)
        } catch (e: Exception) {
            error(tr("无法写入图片目录，请重新选择", "Photo folder unavailable. Select it again."))
        }
        if (upload != null && !upload.on("UPLOAD_$use")) {
            check(command(dev, "UPLOAD_MODE", "UPLOAD_$use" to "On").on("UPLOAD_$use")) {
                "UPLOAD_MODE"
            }
        }
        val activeUpload = conn().props["$dev/UPLOAD_MODE"]
        if(second || (dev==cam && head && guiding)) {
            require(format=="FITS" && mode=="CLIENT" && (activeUpload==null || activeUpload.on("UPLOAD_CLIENT"))) { "CCD2 · FITS + UPLOAD_CLIENT" }
        }
        val local = use == "LOCAL"
        require(!local || upload != null)
        val ch = Channel<File>(1)
        var images: Indi? = null
        val main = dev==cam && !guideFrame && !guideDark
        val caps = CameraCapabilities(dev,conn().props["$dev/CCD_CAPTURE_FORMAT"],conn().props["$dev/CCD_TRANSFER_FORMAT"])
        check(channels.putIfAbsent(channelKey, ch) == null)
        val native = main && caps.preferRaw(format)
        val original = mutableListOf<Triple<Indi,String,String>>()
        var restore: Indi? = null
        try {
            val control = conn()
            if (main) {
                firstDrawNs = 0L
                quick = null
                suspend fun select(p: Prop, key: String) {
                    if (p.on(key)) return
                    val old = p.fields.keys.singleOrNull { p.on(it) }
                    require(old != null && p.writable && key in p.fields) { p.name + " / " + key }
                    original.add(Triple(control,p.name,old))
                    check(command(dev,p.name,key to "On",timeout=8000).on(key)) { p.name }
                }
                if (!native) {
                    control.props["$dev/CCD_TRANSFER_FORMAT"]?.let {
                        if ("FORMAT_FITS" in it.fields) select(it,"FORMAT_FITS")
                        else check(format!="FITS") { "FITS" }
                    }
                } else {
                control.props["$dev/CCD_CAPTURE_FORMAT"]?.let {
                    select(it,(planStep?.recipe()?:Recipe(emptyMap())).rawSwitch(it))
                }
                select(prop(dev,"CCD_TRANSFER_FORMAT"),"FORMAT_NATIVE")
                if (!local) control.props["$dev/CCD_COMPRESSION"]?.takeIf { it.on("INDI_ENABLED") && it.writable }
                    ?.let { select(it,"INDI_DISABLED") }
            }
            }
            if (!(head && guiding) && !native && keep && !local && dev == cam && cfg.yes("fastFits") && canCompress(control,dev)) {
                restore = control
                check(command(dev,"CCD_COMPRESSION","INDI_ENABLED" to "On",timeout=8000).on("INDI_ENABLED")) {
                    tr("压缩未开启，请关掉大图压缩","Compression unavailable, disable fast FITS")
                }
            }
            if (guideStream != null) {
                check(!keep && !local && guideStream.live && dev == guider) { "Guide stream" }
            } else if (!local) images = imageLink(control, dev, ch, native && keep && cfg.yes("quick"),blob)
            val timeout = (seconds * 1000).toLong() + 90000
            if(main && keep && external && guiding) {
                phd.settle()
                check(control===conn() && prop(dev,"CCD_EXPOSURE").state !in listOf("Busy","Alert"))
            }
            // Format changes and long settling waits can invalidate the earlier readback.
            if(main && sensitivity!=null)sensitivityChange(sensitivity,control.props,dev)?.let { setting ->
                check(control===conn() && setting.matches(prop(dev,setting.property))) {
                    tr("曝光前感光度已改变","Sensitivity changed before exposure")+" · "+setting.property
                }
            }
            val exposure=channel.property
            val field=if(second) prop(dev,exposure).fields.keys.single() else "CCD_EXPOSURE_VALUE"
            if(guideFrame || guideDark)checkGuideType(control.props["$dev/${guidePrefix}_FRAME_TYPE"],guideDark)
            if(main && planStep!=null) {
                check(control===conn() && dev==cam)
                verifiedSlot(planStep.filter,control.props[cfg["wheel"]+"/FILTER_SLOT"])
            }
            val meta=if(main && keep)exposureMetadata(planStep,control.props["$dev/CCD_FRAME_TYPE"],
                control.props[cfg["wheel"]+"/FILTER_SLOT"],cfg[OpticalPath.MAIN.focal]).copy(offset=sensitivityProp(dev,"offset",control.props::get)?.sensitivityValue("offset").orEmpty()) else null
            val context31=if(meta!=null)archive.captureInfo(planStep) else null
            suspend fun expose():Prop {
                val other=planStep?.let {pairedDevice(it)}
                beforeExposure?.invoke()
                check(control===conn())
                if(other==null)return command(dev,exposure,field to seconds.toString(),timeout=timeout)
                check(main&&keep&&!abortOnDrift)
                val pair=PairRun(control,prop(dev,exposure),prop(other,"CCD_EXPOSURE"))
                activePair=pair
                return try{
                    coroutineScope {
                        val primary=async(start=CoroutineStart.UNDISPATCHED){
                            ensureActive()
                            pair.issued.add(dev)
                            control.setAndAwait(pair.main,timeout,field to seconds.toString()).also {
                                check(it.state=="Ok"){"Ⅱ · $dev"}
                            }
                        }
                        ensureActive()
                        pair.issued.add(other)
                        val companion=control.setAndAwait(pair.other,timeout,"CCD_EXPOSURE_VALUE" to seconds.toString())
                        check(companion.state=="Ok"){"Ⅱ · $other"}
                        primary.await()
                    }
                }catch(t:Throwable){
                    withContext(NonCancellable) {
                        for(p in listOf(pair.main,pair.other)){
                            val now=control.props[p.key]
                            if(p.device in pair.issued && (now==null || now.rev==p.rev || now.state=="Busy")){
                                if(!pair.abort(p))log(tr("中止未发出，请核对 ","Abort not sent, check ")+p.device)
                            }
                        }
                    }
                    throw t
                }finally{activePair=null}
            }
            val p=if(abortOnDrift && main && keep) {
                val startRisk=guideRisk
                monitorExposure({
                    val bad=guideSpike || jobGuideLimits?.exceeded==true || (external && (!phd.ready || guideRisk-startRisk>=3))
                    if(bad && control.props["$dev/$exposure"]?.state=="Busy") {
                        control.set(dev,"CCD_ABORT_EXPOSURE","ABORT" to "On")
                        true
                    } else false
                }) { expose() }
            } else expose()
            if (local) {
                check(p.state == "Ok")
                return null
            }
            val file = withTimeout(90000) { ch.receive() }
            return try {
                if (dev == cam) lastTransfer = images?.transfer.orEmpty()
                if (native && !file.isRaw()) {
                    if(keep) refresh()
                    error(tr("驱动未返回 RAW", "Driver did not return RAW"))
                }
                stamp?.invoke(file)
                if (keep) {
                    val stamp =
                        java.text
                            .SimpleDateFormat("yyyyMMdd_HHmmss_SSS", java.util.Locale.US)
                            .format(java.util.Date())
                    val name = target.name.filter { it.isLetterOrDigit() }.take(20)
                    val suffix = if (file.isRaw()) "."+file.extension else if (file.name.endsWith(".fits.fz")) ".fits.fz" else ".fits"
                    val stored = File(dir, stamp + "_" + name + "_" + seconds + "s" + suffix)
                    val original = if (!stored.exists() && file.renameTo(stored)) stored else file
                    if(meta!=null)patchFitsMeta(original,seconds,meta)
                    val final = try {
                        if (folder != null) photos.save(original, folder) else original
                    } catch (e: Exception) {
                        error(tr("目录写入失败，原片保留在应用图库", "Folder write failed. Original kept in app gallery."))
                    } finally {
                        refresh()
                    }
                    if(meta!=null)deep.record(final.name,target.name,meta.frame,seconds,meta.filter?.toString().orEmpty(),if(planStep==null)"" else "! REVIEW",offset=meta.offset,context=context31?.put("bytes",final.length())?.put("key",if(folder==null) Photo(final.name,final.lastModified(),final.length()).key31() else photos.savedId))
                    if(planStep!=null && meta!=null)deep.review(planStep.id,final.name)
                    show(final)
                    image
                } else Frame.load(file)
            } finally {
                if (!keep) file.delete()
            }
        } finally {
            images?.close()
            synchronized(channels) { channels.remove(channelKey, ch) }
            ch.close()
            if (main) quick = null
            if (original.isNotEmpty()) withContext(NonCancellable) {
                for ((link,n,k) in original.asReversed()) runCatching {
                    check(client === link && link.live)
                    check(command(dev,n,k to "On",timeout=3500).on(k))
                }.onFailure { log(tr("请核对相机设置 ", "Check camera setting ") + n) }
            }
            if (restore != null) withContext(NonCancellable) {
                runCatching {
                    check(client === restore && restore.live)
                    check(command(dev, "CCD_COMPRESSION", "INDI_DISABLED" to "On", timeout=3500).on("INDI_DISABLED"))
                }.onFailure { log(tr("请核对相机压缩状态", "Verify camera compression state")) }
            }
        }
    }

    var focusNote by mutableStateOf("")
    var verifiedHfr by mutableStateOf<Double?>(null)
    private data class FocusMemory(val id:String,val position:Int,val temp:Double?)
    private var focusMemory:FocusMemory?=null
    suspend fun focus() {
        val d=cfg["focus"]
        val n="ABS_FOCUS_POSITION"
        val k="FOCUS_ABSOLUTE_POSITION"
        val link=conn()
        val motor=prop(d,n)
        val start=motor.fields.getValue(k).toDouble().roundToInt()
        val delta=cfg["step"].toInt()
        val slack=cfg["slack"].toIntOrNull()?:0
        require(delta in 1..(start/3) && slack>=0)
        val binding=listOf(d,cam,cfg["wheel"],get(cfg["wheel"],"FILTER_SLOT")?.fields).joinToString("/")
        val last=focusMemory?.takeIf {it.id==binding}
        val center=predictedFocus(start,delta,last?.position,last?.temp,focusTemperature(),cfg.optional("focusSlope"))
        val spec=motor.numbers[k]?:NumberSpec()
        fun valid(x:Long)=x in 0L..Int.MAX_VALUE.toLong()&&spec.accepts(x.toString())
        val origin=if(valid(center-3L*delta-slack)&&valid(center+3L*delta))center else start
        require(valid(origin-3L*delta-slack)&&valid(origin+3L*delta)){"AF · range / backlash"}
        suspend fun move(x:Int){
            check(conn()===link && valid(x.toLong())){"AF · range"}
            assertWeather()
            val actual=command(d,n,k to x.toString()).fields.getValue(k).toDouble()
            check(abs(actual-x)<2){"AF · readback"}
        }
        suspend fun approach(x:Int){
            if(slack>0){require(valid(x.toLong()-slack));move(x-slack)}
            move(x)
        }
        suspend fun measure(x:Int,save:Boolean):Double {
            delay(400)
            assertWeather()
            val frame=lightShot(cfg.num("afExp"))
            val used=frame.focusStars()
            if(used.size<3)return Double.NaN
            val h=used.map {it.hfr}.median()
            if(save){
                focusSamples=(focusSamples+FieldSample(x,fieldCells(frame.w,frame.h,used))).sortedBy {it.position}
                curve=(curve+(x to h)).sortedBy {it.first}
                log("HFR  "+h.f()+" px   /   "+x)
            }
            return h
        }
        verifiedHfr=null
        focusNote=""
        try{
            var step=delta
            for(attempt in 0..1){
                curve=emptyList();focusSamples=emptyList()
                for(i in -3..3){
                    val x=origin+i*step
                    if(i==-3)approach(x) else move(x)
                    if(!measure(x,true).isFinite()&&!measure(x,true).isFinite())break
                }
                if(curve.size==7)for(i in 1..2){
                    val best=curve.minBy {it.second}
                    val x=when(best){curve.first()->best.first.toLong()-step;curve.last()->best.first.toLong()+step;else->break}
                    if(!valid(x-slack)||!valid(x))break
                    approach(x.toInt())
                    if(!measure(x.toInt(),true).isFinite())break
                }
                val advice=if(curve.size>=7)adviseFocus(curve,step) else null
                val fit=advice?.fit
                if(fit!=null){
                    approach(fit.position)
                    val h=measure(fit.position,false)
                    if(advice.verified(h)){
                        verifiedHfr=h
                        focusMemory=FocusMemory(binding,fit.position,focusTemperature())
                        focusNote="AF  /  "+fit.position+"   R² "+fit.r2.f(2)+"  HFR "+h.f()+" px · "+tr("验焦通过","Verified")+
                            tr(" · 建议步长 "," · Suggested step ")+advice.suggested
                        log(focusNote)
                        return
                    }
                }
                val next=advice?.suggested?:max(1,step/2)
                if(valid(origin-3L*next-slack)&&valid(origin+3L*next))step=next
                focusNote=tr("! 对焦曲线或验焦不合格","! Focus curve or verification failed")+" · ★ / R² · "+step
                log(focusNote)
            }
            error(focusNote)
        }catch(e:Exception){
            if(e !is CancellationException && runCatching {link===conn() && prop(d,n).state=="Ok"}.getOrDefault(false)){
                runCatching {move(start)}.onFailure {log("! AF · "+tr("未确认复位","Restore unconfirmed"))}
            }
            throw e
        }
    }

    private val coord = "EQUATORIAL_EOD_COORD"

    fun position(): Target {
        val p = prop(mount, coord)
        check(p.state != "Busy" && p.state != "Alert")
        return Target(
            "INDI",
            p.fields.getValue("RA").toDouble() * 15,
            p.fields.getValue("DEC").toDouble(),
        )
    }

    private val lat
        get() = cfg.num("lat").also { require(it in -90.0..90.0) }

    private val lon
        get() = cfg.num("lon").also { require(it in -180.0..180.0) }

    suspend fun slew(t: Target) = slewOfDate(t.date())

    internal suspend fun slewOfDate(u: Target) {
        assertWeather()
        checkSun(u)
        cfg.limits().reject(u,System.currentTimeMillis())?.let { error(it) }
        check(conn().props["$mount/TELESCOPE_PARK"]?.on("PARK") != true) {
            tr("请先解除停放", "Unpark first")
        }
        if (!prop(mount, "ON_COORD_SET").on("TRACK"))
            command(mount, "ON_COORD_SET", "TRACK" to "On")
        command(
            mount,
            coord,
            "RA" to (u.ra / 15).toString(),
            "DEC" to u.dec.toString(),
            timeout = 240000,
        )
        delay(1500)
        val now = position()
        check(hypot((now.ra - u.ra).wrap() * cos(u.dec * rad), now.dec - u.dec) < 0.3) { "GoTo ?" }
    }

    suspend fun resolve(hint: Target): Solution {
        solution = null
        blindResult = null
        try {
            return nearby(hint)
        } catch (e: IllegalArgumentException) {
            if (!cfg.yes("fallback") || indexes.ready.isEmpty()) throw e
            return blindSolve()
        }
    }

    private fun nearby(hint: Target): Solution {
        require(cfg.num("scale") in 0.01..120.0) { "SCALE" }
        val f = requireNotNull(image) { "FITS" }
        val scale = f.data[3].toDouble().takeIf { it > 0 } ?: cfg.num("scale")
        val radius = hypot(f.w.toDouble(), f.h.toDouble()) * scale * f.bin * .85 / 3600
        require(radius in 0.01..20.0) { "FOV" }
        val refs = reference(app.assets.open("guide.bin"), hint, radius)
        val s = solve(f, hint, refs, scale)
        solution = s
        log("WCS  " + s.center.ra.f(4) + "°   " + s.center.dec.f(4) + "°")
        return s
    }

    suspend fun center(t: Target,guard:()->Unit={}) {
        val tolDeg = (cfg.optional("alignTol")?.coerceIn(5.0, 300.0) ?: 60.0) / 3600.0
        repeat(5) { i ->
            var retries=if(cfg.yes("retrySolve"))2 else 0
            var solved:Solution?=null
            while(solved==null) {
                guard()
                image=lightShot(cfg.num("alignExp"))
                selected=null
                try {solved=resolve(t)}catch(e:IllegalArgumentException){
                    if(retries--<=0)throw e
                    log(tr("未匹配到星场，重新拍摄解算","No plate match · retrying")+" · "+e.message)
                    delay(1500)
                }
            }
            val c=solved.center
            val dr = (t.ra - c.ra).wrap()
            val dd = t.dec - c.dec
            if (hypot(dr * cos(t.dec * rad), dd) < tolDeg) return
            check(i < 4 && abs(dr) < 3 && abs(dd) < 3) { "WCS Δ" }
            val here = position().date(back = true)
            slew(t.copy(ra = (here.ra + dr).mod(360.0), dec = here.dec + dd))
        }
    }

    var guideInfo by mutableStateOf("")
    var guideCycle by mutableLongStateOf(0L)
    private var previousGuideStart=0L
    private var calibratedGeometry:List<Map<String,String>?>?=null
    private fun geometry()=listOf("FRAME","BINNING").map { conn().props["$guider/${guidePrefix}_$it"]?.fields }
    private fun guidePixelScale(binFactor:Double):Double {
            val info=conn().props["$guider/${guidePrefix}_INFO"]?.fields
            val px=cfg["guidePixelSize"].positive() ?: info?.get("CCD_PIXEL_SIZE").positive()
            val focal=cfg["guideFocal"].positive() ?: OpticalPath.GUIDE.binding(props,if(head)"" else guider,mount)?.focal
            val bin=geometry().last()
            val bx=bin?.get("HOR_BIN").positive()?:1.0
            val by=bin?.get("VER_BIN").positive()?:1.0
            return if(focal!=null && px!=null && bx==by) 206.265*px*bx*binFactor/focal else 0.0
    }
    private suspend fun guideStars(stream: Indi? = null): List<Star> {
        val seconds = cfg.num("guideExp")
        // Do not apply a pulse computed from a frame stalled in transit.
        return withTimeout((1000 * seconds).toLong() + 15000) {
            val start=System.nanoTime()
            val rawFrame = shoot(seconds, guider, false, guideStream = stream, guideFrame = true)!!
            val frame = subtractGuideDark(rawFrame,seconds)
            guideScale=guidePixelScale(frame.bin)
            if(stream!=null){
                if(previousGuideStart>0) guideCycle=(start-previousGuideStart)/1000000
                previousGuideStart=start
                guideInfo="${frame.w} × ${frame.h}  ·  ${((System.nanoTime()-start)/1000000)} ms"
            }
            frame.stars
        }
    }

    private suspend fun pulse(ew: Boolean, ms: Int) {
        if (ms == 0) return
        require(abs(ms) <= 5000)
        val axis = if (ew) "WE" else "NS"
        val dir =
            if (ew) {
                if (ms > 0) "E" else "W"
            } else if (ms > 0) "N" else "S"
        command(
            mount,
            "TELESCOPE_TIMED_GUIDE_" + axis,
            "TIMED_GUIDE_" + dir to abs(ms).toString(),
            timeout = 15000,
        )
    }

    suspend fun calibrate() {
        require(head || guider != cam)
        val ms = cfg["pulse"].toInt()
        require(ms in 50..5000)
        suspend fun axis(ew: Boolean): Star {
            val ref = guideStars()
            pulse(ew, ms)
            val p = guideStars()
            pulse(ew, -ms)
            val s = shift(ref, p)
            require(s.len in 1.0..20.0) { "Δ px  " + s.len.f() }
            return Star(s.x / ms, s.y / ms)
        }
        val before=geometry()
        val a = axis(true)
        val b = axis(false)
        require(abs(a.x * b.y - a.y * b.x) > .3 * a.len * b.len) { "RA / DEC" }
        check(before==geometry()) { "ROI / BIN" }
        calibratedGeometry=before
        calibration = a to b
        log(tr("导星校准完成", "Calibrated"))
    }

    @Volatile private var ditherTarget = Star(0.0, 0.0)
    @Volatile private var stable = 0

    // Isolate guide timers and centroid processing from full-frame RAW work.
    private val guideWorker by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { task ->
            Thread(task, "stratum-guide")
        }.asCoroutineDispatcher()
    }

    fun startGuide() {
        if (guiding || guideJob?.isCompleted == false) return
        guiding = true
        stable = 0
        ditherTarget = Star(0.0, 0.0)
        ditherStep = 0
        drift=emptyList()
        guideCycle=0
        previousGuideStart=0
        guideInfo=""
        guideJob =
            scope.launch(guideWorker) {
                var stream: Indi? = null
                try {
                    require(head || guider != cam)
                    val (a, b) = requireNotNull(calibration) { "CAL" }
                    val det = a.x * b.y - a.y * b.x
                    stream = imageLink(conn(), guider,blob=if(head)"CCD2" else "CCD1")
                    val ref = guideStars(stream)
                    var lost = 0
                    val predictor=RaTrend()
                    val advisor=GuideAdvisor();periodHint=null
                    var lastAnalysis=0L
                    val periodic=cfg.optional("wormPeriod")?.let(::PeriodicGuide)
                    periodicReady=false
                    var priorPulse=0
                    var lastTarget = ditherTarget
                    var previousDitherPosition: Star? = null
                    val forecast=cfg.yes("raTrend")
                    val lockLimit=cfg.num("driftLimit").also { require(it in .05..20.0) }
                    while (isActive) {
                        val current=guideStars(stream)
                        val target = ditherTarget
                        val err = try {
                            val position = previousDitherPosition?.let { guideShift(ref, current, it, target) }
                                ?: shift(ref, current)
                            previousDitherPosition = position.takeIf { target.len > 0.0 ||
                                (previousDitherPosition != null && it.len >= lockLimit) }
                            position - target
                        }
                        catch(e:IllegalArgumentException) {
                            stable=0
                            guideRisk++
                            predictor.reset();periodic?.reset();periodicReady=false;advisor.clear();periodHint=null
                            alarms.raise("GUIDE",tr("丢星，请检查导星","Lost stars · check guide"))
                            if(++lost>1) guideSpike = true
                            if(lost>3) throw e
                            log(tr("丢星，等待原星场","Lost stars · retry")+" $lost/3")
                            continue
                        }
                        lost=0
                        if(calibratedGeometry!=null && geometry()!=calibratedGeometry) {
                            calibration=null
                            error(tr("导星区域已变化，请重新校准","Guide geometry changed, recalibrate"))
                        }
                        drift = (drift + err).takeLast(100)
                        val withinLimit=jobGuideLimits?.sample(err.len,guideScale)!=false
                        stable = if (err.len < lockLimit && withinLimit) stable + 1 else 0
                        if(stable==0) guideRisk++
                        if(err.len > lockLimit * 2.0) guideSpike = true
                        fun correction(v: Double) =
                            if (abs(v) < 25) 0 else (-.65 * v).roundToInt().coerceIn(-1200, 1200)
                        if(lastTarget != target || stable==0) {
                            predictor.reset();periodic?.reset();periodicReady=false;advisor.clear();periodHint=null
                        }
                        lastTarget = target
                        val raError=(err.x*b.y-err.y*b.x)/det
                        val ms=System.nanoTime()/1000000
                        if(stable>0){
                            advisor.add(ms,raError,priorPulse)
                            if(ms-lastAnalysis>=30000){
                                lastAnalysis=ms
                                val batch=advisor.snapshot()
                                launch(Dispatchers.Default){val result=batch.estimate();ensureActive();if(stable>0&&advisor.generation==batch.generation)periodHint=result}
                            }
                        }
                        val input=when {
                            stable<1 -> raError
                            periodic!=null -> periodic.estimate(ms,raError,priorPulse)
                            forecast -> predictor.estimate(ms,raError)
                            else -> raError
                        }
                        periodicReady=periodic?.ready==true
                        priorPulse=correction(input)
                        pulse(true,priorPulse)
                        pulse(false, correction((a.x * err.y - a.y * err.x) / det))
                    }
                } catch (e: Exception) {
                    if (isActive) {
                        alarms.raise("GUIDE",e.message?:"GUIDE")
                        log("GUIDE  /  " + e.message)
                        task?.cancel()
                    }
                } finally {
                    stream?.close()
                    guiding = false
                }
            }
    }

    internal suspend fun settle() {
        withTimeout(120000) {
            while (stable < 3 || jobGuideLimits?.startReady==false) {
                check(guiding) { "GUIDE" }
                delay(500)
            }
        }
    }

    suspend fun park() {
        survey.clear()
        if(guiding)engine.stop()
        command(mount, "TELESCOPE_PARK", "PARK" to "On", timeout = 240000)
        check(prop(mount, "TELESCOPE_PARK").on("PARK"))
        log(tr("已停放", "Parked"))
    }

    private fun save(s: Step) {
        updateQueue { db.edit(s) }
    }

    private suspend fun checkFrame(frame: Frame,t:Target,threshold:Double?=null) {
        try {
            val separation=blindSolve(frame, publish = false).center.distance(t)*60
            val outside=threshold!=null && separation>threshold
            log((if(outside)"! " else "")+"Δ WCS  "+separation.f(2)+"′  "+frame.source?.name)
            check(!outside) { tr("偏离目标，请核对原片","Off target · review exposure")+" "+separation.f(2)+"′" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if(threshold!=null)throw e
            log(tr("单帧解析失败","Frame solve failed") + " · " + e.message)
        }
    }

    // Weather and mount limits are checked during long waits too. Never
    // attempt recovery motions on alarm, on another link or with stale data.
    // UNPARK and the first GoTo are two separate INDI transactions. The
    // stationary park coordinate may be below the observing horizon.
    @Volatile private var departing:Pair<Target,Long>?=null
    private fun violation(go:Boolean):String? {
        weatherIssue()?.let { return it }
        watchingStation?.let { stationStatus(it) }?.let { return it }
        if(!go && !cfg.yes("watchMount"))return null
        val p=conn().props["$mount/$coord"]?:return "RA / DEC ?"
        if(p.state=="Alert")return "RA / DEC !"
        if(conn().props["$mount/TELESCOPE_PARK"]?.let { it.on("PARK") || it.state=="Busy" }==true)return null
        if(p.state=="Busy") { departing=null;return null }
        departing?.let { (park,until) ->
            if(System.nanoTime()<until && position().distance(park)<.03 &&
                conn().props["$mount/TELESCOPE_TRACK_STATE"]?.on("TRACK_ON")!=true)return null
        }
        if(cfg.yes("watchMount") && System.nanoTime()-p.rev>60_000_000_000L)return "RA / DEC · 60 s"
        return cfg.limits().reject(position(),System.currentTimeMillis())
    }

    internal suspend fun guardedPlan(go:Boolean,body:suspend ()->Unit)=coroutineScope {
        val control=conn()
        val watcher=launch {
            while(isActive) {
                delay(1000)
                check(control===conn())
                val issue=runCatching { violation(go) }.getOrElse { it.message?:"INDI" }
                if(issue!=null) {
                    val pair=activePair?.takeIf { it.link===control }
                    val cameras=listOfNotNull(cam,pair?.other?.device).distinct()
                    val unsent=mutableListOf<String>()
                    if(pair!=null){
                        for(p in listOf(pair.main,pair.other))if(!pair.abort(p))unsent+=p.device
                    }else if(!control.tryStop(cam,"CCD_ABORT_EXPOSURE"))unsent+=cam
                    if(go || cfg.yes("watchMount")) {
                        if(!control.tryStop(mount,"TELESCOPE_ABORT_MOTION"))unsent+=mount
                        if(!control.tryStop(mount,"TELESCOPE_TRACK_STATE","TRACK_OFF"))unsent+="TRACK_OFF"
                    }
                    val axes=auxiliaryStops()
                    stopGuide()
                    for((d,n) in axes)if(!control.tryStop(d,n))unsent+="$d/$n"
                    val message=tr("观测保护已触发，请核对设备","Interlock · verify devices")+" · "+issue+
                        if(unsent.isNotEmpty())tr(" · 中止未发出 "," · Abort not sent to ")+unsent.joinToString() else ""
                    error(message+tr(" · 请确认已停止曝光 "," · Verify exposure stopped on ")+cameras.joinToString())
                }
            }
        }
        try { body() } finally { watcher.cancel() }
    }

    internal fun validateLight(s:Step){
        val r=s.recipe()
        if("pipeline" in r.values)for(k in taskNames.keys)require(!r.requested(k) || cfg.yes(k)) { "Ekos · "+taskNames[k] }
        if("skyPA" in r.values) {
            require(s.enabled(cfg,"goto") && s.enabled(cfg,"align")) { "PA · Track + Align" }
            checkFraming()
        }
        check(!s.enabled(cfg,"align") || s.enabled(cfg,"goto")) { "GoTo" }
        if(r.guideLimits()!=null){
            require(s.enabled(cfg,"autoGuide")){"Ekos · Guide"}
            if(external && phd.connected)require(phd.scale.isFinite() && phd.scale>0){"PHD2 · pixel scale"}
            if(!external)require(guidePixelScale(1.0)>0){"Guide · pixel scale"}
        }
        if(r.values.keys.any{it in ekosLimitFields && !it.startsWith("Guide")}){
            require(s.enabled(cfg,"autoFocus")){"Ekos · Focus"}
            if("HFRCheckAlgorithm" in r.values)require(r.upload(cfg)!="LOCAL"){"HFR · CLIENT / BOTH"}
        }
    }

    internal data class PlanSetup(val go:Boolean,val guide:Boolean,val dither:Double?,val station:Observatory?,val wait:ParkedWait)
    internal fun validatePlan(todo:List<Step>):PlanSetup {
        check(todo.none { it.pending }) { tr("请核对上次曝光", "Review pending exposure") }
        check(todo.isNotEmpty())
        val lights=todo.filter { it.recipe().light }
        val go=lights.any { it.enabled(cfg,"goto") }
        lights.forEach(::validateLight)
        require(lights.all { it.enabled(cfg,"goto")==go }) { "Ekos · mixed Track" }
        val guide=lights.any { it.enabled(cfg,"autoGuide") }
        val flip=cfg.yes("flip") && lights.isNotEmpty()
        val verify=cfg.yes("checkFrames") && lights.isNotEmpty()
        val af=lights.any { it.enabled(cfg,"autoFocus") }
        require(go || lights.map { it.target() }.distinct().size<=1) { "GoTo" }
        require(go || !flip) { "GoTo" }
        check(!guiding)
        val localLights=lights.any {it.recipe().upload(cfg)=="LOCAL"}
        if(cfg.yes("liveStack")||cfg.yes("liveColor")) require(!localLights) { "STACK · CLIENT / BOTH" }
        if(verify)cfg.optional("solveLimit")?.let { require(it in .1..600.0) { "WCS · 0.1–600′" } }
        if(verify) require(!localLights && indexes.ready.isNotEmpty()) { "WCS · CLIENT / BOTH + INDEX" }
        if(go || cfg.yes("watchMount"))cfg.limits()
        if(flip) {
            prop(mount,"TELESCOPE_PIER_SIDE")
            require(cfg.num("flipOffset") in 0.0..2.0) { "Flip 0–2°" }
        }
        if(cfg.yes("park"))prop(mount,"TELESCOPE_PARK")
        if(guide && !external) {
            cfg.optional("wormPeriod")?.let { require(it in 60.0..1800.0) { "RA · 60–1800 s" } }
            require(head || guider!=cam)
            prop(guider,guidePrefix+"_EXPOSURE")
            if(head) {
                require(lights.filter {it.enabled(cfg,"autoGuide")}.all {it.recipe().upload(cfg)=="CLIENT" && it.recipe().format(cfg)=="FITS"} && cfg["captureFormat"]=="FITS") { "CCD2 · CLIENT + FITS" }
                require(conn().props["$cam/UPLOAD_MODE"]?.on("UPLOAD_CLIENT")!=false) { "CCD2 · UPLOAD_CLIENT" }
            }
            prop(mount,"TELESCOPE_TIMED_GUIDE_NS")
            prop(mount,"TELESCOPE_TIMED_GUIDE_WE")
            require(cfg.num("driftLimit") in .05..20.0)
        }
        if(af) {
            prop(cfg["focus"],"ABS_FOCUS_POSITION")
            if(lights.any{it.enabled(cfg,"autoFocus")&&it.recipe().focusPolicy(cfg).delta!=null})require(focusTemperature()!=null) { "FOCUS_TEMPERATURE" }
            if(cfg.optional("focusHfr")!=null)require(!localLights) { "HFR · CLIENT / BOTH" }
        }
        val planDitherPx = if (cfg.yes("dither") && lights.any {
                it.enabled(cfg,"autoGuide") && it.recipe()["ditherN"].toIntOrNull() != 0
            }) {
            require(cfg["ditherEvery"].toInt() in 1..9999)
            ditherAmount()
        } else null
        check(prop(cam,"CCD_EXPOSURE").state !in setOf("Busy","Alert"))
        assertWeather()
        todo.forEach { preflight(it,lightChecked=true);it.eligible(cfg,System.currentTimeMillis()) }
        return PlanSetup(go,guide,planDitherPx,stationPreflight(stationMode,todo,go),ParkedWait(cfg.optional("waitMinutes")?:0.0))
    }

    internal suspend fun plan(confirmed:Lighting?=null) {
        updateQueue { Unit }
        val todo=steps.filter { it.remaining() }
        val (go,guide,planDitherPx,station,gap)=validatePlan(todo)
        stationMode=StationMode()
        val link=conn()
        var started=false
        var closed=false
        var lighting=confirmed
        if(guide && external) {
            phd.connect()
            if(todo.any{it.recipe().guideLimits()!=null})require(phd.scale.isFinite() && phd.scale>0){"PHD2 · pixel scale"}
            check(phd.state in listOf("Stopped","Looping","Selected")) { "PHD2 · stop before plan" }
        }
        try {
            guardedPlan(go) {
                while(true) {
                    assertWeather()
                    val now=System.currentTimeMillis()
                    val pending=steps.nextJobs(now)
                    if(pending.isEmpty())break
                    val row=pending.filter { it.eligible(cfg,now)==null }.dispatch(cfg,now)
                    if(row==null) {
                        val reason=pending.first().eligible(cfg,now)
                        val safe=link.props["$mount/TELESCOPE_PARK"]?.let { it.on("PARK") && it.state=="Ok" }==true
                        val left=gap.remainingMs(safe,System.nanoTime())
                        if(left==0L){
                            val why=if(!safe)tr("未确认停放","Park not confirmed") else tr("等待已到期或关闭","Wait expired or disabled")
                            error(tr("当前无可拍序列，已暂停","No eligible job · paused")+" · "+why+" · "+reason)
                        }
                        log(tr("已停放，等待窗口","Parked · waiting")+" · "+reason+" · ≤ "+((left+999)/1000)+" s")
                        delay(minOf(15000L,left))
                        continue
                    }
                    if(lighting==null)lighting=row.lighting()
                    if(row.lighting()!=lighting){
                        val reason=tr("照明条件变化，计划已暂停。重新执行前请核对","Lighting changed. Plan paused. Check before resuming")+" · "+lightInstruction(row.lighting())
                        alarms.raise("PLAN",reason)
                        error(reason)
                    }
                    gap.resumeWork()
                    if(station!=null && !started) {
                        started=true
                        sequenceStation(station.opening,true)
                        check(stationStatus(station)==null)
                        watchingStation=station
                        continue
                    }
                    jobGuideLimits=row.recipe().guideLimits()
                    try { runRow(row,row.enabled(cfg,"goto"),planDitherPx) }
                    finally { jobGuideLimits=null }
                }
                if(cfg.yes("park") && station?.mode?.flats!=true) park()
                watchingStation=null
                if(station!=null && started) {
                    sequenceStation(station.closing,false)
                    closed=true
                }
                val ended=steps.filter {it.id in todo.map(Step::id) && it.timedOut(System.currentTimeMillis())}
                log(if(ended.isEmpty())tr("计划完成","Plan complete") else tr("计划到期，未拍完","Plan ended early")+" · "+ended.joinToString {it.name+" "+it.progress()})
            }
        } finally {
            watchingStation=null
            departing=null
            activeJob=""
            if(guide && !external) stopGuide()
            if(started && !closed && station!=null) {
                if(station.mode.flats)withContext(NonCancellable) {
                    runCatching {
                        if(link===conn())applyChecked(station.lamp,Setting("FLAT_LIGHT_CONTROL",mapOf("FLAT_LIGHT_OFF" to "On")),8000)
                    }
                }
                log(tr("! 联动中断，立即检查设备与圆顶","! Station interrupted · check equipment now"))
            }
            if(guide && external)phd.finishPlan()
        }
    }

    private suspend fun runRow(row:Step,go:Boolean,planDitherPx:Double?) {
        var s=row
        val r=row.recipe()
        val t=s.target()
        target=t
        val guide=s.enabled(cfg,"autoGuide")
        var until=s.passEnd()
        val ditherEvery=r["ditherN"].toIntOrNull()?:cfg["ditherEvery"].toIntOrNull()?:0
        val driver=engine
        suspend fun beginGuiding(force:Boolean) {
            if(driver===phd)phd.beginPlan(force) else driver.begin(force)
        }
        val verify=r.light && cfg.yes("checkFrames")
        val threshold=if(verify)cfg.optional("solveLimit") else null
        val af=s.enabled(cfg,"autoFocus")
        val hfrCheck=if("HFRCheckAlgorithm" in r.values)EkosHfr(r) else null
        var hfrDue=false
        val policy=if(af)r.focusPolicy(cfg)
                   else FocusPolicy(null,null,null)
        var lastFocus=0L
        var referenceTemp:Double?=null
        var hfr:Double?=null
        suspend fun refocus() {
            focus()
            hfrCheck?.focused(requireNotNull(verifiedHfr))
            hfrDue=false
            lastFocus=System.nanoTime()
            referenceTemp=focusTemperature()
            hfr=null
        }
        if(go) {
            if(conn().props["$mount/TELESCOPE_PARK"]?.on("PARK")==true) {
                check(cfg.yes("unpark")) { "PARK" }
                checkSun(t.date())
                assertWeather()
                check(s.blocked(cfg,true)==null) { "ALT / TIME" }
                departing=position() to (System.nanoTime()+2_000_000_000L)
                check(conn().setAndAwait(prop(mount,"TELESCOPE_PARK"),90000,"UNPARK" to "On").on("UNPARK"))
            }
            try {
                position()
                slew(t)
            } finally { departing=null }
        }
        prepare(s)
        if(af)refocus()
        var flipped=false
        suspend fun reframe() {
            r.number("skyPA")?.let {
                val goalPa = if (flipped) (it + 180.0).mod(360.0) else it
                frameTarget(t, goalPa)
            }
            center(t){assertWeather();check(s.blocked(cfg,true)==null){"ALT / TIME"};checkSun(t.date())}
        }
        if(go && s.enabled(cfg,"align"))reframe()
        if(guide)beginGuiding(false)
        val flatTarget=r.number("flatADU")
        suspend fun adjustFlat(start:Double)=if(flatTarget==null)start else flatDuration(start,flatTarget,r.number("flatTol")?:flatTarget*.05,s)
        var exposure=adjustFlat(s.seconds)
        var dithered=false
        val rgb=if(cfg.yes("liveColor")&&r.light)reduction.rgb.apply {reset()} else null
        var stack=if(rgb==null&&cfg.yes("liveStack") && r.light)Average(true) else null
        var previous:Frame?=null
        while(s.done<until) {
            if(s.done>row.done && r["skyFlat"]=="1")exposure=adjustFlat(exposure)
            if(s.copy(seconds=exposure).blocked(cfg,go)!=null) {
                if(exposure!=s.seconds)error("FLAT · HH:mm")
                break
            }
            val now=System.currentTimeMillis()
            if(steps.nextJobs(now).any { it.priority>s.priority && it.eligible(cfg,now)==null })break
            if(go && cfg.yes("flip")) {
                val side=prop(mount,"TELESCOPE_PIER_SIDE")
                val south=lat<0
                val wait=flipWaitMs(side.on("PIER_WEST"),side.on("PIER_EAST"),t.date().ha(lon),exposure,cfg.num("flipOffset"),south)
                if(wait!=null) {
                    if(guide)driver.stop()
                    flipped=true
                    if(stack!=null)stack=Average(true)
                    rgb?.reset()
                    log(tr("等待中天翻转","Waiting for flip")+" "+wait/1000+" s")
                    delay(wait)
                    if(s.blocked(cfg,true)!=null)break
                    slew(t)
                    val postSide=if(south)"PIER_WEST" else "PIER_EAST"
                    check(prop(mount,"TELESCOPE_PIER_SIDE").on(postSide)) { "FLIP ?" }
                    if(af && (cfg.yes("focusFlip") || "RefocusOnMeridianFlip" in r.values))refocus()
                    if(s.enabled(cfg,"align"))reframe()
                    if(guide)beginGuiding(true)
                }
            }
            if(af && (hfrDue || policy.due((System.nanoTime()-lastFocus)/1_000_000,referenceTemp,focusTemperature(),hfr))) {
                if(guide)driver.stop()
                refocus()
                if(guide)beginGuiding(false)
            }
            if(guide)driver.settle()
            if(go) {
                check(position().distance(t.date())<2) { "RA / DEC" }
                checkSun(t.date())
            }
            assertWeather()
            if(s.copy(seconds=exposure).blocked(cfg,go)!=null)break
            for(change in cameraChanges(r,conn().props,cam))
                check(change.matches(prop(cam,change.property))) { "Δ "+change.property }
            activeJob=s.name+" · "+(s.done+1)+"/"+(s.planned()?:"∞")
            log(s.name+"  "+r.kind+"  "+(s.done+1)+" / "+(s.planned()?:"∞"))
            // Only create an unknown-exposure marker once the device is ready to receive the command.
            var issued=false
            try { coroutineScope {
                val prior=previous
                if(prior!=null)launch(Dispatchers.Default) { checkFrame(prior,t) }
                val autoAbort=guide && r.light && cfg.yes("guideAbort") &&
                    conn().props["$cam/CCD_ABORT_EXPOSURE"]?.let {it.writable && "ABORT" in it.fields}==true
                var risk=guideRisk
                var beforeGuide=drift.lastOrNull()
                val result=retryExposure(
                    tr("导星超差，重拍已用尽，请核对曝光","Guide retries exhausted · review exposure"),
                    beforeRetry={ retry ->
                        log(tr("导星超差中止，等待回稳重拍 ", "Guide spike abort · settling retry ")+"$retry/3")
                        driver.settle()
                        assertWeather()
                        if(go) {
                            check(position().distance(t.date())<2) { "RA / DEC" }
                            checkSun(t.date())
                        }
                        s.copy(seconds=exposure).blocked(cfg,go)?.let { error(it) }
                        for(change in cameraChanges(r,conn().props,cam))
                            check(change.matches(prop(cam,change.property))) { "Δ "+change.property }
                    }
                ) {
                    risk=guideRisk
                    beforeGuide=drift.lastOrNull()
                    guideSpike=false
                    jobGuideLimits?.reset()
                    shoot(exposure,mode=r.upload(cfg),sensitivity=r,planStep=s,abortOnDrift=autoAbort,beforeExposure={
                        val at=System.currentTimeMillis()
                        val control=conn()
                        if(s.copy(seconds=exposure).blocked(cfg,go,at)!=null)throw WindowChanged()
                        if(go) {
                            val current=t.date(at)
                            check(position().distance(current)<2){"RA / DEC"}
                            checkSun(current,at)
                            if(cfg.yes("flip")){
                                val side=prop(mount,"TELESCOPE_PIER_SIDE")
                                if(flipWaitMs(side.on("PIER_WEST"),side.on("PIER_EAST"),current.ha(lon,at),
                                    exposure,cfg.num("flipOffset"),lat<0)!=null)throw WindowChanged()
                            }
                        }
                        assertWeather()
                        check(!guide || (guiding && jobGuideLimits?.startReady!=false && if(external)phd.ready else stable>=3)){"GUIDE"}
                        for(change in cameraChanges(r,control.props,cam))
                            check(change.matches(prop(cam,change.property))){"Δ "+change.property}
                        r.verifySensorFormat(control.props["$cam/CCD_CAPTURE_FORMAT"])
                        verifiedSlot(s.filter,control.props[cfg["wheel"]+"/FILTER_SLOT"])
                        if(!issued){deep.review(s.id,null);save(s.copy(pending=true))}
                        issued=true
                    })
                }
                hfr=result?.takeIf { it.stars.size>=3 }?.hfr
                val overLimit=jobGuideLimits?.exceeded==true
                val suspect=guide && (overLimit || guideRisk-risk>=3 || !guiding || (external && !phd.ready))
                var quality=""
                result?.source?.let {source->
                    val guidingSamples=drift.let { ds->ds.drop(ds.indexOfLast { it===beforeGuide }+1) }
                    if(guide&&guidingSamples.isNotEmpty())journal.record("GUIDE_RMS  "+sqrt(guidingSamples.map {it.len*it.len}.average()).f(4))
                    val metrics=buildList {
                        if(suspect)add("! GUIDE")
                        if(guide&&guidingSamples.isNotEmpty())add("RMS "+sqrt(guidingSamples.map {it.len*it.len}.average()).f())
                        hfr?.let {add("HFR "+it.f())}
                        if(flipped)add("FLIP")
                        if(dithered)add("DITHER")
                    }
                    quality=metrics.joinToString(" · ")
                    dithered=false
                }
                val slot=result?.source?.let {deep.recordedSlot(it.name)}?:s.filter
                val summary="FRAME  "+s.name+"  "+r.kind+"  F"+slot+"  "+exposure.f(3)+"s  HFR "+
                    (hfr?.f()?:"—")+"  ★ "+(result?.stars?.size?:"—")+"  "+(result?.source?.name?:"LOCAL")
                val record=(if(suspect)"! GUIDE  " else "")+summary+buildString {
                    if(result!=null)append("  ·  BG "+result.bg.f(3)+"  ·  SIG "+result.sigma.f(3))
                    quality.split(" · ").filter {it.startsWith("RMS ")}.forEach {append("  ·  "+it)}
                }
                if(suspect)alarms.raise("GUIDE",tr("导星异常，请核对原片","Review guiding and frames"))
                try{
                    if(overLimit || (suspect && cfg.yes("rejectDrift")))error(tr("导星超差，核对原片","Guide drift · review frame"))
                    if(threshold!=null)checkFrame(requireNotNull(result),t,threshold)
                    s=s.copy(done=s.done+1)
                    save(s)
                }catch(e:Exception){log("! "+record+"  ·  REVIEW");throw e}
                log(record+"  ·  OK")
                result?.source?.let { deep.accept(it.name,s.id,quality) }
                lastSuccess=System.currentTimeMillis()
                hfrDue=hfrCheck?.due(hfr)==true
                previous=if(verify && threshold==null)result else null
                if(result!=null)rgb?.offer(result,exposure,suspect)
                if(result!=null && !suspect)stack?.let {
                    try {
                        it.push(reduction.corrected(result,cfg))
                        displayStack(it)
                    } catch(e:IllegalArgumentException) {
                        log("! STACK  "+e.message)
                    }
                }
            }} catch(e:WindowChanged) {
                if(issued)error(tr("重拍前条件变化，请核对上次曝光","Conditions changed before retry · review previous exposure"))
                continue
            }
            // Preserve guide lock and cadence only if this same light row wins the next pass.
            val following=if(s.done==until && r.light){
                val at=System.currentTimeMillis()
                steps.nextJobs(at).filter{it.eligible(cfg,at)==null}.dispatch(cfg,at)
            }else null
            if(following?.id==s.id)until=s.passEnd()
            if(s.done<until || s.sameLightSeries(following)) {
                val series=r["series"]
                val count=if(series.isBlank())s.done.toLong() else steps.filter{
                    it.recipe()["series"]==series && it.recipe().light && it.enabled(cfg,"autoGuide") &&
                        (it.recipe()["ditherN"].toIntOrNull()?:cfg["ditherEvery"].toIntOrNull())==ditherEvery
                }.sumOf{it.done.toLong()}
                if (guide && following?.enabled(cfg,"autoGuide")!=false && planDitherPx != null && ditherEvery > 0 && count % ditherEvery == 0L) {
                    driver.dither(planDitherPx)
                    dithered = true
                }
                delay(((r.number("gap")?:0.0)*1000).toLong())
            }
        }
        previous?.let { checkFrame(it,t) }
        if(guide && guiding)driver.stop()
    }
}
