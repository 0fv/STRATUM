package sky.stratum

import kotlin.math.*
import kotlinx.coroutines.*

internal data class FocusMemory(val id: String, val position: Int, val temp: Double?)

suspend fun Rig.focus() {
    val d = cfg["focus"]
    val n = "ABS_FOCUS_POSITION"
    val k = "FOCUS_ABSOLUTE_POSITION"
    val link = conn()
    val motor = prop(d, n)
    val start = motor.fields.getValue(k).toDouble().roundToInt()
    val delta = cfg["step"].toInt()
    val slack = cfg["slack"].toIntOrNull() ?: 0
    require(delta in 1..(start / 3) && slack >= 0)
    val binding = listOf(d, cam, cfg["wheel"], get(cfg["wheel"], "FILTER_SLOT")?.fields).joinToString("/")
    val last = focusMemory?.takeIf { it.id == binding }
    val center = predictedFocus(start, delta, last?.position, last?.temp, focusTemperature(), cfg.optional("focusSlope"))
    val spec = motor.numbers[k] ?: NumberSpec()
    fun valid(x: Long) = x in 0L..Int.MAX_VALUE.toLong() && spec.accepts(x.toString())
    val origin = if (valid(center - 3L * delta - slack) && valid(center + 3L * delta)) center else start
    require(valid(origin - 3L * delta - slack) && valid(origin + 3L * delta)) { "AF · range / backlash" }
    suspend fun move(x: Int) {
        check(conn() === link && valid(x.toLong())) { "AF · range" }
        assertWeather()
        val actual = command(d, n, k to x.toString()).fields.getValue(k).toDouble()
        check(abs(actual - x) < 2) { "AF · readback" }
    }
    suspend fun approach(x: Int) {
        if (slack > 0) {
            require(valid(x.toLong() - slack))
            move(x - slack)
        }
        move(x)
    }
    suspend fun measure(x: Int, save: Boolean): Double {
        delay(400)
        assertWeather()
        val frame = lightShot(cfg.num("afExp"))
        val used = frame.focusStars()
        if (used.size < 3) return Double.NaN
        val h = used.map { it.hfr }.median()
        if (save) {
            focusSamples = (focusSamples + FieldSample(x, fieldCells(frame.w, frame.h, used))).sortedBy { it.position }
            curve = (curve + (x to h)).sortedBy { it.first }
            log("HFR  " + h.f() + " px   /   " + x)
        }
        return h
    }
    verifiedHfr = null
    focusNote = ""
    try {
        var step = delta
        for (attempt in 0..1) {
            curve = emptyList()
            focusSamples = emptyList()
            for (i in -3..3) {
                val x = origin + i * step
                if (i == -3) approach(x) else move(x)
                if (!measure(x, true).isFinite() && !measure(x, true).isFinite()) break
            }
            if (curve.size == 7) for (i in 1..2) {
                val best = curve.minBy { it.second }
                val x = when (best) {
                    curve.first() -> best.first.toLong() - step
                    curve.last() -> best.first.toLong() + step
                    else -> break
                }
                if (!valid(x - slack) || !valid(x)) break
                approach(x.toInt())
                if (!measure(x.toInt(), true).isFinite()) break
            }
            val advice = if (curve.size >= 7) adviseFocus(curve, step) else null
            val fit = advice?.fit
            if (fit != null) {
                approach(fit.position)
                val h = measure(fit.position, false)
                if (advice.verified(h)) {
                    verifiedHfr = h
                    focusMemory = FocusMemory(binding, fit.position, focusTemperature())
                    focusNote = "AF  /  " + fit.position + "   R² " + fit.r2.f(2) + "  HFR " + h.f() + " px · " +
                        tr("验焦通过", "Verified") +
                        tr(" · 建议步长 ", " · Suggested step ") + advice.suggested
                    log(focusNote)
                    return
                }
            }
            val next = advice?.suggested ?: max(1, step / 2)
            if (valid(origin - 3L * next - slack) && valid(origin + 3L * next)) step = next
            focusNote = tr("! 对焦曲线或验焦不合格", "! Focus curve or verification failed") + " · ★ / R² · " + step
            log(focusNote)
        }
        error(focusNote)
    } catch (e: Exception) {
        if (e !is CancellationException && runCatching { link === conn() && prop(d, n).state == "Ok" }.getOrDefault(false)) {
            runCatching { move(start) }.onFailure { log("! AF · " + tr("未确认复位", "Restore unconfirmed")) }
        }
        throw e
    }
}

fun Rig.position(): Target {
    val p = prop(mount, coord)
    check(p.state != "Busy" && p.state != "Alert")
    return Target(
        "INDI",
        p.fields.getValue("RA").toDouble() * 15,
        p.fields.getValue("DEC").toDouble(),
    )
}

suspend fun Rig.slew(t: Target) = slewOfDate(t.date())

internal suspend fun Rig.slewOfDate(u: Target) {
    assertWeather()
    checkSun(u)
    cfg.limits().reject(u, System.currentTimeMillis())?.let { error(it) }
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

suspend fun Rig.resolve(hint: Target): Solution {
    solution = null
    blindResult = null
    try {
        return nearby(hint)
    } catch (e: IllegalArgumentException) {
        if (!cfg.yes("fallback") || indexes.ready.isEmpty()) throw e
        return blindSolve()
    }
}

private fun Rig.nearby(hint: Target): Solution {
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

suspend fun Rig.center(t: Target, guard: () -> Unit = {}) {
    val tolDeg = (cfg.optional("alignTol")?.coerceIn(5.0, 300.0) ?: 60.0) / 3600.0
    repeat(5) { i ->
        var retries = if (cfg.yes("retrySolve")) 2 else 0
        var solved: Solution? = null
        while (solved == null) {
            guard()
            image = lightShot(cfg.num("alignExp"))
            selected = null
            try {
                solved = resolve(t)
            } catch (e: IllegalArgumentException) {
                if (retries-- <= 0) throw e
                log(tr("未匹配到星场，重新拍摄解算", "No plate match · retrying") + " · " + e.message)
                delay(1500)
            }
        }
        val c = solved.center
        val dr = (t.ra - c.ra).wrap()
        val dd = t.dec - c.dec
        if (hypot(dr * cos(t.dec * rad), dd) < tolDeg) return
        check(i < 4 && abs(dr) < 3 && abs(dd) < 3) { "WCS Δ" }
        val here = position().date(back = true)
        slew(t.copy(ra = (here.ra + dr).mod(360.0), dec = here.dec + dd))
    }
}

suspend fun Rig.park() {
    survey.clear()
    if (guiding) engine.stop()
    command(mount, "TELESCOPE_PARK", "PARK" to "On", timeout = 240000)
    check(prop(mount, "TELESCOPE_PARK").on("PARK"))
    log(tr("已停放", "Parked"))
}
