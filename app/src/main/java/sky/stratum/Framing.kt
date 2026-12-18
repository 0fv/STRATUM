package sky.stratum

import kotlin.math.*
import kotlinx.coroutines.delay

fun Plate.angle()=(atan2(-b,-d)/rad).mod(360.0)

// Do not silently cross the zero-degree stop. A driver may take the long
// path and wind cables, even when the sky error is just a few degrees.
fun rotationCommand(current:Double,measured:Double,goal:Double,reversed:Boolean,maxMove:Double):Double {
    val delta=(goal-measured).wrap()*(if(reversed)-1 else 1)
    require(current in 0.0..360.0 && maxMove in .1..180.0 && abs(delta)<=maxMove) { "PA · Δ "+delta.f(1)+"°" }
    return (current+delta).also { require(it in 0.0..360.0 && it!=360.0) { "ROT · 0 / 360°" } }
}

fun Rig.checkFraming() {
    require(cfg.yes("skyRotate") && cfg.yes("goto") && cfg.yes("align")) { "PA · GoTo + Align + ROT" }
    require(cfg.num("paTolerance") in .05..5.0 && cfg.num("paTravel") in .1..180.0) { "PA °" }
    val angle=prop(cfg["rotator"],"ABS_ROTATOR_ANGLE")
    check(angle.editable && !angle.writeOnly && "ANGLE" in angle.fields && angle.state !in setOf("Busy","Alert")) { "ROT" }
}
suspend fun Rig.frameTarget(t:Target,goal:Double) {
    checkFraming()
    val link=conn()
    val device=cfg["rotator"]
    val tolerance=cfg.num("paTolerance")
    var budget=cfg.num("paTravel")
    var previous=Double.POSITIVE_INFINITY
    repeat(4) { i ->
        assertWeather()
        check(link===conn() && !guiding && position().distance(t.date())<2) { "PA · pointing" }
        checkSun(position())
        check(cfg.limits().reject(position(),System.currentTimeMillis())==null) { "PA · ALT" }
        image=lightShot(cfg.num("alignExp"));selected=null
        val solved=resolve(t)
        check(solved.center.distance(t)<1 && solved.markers.size>=8) { "PA · WCS" }
        val pa=requireNotNull(solved.plate).angle()
        val error=abs((goal-pa).wrap())
        log("PA  "+pa.f()+"°   Δ "+error.f()+"°")
        if(error<=tolerance)return
        check(i<3 && error<previous) { "PA · direction / Δ" }
        val p=prop(device,"ABS_ROTATOR_ANGLE")
        val current=p.fields.getValue("ANGLE").toDouble()
        val next=rotationCommand(current,pa,goal,cfg.yes("paReversed"),budget)
        val setting=Setting(p.name,mapOf("ANGLE" to next.toString()),minOf(.05,tolerance*.5))
        assertWeather()
        check(conn()===link && position().distance(t.date())<2)
        calibration=null
        applyChecked(device,setting,120000)
        delay(1500)
        check(setting.matches(prop(device,p.name)))
        budget-=abs(next-current)
        previous=error
    }
}
