package sky.stratum

import androidx.compose.runtime.*
import kotlin.math.*
import kotlinx.coroutines.*

class PolarAssistant(private val rig: Rig) {
    private data class Reading(
        val ray: Ray,
        val east: Ray,
        val plate: Plate,
        val time: Long,
        val pointing: Target,
    )

    private val samples = mutableListOf<Reading>()
    private var site = listOf<String>()
    private var pier = ""
    private var autoMode = true
    private var link: Indi? = null
    private var guide: Pair<Ray, Long>? = null
    private var fit: PolarFit? = null
    var count by mutableIntStateOf(0)
    var live by mutableStateOf(false)
    var status by mutableStateOf("")
    var error by mutableStateOf<PolarError?>(null)
    var overlay by mutableStateOf<Pair<Frame, Correction>?>(null)
    var hits by mutableIntStateOf(0)
    var updates by mutableIntStateOf(0)
    private val lat
        get() = rig.cfg.num("lat")

    private val lon
        get() = rig.cfg.num("lon")

    private val goal
        get() = rig.cfg.num("paGoal").also { require(it in .1..30.0) { "0.1–30′" } }

    private val period
        get() = rig.cfg.num("paPeriod").also { require(it in 1.0..60.0) { "1–60 s" } }

    fun reset() {
        guide = null
        link = null
        samples.clear()
        count = 0
        fit = null
        status = ""
        error = null
        overlay = null
        hits = 0
        updates = 0
        pier = ""
        autoMode = true
    }

    private fun checkRig(auto: Boolean) =
        with(rig) {
            check(!guiding && lat in -87.99..87.99 && lon in -180.0..180.0) { "PA · LAT/LON" }
            val config = listOf(cam, mount, cfg["lat"], cfg["lon"])
            if (samples.isEmpty()) {
                site = config
                link = conn()
                autoMode = auto
            }
            check(link === conn()) { tr("连接已改变，请清空重测", "Connection changed · reset") }
            check(config == site) { "PA · RESET" }
            check(get(mount, "TELESCOPE_PARK")?.on("PARK") != true) { "PARK" }
            if (auto || get(mount, "TELESCOPE_TRACK_STATE") != null)
                check(prop(mount, "TELESCOPE_TRACK_STATE").on("TRACK_ON")) {
                    tr("请开启恒星跟踪", "Enable sidereal tracking")
                }
            if (get(mount, "TELESCOPE_TRACK_MODE") != null)
                check(prop(mount, "TELESCOPE_TRACK_MODE").on("TRACK_SIDEREAL")) { "TRACK_SIDEREAL" }
            val side =
                listOf("PIER_EAST", "PIER_WEST")
                    .firstOrNull { get(mount, "TELESCOPE_PIER_SIDE")?.on(it) == true }
                    .orEmpty()
            if (auto) require(side.isNotEmpty()) { "TELESCOPE_PIER_SIDE" }
            if (pier.isEmpty()) pier = side
            check(pier == side) { "PA · PIER" }
            position().also {
                check(it.alt(lat, lon) >= max(10.0, cfg.num("minAlt"))) { "PA · ALT" }
            }
        }

    private fun same(a: Target, b: Target) {
        require(abs((a.ra - b.ra).wrap()) < .3 && abs(a.dec - b.dec) < .05) { "PA · RA/DEC" }
    }

    private suspend fun read(auto: Boolean): Reading =
        with(rig) {
            val pos = checkRig(auto)
            val sec = (cfg.optional("polarExp") ?: cfg.num("exp")).also { require(it in .01..60.0) { "0.01–60 s" } }
            val start = System.currentTimeMillis()
            var mid = start
            val frame = lightShot(sec) { mid = exposureMid(it, start, sec) }
            frame.stars
            overlay = null
            solution = null
            blindResult = null
            selected = null
            image = frame
            val s = if (indexes.ready.isNotEmpty()) blindSolve() else resolve(pos.date(mid, true))
            same(pos, checkRig(auto))
            val ray = s.center.date(mid).horizontal(lat, lon, mid, refract = true)
            val east =
                Target("E", (s.center.ra + 90).mod(360.0), 0.0).date(mid).horizontal(lat, lon, mid, refract = true)
            Reading(ray, east, requireNotNull(s.plate), mid, pos)
        }

    private fun display(r: Reading, axis: Ray) =
        with(rig) {
            val e = fit!!.error(axis)
            val f = image!!
            val stars = f.stars.take(60).map { it - Star(f.w * .5, f.h * .5) }
            val star =
                guide?.let { (ray, time) ->
                    val predicted =
                        ray.rotate(
                            celestialPole(lat),
                            -(r.time - time) * 360.98564736629 / 86400000,
                        )
                    val pixel = r.plate.project(predicted, r.ray, r.east)
                    stars.minBy { (it - pixel).len }.takeIf { (it - pixel).len < 6 }
                } ?: stars.minBy { it.len }
            guide = r.plate.ray(star, r.ray, r.east) to r.time
            overlay = f to correction(r.plate, r.ray, r.east, axis, e, star)
            error = e
            log("PA   ALT " + e.alt.f() + "′   AZ " + e.az.f() + "′   Σ " + e.total.f() + "′")
        }

    suspend fun sample(auto: Boolean = false) =
        with(rig) {
            require(count < 3)
            status = tr("采样", "Sample") + "  0${count+1} / 03"
            val r = read(auto)
            samples.lastOrNull()?.let {
                val delta = (r.pointing.ra - it.pointing.ra).wrap()
                require(
                    abs(delta) in 9.0..31.0 &&
                        abs(it.pointing.dec - r.pointing.dec) < .05 &&
                        it.ray.angle(r.ray) > .5 &&
                        (count < 2 ||
                            delta * (it.pointing.ra - samples.first().pointing.ra).wrap() > 0)
                ) {
                    "PA · RA / DEC"
                }
            }
            if (count == 2) {
                require(r.time - samples.first().time in 1..1800000L) { "PA · 30 min" }
                val model = PolarFit(samples.map { it.ray } + r.ray, lat)
                for ((a, b) in (samples + r).zipWithNext()) {
                    val angle =
                        (b.pointing.ra - a.pointing.ra).wrap() -
                            (b.time - a.time) * 360.98564736629 / 86400000
                    require(a.ray.rotate(model.axis, angle * model.hemi).angle(b.ray) < .25) {
                        "PA · WCS Δ"
                    }
                }
                fit = model
                display(r, model.axis)
            }
            samples.add(r)
            count = samples.size
            status =
                if (count < 3) tr("仅转赤经轴，同向 10–30°", "Rotate RA only · same direction 10–30°")
                else tr("三点完成", "Three points solved")
        }

    suspend fun automatic() =
        with(rig) {
            reset()
            goal
            period
            require(indexes.ready.isNotEmpty()) { tr("请先下载盲解索引", "Download blind indexes first") }
            prop(mount, "TELESCOPE_ABORT_MOTION")
            val step = cfg.num("paStep") * if (cfg.yes("paWest")) -1 else 1
            val start = checkRig(true)
            fun path() =
                polarPath(start, step, lat, lon, cfg.num("minAlt"), System.currentTimeMillis())
            path()
            sample(true)
            for (i in 1..2) {
                currentCoroutineContext().ensureActive()
                val targets = path()
                same(targets[i - 1], checkRig(true))
                status = "RA   " + step.f(1) + "°   ·   $i / 2"
                try {
                    slewOfDate(targets[i])
                } catch (e: Exception) {
                    write(mount, "TELESCOPE_ABORT_MOTION", "ABORT" to "On")
                    throw e
                }
                same(targets[i], checkRig(true))
                sample(true)
            }
            refreshLoop()
        }

    suspend fun refreshLoop(): Unit =
        with(rig) {
            val model = requireNotNull(fit)
            val last = samples.last()
            val limit = goal
            hits = 0
            live = true
            try {
                while (hits < 2) {
                    status = tr("调节底座，保持跟踪", "Adjust base · keep tracking") + "  ·  $hits / 2"
                    val start = System.currentTimeMillis()
                    same(last.pointing, checkRig(autoMode))
                    val r = read(autoMode)
                    same(last.pointing, r.pointing)
                    display(r, model.updated(r.ray, r.time - last.time))
                    updates++
                    hits = if (error!!.total <= limit) hits + 1 else 0
                    if (hits < 2)
                        delay((period * 1000).toLong() - (System.currentTimeMillis() - start))
                }
                log(tr("极轴达标", "Aligned") + "  ≤ " + limit.f() + "′")
            } finally {
                live = false
                status =
                    if (hits == 2) tr("达标 · 建议重测", "Aligned · recheck")
                    else tr("刷新已停止", "Refresh stopped")
            }
        }
}
