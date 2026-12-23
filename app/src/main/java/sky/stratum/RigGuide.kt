package sky.stratum

import kotlin.math.*
import kotlinx.coroutines.*

internal data class DarkKey(
    val device: String,
    val prefix: String,
    val seconds: Double,
    val geometry: List<Map<String, String>?>,
)

internal data class GuideDark(val key: DarkKey, val w: Int, val h: Int, val data: FloatArray)

// Isolate guide timers and centroid processing from full-frame RAW work.
private val guideWorker by lazy {
    java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread(task, "stratum-guide")
    }.asCoroutineDispatcher()
}

internal suspend fun Rig.endLocal() {
    stopGuide()
    guideJob?.join()
}

internal fun Rig.localDither(amount: Double) {
    ditherStep = (ditherStep + 1) % 25
    ditherTarget = spiralTarget(ditherStep, amount)
    stable = 0
}

fun Rig.stopGuide() {
    if (external) return
    guideJob?.cancel()
    guiding = false
}

internal fun Rig.darkKey(seconds: Double): DarkKey {
    val values = conn().props
    val controls = listOf("GAIN", "OFFSET", "ISO").associateWith { key ->
        val p = values["$guider/${guidePrefix}_$key"] ?: sensitivityProp(guider, key.lowercase(), values::get)
        p?.sensitivityValue(key.lowercase()) ?: p?.fields?.toString().orEmpty()
    }
    return DarkKey(guider, guidePrefix, seconds, geometry() + listOf(controls))
}

suspend fun Rig.captureGuideDark() {
    check(!guiding && guideAvailable(cam, guider, head, external))
    val seconds = cfg.num("guideExp").also { require(it in .01..30.0) { "0.01–30 s" } }
    val control = conn()
    val key = darkKey(seconds)
    val type = prop(key.device, key.prefix + "_FRAME_TYPE")
    val original = type.fields.keys.singleOrNull { type.on(it) }
    require(!type.writeOnly && original != null && "FRAME_DARK" in type.fields) {
        tr("无法确认导星暗场模式", "Cannot verify guide dark mode")
    }
    val frames = mutableListOf<Frame>()
    try {
        applyChecked(key.device, Setting(type.name, mapOf("FRAME_DARK" to "On")), 8000)
        repeat(5) { idx ->
            check(control === conn() && darkKey(seconds) == key) { "Guide geometry" }
            log(tr("导星暗场 ", "Guide dark ") + "${idx + 1}/5")
            val f = requireNotNull(shoot(seconds, key.device, keep = false, guideDark = true))
            if (frames.isNotEmpty()) check(f.w == frames[0].w && f.h == frames[0].h) { "DARK SIZE" }
            frames += f
        }
    } finally {
        if (original != "FRAME_DARK") withContext(NonCancellable) {
            check(control === conn()) { "Guide connection" }
            applyChecked(key.device, Setting(type.name, mapOf(original to "On")), 8000)
        }
    }
    val w = frames[0].w
    val h = frames[0].h
    val n = w * h
    val median = FloatArray(n)
    val buf = FloatArray(frames.size)
    for (i in 0 until n) {
        for (k in frames.indices) buf[k] = frames[k].data[4 + i]
        buf.sort()
        median[i] = buf[buf.size / 2]
    }
    currentCoroutineContext().ensureActive()
    check(control === conn() && darkKey(seconds) == key) { "Guide geometry" }
    guideDark = GuideDark(key, w, h, median)
    guideDarkInfo = "${w}×${h} · ${seconds.f(2)}s"
    log(tr("导星暗场已生效 ", "Guide dark active ") + guideDarkInfo)
}

fun Rig.clearGuideDark() {
    guideDark = null
    guideDarkInfo = ""
    log(tr("已清除导星暗场", "Guide dark cleared"))
}

internal fun Rig.subtractGuideDark(frame: Frame, seconds: Double): Frame {
    val master = guideDark ?: return frame
    if (master.key != darkKey(seconds) || frame.w != master.w || frame.h != master.h) {
        clearGuideDark()
        return frame
    }
    val dark = master.data
    val n = frame.w * frame.h
    val out = frame.data.copyOf()
    for (i in 0 until n) out[4 + i] = max(0f, out[4 + i] - dark[i])
    return Frame(out, frame.source)
}

internal fun Rig.startGuideFocus(loop: Boolean) {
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
                        check(
                            control === conn() && device == guider && head == session.head &&
                                !guiding && !phd.connected && (head || device != cam),
                        ) { "Guide camera changed" }
                        val raw = requireNotNull(
                            shoot(
                                session.seconds,
                                device,
                                keep = false,
                                guideStream = stream,
                                guideFrame = true,
                            ),
                        )
                        subtractGuideDark(raw, session.seconds)
                    }
                }
            } finally {
                stream.close()
                if (original != null && original != "UPLOAD_CLIENT" && client === control &&
                    control.live && control.props["$device/UPLOAD_MODE"]?.on("UPLOAD_CLIENT") == true
                ) {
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

internal fun Rig.geometry() = listOf("FRAME", "BINNING").map { conn().props["$guider/${guidePrefix}_$it"]?.fields }

internal fun Rig.guidePixelScale(binFactor: Double): Double {
    val info = conn().props["$guider/${guidePrefix}_INFO"]?.fields
    val px = cfg["guidePixelSize"].positive() ?: info?.get("CCD_PIXEL_SIZE").positive()
    val focal = cfg["guideFocal"].positive() ?: OpticalPath.GUIDE.binding(props, if (head) "" else guider, mount)?.focal
    val bin = geometry().last()
    val bx = bin?.get("HOR_BIN").positive() ?: 1.0
    val by = bin?.get("VER_BIN").positive() ?: 1.0
    return if (focal != null && px != null && bx == by) 206.265 * px * bx * binFactor / focal else 0.0
}

private suspend fun Rig.guideStars(stream: Indi? = null): List<Star> {
    val seconds = cfg.num("guideExp")
    // Do not apply a pulse computed from a frame stalled in transit.
    return withTimeout((1000 * seconds).toLong() + 15000) {
        val start = System.nanoTime()
        val rawFrame = shoot(seconds, guider, false, guideStream = stream, guideFrame = true)!!
        val frame = subtractGuideDark(rawFrame, seconds)
        guideScale = guidePixelScale(frame.bin)
        if (stream != null) {
            if (previousGuideStart > 0) guideCycle = (start - previousGuideStart) / 1000000
            previousGuideStart = start
            guideInfo = "${frame.w} × ${frame.h}  ·  ${((System.nanoTime() - start) / 1000000)} ms"
        }
        frame.stars
    }
}

private suspend fun Rig.pulse(ew: Boolean, ms: Int) {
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

suspend fun Rig.calibrate() {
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
    val before = geometry()
    val a = axis(true)
    val b = axis(false)
    require(abs(a.x * b.y - a.y * b.x) > .3 * a.len * b.len) { "RA / DEC" }
    check(before == geometry()) { "ROI / BIN" }
    calibratedGeometry = before
    calibration = a to b
    log(tr("导星校准完成", "Calibrated"))
}

fun Rig.startGuide() {
    if (guiding || guideJob?.isCompleted == false) return
    guiding = true
    stable = 0
    ditherTarget = Star(0.0, 0.0)
    ditherStep = 0
    drift = emptyList()
    guideCycle = 0
    previousGuideStart = 0
    guideInfo = ""
    guideJob =
        scope.launch(guideWorker) {
            var stream: Indi? = null
            try {
                require(head || guider != cam)
                val (a, b) = requireNotNull(calibration) { "CAL" }
                val det = a.x * b.y - a.y * b.x
                stream = imageLink(conn(), guider, blob = if (head) "CCD2" else "CCD1")
                val ref = guideStars(stream)
                var lost = 0
                val predictor = RaTrend()
                val advisor = GuideAdvisor()
                periodHint = null
                var lastAnalysis = 0L
                val periodic = cfg.optional("wormPeriod")?.let(::PeriodicGuide)
                periodicReady = false
                var priorPulse = 0
                var lastTarget = ditherTarget
                var previousDitherPosition: Star? = null
                val forecast = cfg.yes("raTrend")
                val lockLimit = cfg.num("driftLimit").also { require(it in .05..20.0) }
                while (isActive) {
                    val current = guideStars(stream)
                    val target = ditherTarget
                    val err = try {
                        val position = previousDitherPosition?.let { guideShift(ref, current, it, target) }
                            ?: shift(ref, current)
                        previousDitherPosition = position.takeIf {
                            target.len > 0.0 ||
                                (previousDitherPosition != null && it.len >= lockLimit)
                        }
                        position - target
                    } catch (e: IllegalArgumentException) {
                        stable = 0
                        guideRisk++
                        predictor.reset()
                        periodic?.reset()
                        periodicReady = false
                        advisor.clear()
                        periodHint = null
                        alarms.raise("GUIDE", tr("丢星，请检查导星", "Lost stars · check guide"))
                        if (++lost > 1) guideSpike = true
                        if (lost > 3) throw e
                        log(tr("丢星，等待原星场", "Lost stars · retry") + " $lost/3")
                        continue
                    }
                    lost = 0
                    if (calibratedGeometry != null && geometry() != calibratedGeometry) {
                        calibration = null
                        error(tr("导星区域已变化，请重新校准", "Guide geometry changed, recalibrate"))
                    }
                    drift = (drift + err).takeLast(100)
                    val withinLimit = jobGuideLimits?.sample(err.len, guideScale) != false
                    stable = if (err.len < lockLimit && withinLimit) stable + 1 else 0
                    if (stable == 0) guideRisk++
                    if (err.len > lockLimit * 2.0) guideSpike = true
                    fun correction(v: Double) =
                        if (abs(v) < 25) 0 else (-.65 * v).roundToInt().coerceIn(-1200, 1200)
                    if (lastTarget != target || stable == 0) {
                        predictor.reset()
                        periodic?.reset()
                        periodicReady = false
                        advisor.clear()
                        periodHint = null
                    }
                    lastTarget = target
                    val raError = (err.x * b.y - err.y * b.x) / det
                    val ms = System.nanoTime() / 1000000
                    if (stable > 0) {
                        advisor.add(ms, raError, priorPulse)
                        if (ms - lastAnalysis >= 30000) {
                            lastAnalysis = ms
                            val batch = advisor.snapshot()
                            launch(Dispatchers.Default) {
                                val result = batch.estimate()
                                ensureActive()
                                if (stable > 0 && advisor.generation == batch.generation) periodHint = result
                            }
                        }
                    }
                    val input = when {
                        stable < 1 -> raError
                        periodic != null -> periodic.estimate(ms, raError, priorPulse)
                        forecast -> predictor.estimate(ms, raError)
                        else -> raError
                    }
                    periodicReady = periodic?.ready == true
                    priorPulse = correction(input)
                    pulse(true, priorPulse)
                    pulse(false, correction((a.x * err.y - a.y * err.x) / det))
                }
            } catch (e: Exception) {
                if (isActive) {
                    alarms.raise("GUIDE", e.message ?: "GUIDE")
                    log("GUIDE  /  " + e.message)
                    task?.cancel()
                }
            } finally {
                stream?.close()
                guiding = false
            }
        }
}

internal suspend fun Rig.settle() {
    withTimeout(120000) {
        while (stable < 3 || jobGuideLimits?.startReady == false) {
            check(guiding) { "GUIDE" }
            delay(500)
        }
    }
}
