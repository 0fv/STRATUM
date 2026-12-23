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
    internal fun <T> updateQueue(change:()->T):T = synchronized(queueLock) {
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
    @Volatile internal var watchingStation:Observatory?=null
    var guiding by mutableStateOf(false)
    var note by mutableStateOf("STRATUM   /   01")
    var history by mutableStateOf(listOf<String>())
    private var connection: Job? = null
    internal var task: Job? = null
    internal var mountPress by mutableStateOf<MountPress?>(null)
    private var nudgeJob: Job? = null
    internal var guideJob: Job? = null
    @Volatile internal var client: Indi? = null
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

    internal var ditherStep = 0
    @Volatile internal var ditherTarget = Star(0.0, 0.0)
    @Volatile internal var stable = 0
    var guideInfo by mutableStateOf("")
    var guideCycle by mutableLongStateOf(0L)
    internal var previousGuideStart = 0L
    internal var calibratedGeometry: List<Map<String, String>?>? = null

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
    @Volatile internal var guideDark:GuideDark?=null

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
    internal class PairRun(val link:Indi,val main:Prop,val other:Prop) {
        val sent=ConcurrentHashMap.newKeySet<String>()
        val issued=ConcurrentHashMap.newKeySet<String>()
        @Synchronized fun abort(p:Prop):Boolean {
            if(p.device in sent)return true
            if(!link.tryStop(p.device,"CCD_ABORT_EXPOSURE"))return false
            sent.add(p.device)
            return true
        }
    }
    @Volatile internal var activePair:PairRun?=null

    internal fun auxiliaryStops()=buildList {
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

    internal suspend fun imageLink(control: Indi, dev: String, ch: Channel<File>? = null, raf: Boolean = false, blob:String="CCD1"): Indi {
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
    internal var focusMemory: FocusMemory? = null
    internal val coord = "EQUATORIAL_EOD_COORD"
    internal val lat
        get() = cfg.num("lat").also { require(it in -90.0..90.0) }
    internal val lon
        get() = cfg.num("lon").also { require(it in -180.0..180.0) }
    @Volatile internal var departing: Pair<Target, Long>? = null
}
