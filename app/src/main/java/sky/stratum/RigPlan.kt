package sky.stratum

import kotlin.math.*
import kotlinx.coroutines.*

internal data class PlanSetup(
    val go: Boolean,
    val guide: Boolean,
    val dither: Double?,
    val station: Observatory?,
    val wait: ParkedWait,
)

private fun Rig.save(s: Step) {
    updateQueue { db.edit(s) }
}

private suspend fun Rig.checkFrame(frame: Frame, t: Target, threshold: Double? = null) {
    try {
        val separation = blindSolve(frame, publish = false).center.distance(t) * 60
        val outside = threshold != null && separation > threshold
        log((if (outside) "! " else "") + "Δ WCS  " + separation.f(2) + "′  " + frame.source?.name)
        check(!outside) { tr("偏离目标，请核对原片", "Off target · review exposure") + " " + separation.f(2) + "′" }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (threshold != null) throw e
        log(tr("单帧解析失败", "Frame solve failed") + " · " + e.message)
    }
}

// Weather and mount limits are checked during long waits too. Never
// attempt recovery motions on alarm, on another link or with stale data.
// UNPARK and the first GoTo are two separate INDI transactions. The
// stationary park coordinate may be below the observing horizon.
private fun Rig.violation(go: Boolean): String? {
    weatherIssue()?.let { return it }
    watchingStation?.let { stationStatus(it) }?.let { return it }
    if (!go && !cfg.yes("watchMount")) return null
    val p = conn().props["$mount/$coord"] ?: return "RA / DEC ?"
    if (p.state == "Alert") return "RA / DEC !"
    if (conn().props["$mount/TELESCOPE_PARK"]?.let { it.on("PARK") || it.state == "Busy" } == true) return null
    if (p.state == "Busy") {
        departing = null
        return null
    }
    departing?.let { (park, until) ->
        if (System.nanoTime() < until && position().distance(park) < .03 &&
            conn().props["$mount/TELESCOPE_TRACK_STATE"]?.on("TRACK_ON") != true
        ) return null
    }
    if (cfg.yes("watchMount") && System.nanoTime() - p.rev > 60_000_000_000L) return "RA / DEC · 60 s"
    return cfg.limits().reject(position(), System.currentTimeMillis())
}

internal suspend fun Rig.guardedPlan(go: Boolean, body: suspend () -> Unit) = coroutineScope {
    val control = conn()
    val watcher = launch {
        while (isActive) {
            delay(1000)
            check(control === conn())
            val issue = runCatching { violation(go) }.getOrElse { it.message ?: "INDI" }
            if (issue != null) {
                val pair = activePair?.takeIf { it.link === control }
                val cameras = listOfNotNull(cam, pair?.other?.device).distinct()
                val unsent = mutableListOf<String>()
                if (pair != null) {
                    for (p in listOf(pair.main, pair.other)) if (!pair.abort(p)) unsent += p.device
                } else if (!control.tryStop(cam, "CCD_ABORT_EXPOSURE")) unsent += cam
                if (go || cfg.yes("watchMount")) {
                    if (!control.tryStop(mount, "TELESCOPE_ABORT_MOTION")) unsent += mount
                    if (!control.tryStop(mount, "TELESCOPE_TRACK_STATE", "TRACK_OFF")) unsent += "TRACK_OFF"
                }
                val axes = auxiliaryStops()
                stopGuide()
                for ((d, n) in axes) if (!control.tryStop(d, n)) unsent += "$d/$n"
                val message = tr("观测保护已触发，请核对设备", "Interlock · verify devices") + " · " + issue +
                    if (unsent.isNotEmpty()) tr(" · 中止未发出 ", " · Abort not sent to ") + unsent.joinToString() else ""
                error(message + tr(" · 请确认已停止曝光 ", " · Verify exposure stopped on ") + cameras.joinToString())
            }
        }
    }
    try {
        body()
    } finally {
        watcher.cancel()
    }
}

internal fun Rig.validateLight(s: Step) {
    val r = s.recipe()
    if ("pipeline" in r.values) for (k in taskNames.keys) require(!r.requested(k) || cfg.yes(k)) { "Ekos · " + taskNames[k] }
    if ("skyPA" in r.values) {
        require(s.enabled(cfg, "goto") && s.enabled(cfg, "align")) { "PA · Track + Align" }
        checkFraming()
    }
    check(!s.enabled(cfg, "align") || s.enabled(cfg, "goto")) { "GoTo" }
    if (r.guideLimits() != null) {
        require(s.enabled(cfg, "autoGuide")) { "Ekos · Guide" }
        if (external && phd.connected) require(phd.scale.isFinite() && phd.scale > 0) { "PHD2 · pixel scale" }
        if (!external) require(guidePixelScale(1.0) > 0) { "Guide · pixel scale" }
    }
    if (r.values.keys.any { it in ekosLimitFields && !it.startsWith("Guide") }) {
        require(s.enabled(cfg, "autoFocus")) { "Ekos · Focus" }
        if ("HFRCheckAlgorithm" in r.values) require(r.upload(cfg) != "LOCAL") { "HFR · CLIENT / BOTH" }
    }
}

internal fun Rig.validatePlan(todo: List<Step>): PlanSetup {
    check(todo.none { it.pending }) { tr("请核对上次曝光", "Review pending exposure") }
    check(todo.isNotEmpty())
    val lights = todo.filter { it.recipe().light }
    val go = lights.any { it.enabled(cfg, "goto") }
    lights.forEach(::validateLight)
    require(lights.all { it.enabled(cfg, "goto") == go }) { "Ekos · mixed Track" }
    val guide = lights.any { it.enabled(cfg, "autoGuide") }
    val flip = cfg.yes("flip") && lights.isNotEmpty()
    val verify = cfg.yes("checkFrames") && lights.isNotEmpty()
    val af = lights.any { it.enabled(cfg, "autoFocus") }
    require(go || lights.map { it.target() }.distinct().size <= 1) { "GoTo" }
    require(go || !flip) { "GoTo" }
    check(!guiding)
    val localLights = lights.any { it.recipe().upload(cfg) == "LOCAL" }
    if (cfg.yes("liveStack") || cfg.yes("liveColor")) require(!localLights) { "STACK · CLIENT / BOTH" }
    if (verify) cfg.optional("solveLimit")?.let { require(it in .1..600.0) { "WCS · 0.1–600′" } }
    if (verify) require(!localLights && indexes.ready.isNotEmpty()) { "WCS · CLIENT / BOTH + INDEX" }
    if (go || cfg.yes("watchMount")) cfg.limits()
    if (flip) {
        prop(mount, "TELESCOPE_PIER_SIDE")
        require(cfg.num("flipOffset") in 0.0..2.0) { "Flip 0–2°" }
    }
    if (cfg.yes("park")) prop(mount, "TELESCOPE_PARK")
    if (guide && !external) {
        cfg.optional("wormPeriod")?.let { require(it in 60.0..1800.0) { "RA · 60–1800 s" } }
        require(head || guider != cam)
        prop(guider, guidePrefix + "_EXPOSURE")
        if (head) {
            require(
                lights.filter { it.enabled(cfg, "autoGuide") }
                    .all { it.recipe().upload(cfg) == "CLIENT" && it.recipe().format(cfg) == "FITS" } &&
                    cfg["captureFormat"] == "FITS",
            ) { "CCD2 · CLIENT + FITS" }
            require(conn().props["$cam/UPLOAD_MODE"]?.on("UPLOAD_CLIENT") != false) { "CCD2 · UPLOAD_CLIENT" }
        }
        prop(mount, "TELESCOPE_TIMED_GUIDE_NS")
        prop(mount, "TELESCOPE_TIMED_GUIDE_WE")
        require(cfg.num("driftLimit") in .05..20.0)
    }
    if (af) {
        prop(cfg["focus"], "ABS_FOCUS_POSITION")
        if (lights.any { it.enabled(cfg, "autoFocus") && it.recipe().focusPolicy(cfg).delta != null }) {
            require(focusTemperature() != null) { "FOCUS_TEMPERATURE" }
        }
        if (cfg.optional("focusHfr") != null) require(!localLights) { "HFR · CLIENT / BOTH" }
    }
    val planDitherPx = if (cfg.yes("dither") && lights.any {
            it.enabled(cfg, "autoGuide") && it.recipe()["ditherN"].toIntOrNull() != 0
        }
    ) {
        require(cfg["ditherEvery"].toInt() in 1..9999)
        ditherAmount()
    } else null
    check(prop(cam, "CCD_EXPOSURE").state !in setOf("Busy", "Alert"))
    assertWeather()
    todo.forEach { preflight(it, lightChecked = true); it.eligible(cfg, System.currentTimeMillis()) }
    return PlanSetup(go, guide, planDitherPx, stationPreflight(stationMode, todo, go), ParkedWait(cfg.optional("waitMinutes") ?: 0.0))
}

internal suspend fun Rig.plan(confirmed: Lighting? = null) {
    updateQueue { Unit }
    val todo = steps.filter { it.remaining() }
    val (go, guide, planDitherPx, station, gap) = validatePlan(todo)
    stationMode = StationMode()
    val link = conn()
    var started = false
    var closed = false
    var lighting = confirmed
    if (guide && external) {
        phd.connect()
        if (todo.any { it.recipe().guideLimits() != null }) require(phd.scale.isFinite() && phd.scale > 0) { "PHD2 · pixel scale" }
        check(phd.state in listOf("Stopped", "Looping", "Selected")) { "PHD2 · stop before plan" }
    }
    try {
        guardedPlan(go) {
            while (true) {
                assertWeather()
                val now = System.currentTimeMillis()
                val pending = steps.nextJobs(now)
                if (pending.isEmpty()) break
                val row = pending.filter { it.eligible(cfg, now) == null }.dispatch(cfg, now)
                if (row == null) {
                    val reason = pending.first().eligible(cfg, now)
                    val safe = link.props["$mount/TELESCOPE_PARK"]?.let { it.on("PARK") && it.state == "Ok" } == true
                    val left = gap.remainingMs(safe, System.nanoTime())
                    if (left == 0L) {
                        val why = if (!safe) tr("未确认停放", "Park not confirmed") else tr("等待已到期或关闭", "Wait expired or disabled")
                        error(tr("当前无可拍序列，已暂停", "No eligible job · paused") + " · " + why + " · " + reason)
                    }
                    log(tr("已停放，等待窗口", "Parked · waiting") + " · " + reason + " · ≤ " + ((left + 999) / 1000) + " s")
                    delay(minOf(15000L, left))
                    continue
                }
                if (lighting == null) lighting = row.lighting()
                if (row.lighting() != lighting) {
                    val reason = tr("照明条件变化，计划已暂停。重新执行前请核对", "Lighting changed. Plan paused. Check before resuming") +
                        " · " + lightInstruction(row.lighting())
                    alarms.raise("PLAN", reason)
                    error(reason)
                }
                gap.resumeWork()
                if (station != null && !started) {
                    started = true
                    sequenceStation(station.opening, true)
                    check(stationStatus(station) == null)
                    watchingStation = station
                    continue
                }
                jobGuideLimits = row.recipe().guideLimits()
                try {
                    runRow(row, row.enabled(cfg, "goto"), planDitherPx)
                } finally {
                    jobGuideLimits = null
                }
            }
            if (cfg.yes("park") && station?.mode?.flats != true) park()
            watchingStation = null
            if (station != null && started) {
                sequenceStation(station.closing, false)
                closed = true
            }
            val ended = steps.filter { it.id in todo.map(Step::id) && it.timedOut(System.currentTimeMillis()) }
            log(
                if (ended.isEmpty()) tr("计划完成", "Plan complete")
                else tr("计划到期，未拍完", "Plan ended early") + " · " + ended.joinToString { it.name + " " + it.progress() },
            )
        }
    } finally {
        watchingStation = null
        departing = null
        activeJob = ""
        if (guide && !external) stopGuide()
        if (started && !closed && station != null) {
            if (station.mode.flats) withContext(NonCancellable) {
                runCatching {
                    if (link === conn()) applyChecked(station.lamp, Setting("FLAT_LIGHT_CONTROL", mapOf("FLAT_LIGHT_OFF" to "On")), 8000)
                }
            }
            log(tr("! 联动中断，立即检查设备与圆顶", "! Station interrupted · check equipment now"))
        }
        if (guide && external) phd.finishPlan()
    }
}

private suspend fun Rig.runRow(row: Step, go: Boolean, planDitherPx: Double?) {
    var s = row
    val r = row.recipe()
    val t = s.target()
    target = t
    val guide = s.enabled(cfg, "autoGuide")
    var until = s.passEnd()
    val ditherEvery = r["ditherN"].toIntOrNull() ?: cfg["ditherEvery"].toIntOrNull() ?: 0
    val driver = engine
    suspend fun beginGuiding(force: Boolean) {
        if (driver === phd) phd.beginPlan(force) else driver.begin(force)
    }
    val verify = r.light && cfg.yes("checkFrames")
    val threshold = if (verify) cfg.optional("solveLimit") else null
    val af = s.enabled(cfg, "autoFocus")
    val hfrCheck = if ("HFRCheckAlgorithm" in r.values) EkosHfr(r) else null
    var hfrDue = false
    val policy = if (af) r.focusPolicy(cfg) else FocusPolicy(null, null, null)
    var lastFocus = 0L
    var referenceTemp: Double? = null
    var hfr: Double? = null
    suspend fun refocus() {
        focus()
        hfrCheck?.focused(requireNotNull(verifiedHfr))
        hfrDue = false
        lastFocus = System.nanoTime()
        referenceTemp = focusTemperature()
        hfr = null
    }
    if (go) {
        if (conn().props["$mount/TELESCOPE_PARK"]?.on("PARK") == true) {
            check(cfg.yes("unpark")) { "PARK" }
            checkSun(t.date())
            assertWeather()
            check(s.blocked(cfg, true) == null) { "ALT / TIME" }
            departing = position() to (System.nanoTime() + 2_000_000_000L)
            check(conn().setAndAwait(prop(mount, "TELESCOPE_PARK"), 90000, "UNPARK" to "On").on("UNPARK"))
        }
        try {
            position()
            slew(t)
        } finally {
            departing = null
        }
    }
    prepare(s)
    if (af) refocus()
    var flipped = false
    suspend fun reframe() {
        r.number("skyPA")?.let {
            val goalPa = if (flipped) (it + 180.0).mod(360.0) else it
            frameTarget(t, goalPa)
        }
        center(t) {
            assertWeather()
            check(s.blocked(cfg, true) == null) { "ALT / TIME" }
            checkSun(t.date())
        }
    }
    if (go && s.enabled(cfg, "align")) reframe()
    if (guide) beginGuiding(false)
    val flatTarget = r.number("flatADU")
    suspend fun adjustFlat(start: Double) =
        if (flatTarget == null) start else flatDuration(start, flatTarget, r.number("flatTol") ?: flatTarget * .05, s)
    var exposure = adjustFlat(s.seconds)
    var dithered = false
    val rgb = if (cfg.yes("liveColor") && r.light) reduction.rgb.apply { reset() } else null
    var stack = if (rgb == null && cfg.yes("liveStack") && r.light) Average(true) else null
    var previous: Frame? = null
    while (s.done < until) {
        if (s.done > row.done && r["skyFlat"] == "1") exposure = adjustFlat(exposure)
        if (s.copy(seconds = exposure).blocked(cfg, go) != null) {
            if (exposure != s.seconds) error("FLAT · HH:mm")
            break
        }
        val now = System.currentTimeMillis()
        if (steps.nextJobs(now).any { it.priority > s.priority && it.eligible(cfg, now) == null }) break
        if (go && cfg.yes("flip")) {
            val side = prop(mount, "TELESCOPE_PIER_SIDE")
            val south = lat < 0
            val wait = flipWaitMs(
                side.on("PIER_WEST"),
                side.on("PIER_EAST"),
                t.date().ha(lon),
                exposure,
                cfg.num("flipOffset"),
                south,
            )
            if (wait != null) {
                if (guide) driver.stop()
                flipped = true
                if (stack != null) stack = Average(true)
                rgb?.reset()
                log(tr("等待中天翻转", "Waiting for flip") + " " + wait / 1000 + " s")
                delay(wait)
                if (s.blocked(cfg, true) != null) break
                slew(t)
                val postSide = if (south) "PIER_WEST" else "PIER_EAST"
                check(prop(mount, "TELESCOPE_PIER_SIDE").on(postSide)) { "FLIP ?" }
                if (af && (cfg.yes("focusFlip") || "RefocusOnMeridianFlip" in r.values)) refocus()
                if (s.enabled(cfg, "align")) reframe()
                if (guide) beginGuiding(true)
            }
        }
        if (af && (hfrDue || policy.due((System.nanoTime() - lastFocus) / 1_000_000, referenceTemp, focusTemperature(), hfr))) {
            if (guide) driver.stop()
            refocus()
            if (guide) beginGuiding(false)
        }
        if (guide) driver.settle()
        if (go) {
            check(position().distance(t.date()) < 2) { "RA / DEC" }
            checkSun(t.date())
        }
        assertWeather()
        if (s.copy(seconds = exposure).blocked(cfg, go) != null) break
        for (change in cameraChanges(r, conn().props, cam))
            check(change.matches(prop(cam, change.property))) { "Δ " + change.property }
        activeJob = s.name + " · " + (s.done + 1) + "/" + (s.planned() ?: "∞")
        log(s.name + "  " + r.kind + "  " + (s.done + 1) + " / " + (s.planned() ?: "∞"))
        // Only create an unknown-exposure marker once the device is ready to receive the command.
        var issued = false
        try {
            coroutineScope {
                val prior = previous
                if (prior != null) launch(Dispatchers.Default) { checkFrame(prior, t) }
                val autoAbort = guide && r.light && cfg.yes("guideAbort") &&
                    conn().props["$cam/CCD_ABORT_EXPOSURE"]?.let { it.writable && "ABORT" in it.fields } == true
                var risk = guideRisk
                var beforeGuide = drift.lastOrNull()
                val result = retryExposure(
                    tr("导星超差，重拍已用尽，请核对曝光", "Guide retries exhausted · review exposure"),
                    beforeRetry = { retry ->
                        log(tr("导星超差中止，等待回稳重拍 ", "Guide spike abort · settling retry ") + "$retry/3")
                        driver.settle()
                        assertWeather()
                        if (go) {
                            check(position().distance(t.date()) < 2) { "RA / DEC" }
                            checkSun(t.date())
                        }
                        s.copy(seconds = exposure).blocked(cfg, go)?.let { error(it) }
                        for (change in cameraChanges(r, conn().props, cam))
                            check(change.matches(prop(cam, change.property))) { "Δ " + change.property }
                    },
                ) {
                    risk = guideRisk
                    beforeGuide = drift.lastOrNull()
                    guideSpike = false
                    jobGuideLimits?.reset()
                    shoot(
                        exposure,
                        mode = r.upload(cfg),
                        sensitivity = r,
                        planStep = s,
                        abortOnDrift = autoAbort,
                        beforeExposure = {
                            val at = System.currentTimeMillis()
                            val control = conn()
                            if (s.copy(seconds = exposure).blocked(cfg, go, at) != null) throw WindowChanged()
                            if (go) {
                                val current = t.date(at)
                                check(position().distance(current) < 2) { "RA / DEC" }
                                checkSun(current, at)
                                if (cfg.yes("flip")) {
                                    val side = prop(mount, "TELESCOPE_PIER_SIDE")
                                    if (flipWaitMs(
                                            side.on("PIER_WEST"),
                                            side.on("PIER_EAST"),
                                            current.ha(lon, at),
                                            exposure,
                                            cfg.num("flipOffset"),
                                            lat < 0,
                                        ) != null
                                    ) throw WindowChanged()
                                }
                            }
                            assertWeather()
                            check(
                                !guide ||
                                    (guiding && jobGuideLimits?.startReady != false && if (external) phd.ready else stable >= 3),
                            ) { "GUIDE" }
                            for (change in cameraChanges(r, control.props, cam))
                                check(change.matches(prop(cam, change.property))) { "Δ " + change.property }
                            r.verifySensorFormat(control.props["$cam/CCD_CAPTURE_FORMAT"])
                            verifiedSlot(s.filter, control.props[cfg["wheel"] + "/FILTER_SLOT"])
                            if (!issued) {
                                deep.review(s.id, null)
                                save(s.copy(pending = true))
                            }
                            issued = true
                        },
                    )
                }
                hfr = result?.takeIf { it.stars.size >= 3 }?.hfr
                val overLimit = jobGuideLimits?.exceeded == true
                val suspect = guide && (overLimit || guideRisk - risk >= 3 || !guiding || (external && !phd.ready))
                var quality = ""
                result?.source?.let { source ->
                    val guidingSamples = drift.let { ds -> ds.drop(ds.indexOfLast { it === beforeGuide } + 1) }
                    if (guide && guidingSamples.isNotEmpty()) {
                        journal.record("GUIDE_RMS  " + sqrt(guidingSamples.map { it.len * it.len }.average()).f(4))
                    }
                    val metrics = buildList {
                        if (suspect) add("! GUIDE")
                        if (guide && guidingSamples.isNotEmpty()) {
                            add("RMS " + sqrt(guidingSamples.map { it.len * it.len }.average()).f())
                        }
                        hfr?.let { add("HFR " + it.f()) }
                        if (flipped) add("FLIP")
                        if (dithered) add("DITHER")
                    }
                    quality = metrics.joinToString(" · ")
                    dithered = false
                }
                val slot = result?.source?.let { deep.recordedSlot(it.name) } ?: s.filter
                val summary = "FRAME  " + s.name + "  " + r.kind + "  F" + slot + "  " + exposure.f(3) + "s  HFR " +
                    (hfr?.f() ?: "—") + "  ★ " + (result?.stars?.size ?: "—") + "  " + (result?.source?.name ?: "LOCAL")
                val record = (if (suspect) "! GUIDE  " else "") + summary + buildString {
                    if (result != null) append("  ·  BG " + result.bg.f(3) + "  ·  SIG " + result.sigma.f(3))
                    quality.split(" · ").filter { it.startsWith("RMS ") }.forEach { append("  ·  " + it) }
                }
                if (suspect) alarms.raise("GUIDE", tr("导星异常，请核对原片", "Review guiding and frames"))
                try {
                    if (overLimit || (suspect && cfg.yes("rejectDrift"))) error(tr("导星超差，核对原片", "Guide drift · review frame"))
                    if (threshold != null) checkFrame(requireNotNull(result), t, threshold)
                    s = s.copy(done = s.done + 1)
                    save(s)
                } catch (e: Exception) {
                    log("! " + record + "  ·  REVIEW")
                    throw e
                }
                log(record + "  ·  OK")
                result?.source?.let { deep.accept(it.name, s.id, quality) }
                lastSuccess = System.currentTimeMillis()
                hfrDue = hfrCheck?.due(hfr) == true
                previous = if (verify && threshold == null) result else null
                if (result != null) rgb?.offer(result, exposure, suspect)
                if (result != null && !suspect) stack?.let {
                    try {
                        it.push(reduction.corrected(result, cfg))
                        displayStack(it)
                    } catch (e: IllegalArgumentException) {
                        log("! STACK  " + e.message)
                    }
                }
            }
        } catch (e: WindowChanged) {
            if (issued) error(tr("重拍前条件变化，请核对上次曝光", "Conditions changed before retry · review previous exposure"))
            continue
        }
        // Preserve guide lock and cadence only if this same light row wins the next pass.
        val following = if (s.done == until && r.light) {
            val at = System.currentTimeMillis()
            steps.nextJobs(at).filter { it.eligible(cfg, at) == null }.dispatch(cfg, at)
        } else null
        if (following?.id == s.id) until = s.passEnd()
        if (s.done < until || s.sameLightSeries(following)) {
            val series = r["series"]
            val count = if (series.isBlank()) s.done.toLong() else steps.filter {
                it.recipe()["series"] == series && it.recipe().light && it.enabled(cfg, "autoGuide") &&
                    (it.recipe()["ditherN"].toIntOrNull() ?: cfg["ditherEvery"].toIntOrNull()) == ditherEvery
            }.sumOf { it.done.toLong() }
            if (guide && following?.enabled(cfg, "autoGuide") != false && planDitherPx != null && ditherEvery > 0 && count % ditherEvery == 0L) {
                driver.dither(planDitherPx)
                dithered = true
            }
            delay(((r.number("gap") ?: 0.0) * 1000).toLong())
        }
    }
    previous?.let { checkFrame(it, t) }
    if (guide && guiding) driver.stop()
}
