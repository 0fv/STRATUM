package sky.stratum

import kotlinx.coroutines.*
import java.io.File

suspend fun Rig.observatoryCheck(t:Target,report:(String)->Unit) {
    check(cfg["host"]=="127.0.0.1" && cfg["port"]=="19625")
    val extra=mapOf("rotator" to "Rotator Simulator","weather" to "Weather Simulator","dome" to "Dome Simulator",
        "cover" to "Dust Cover Simulator","lamp" to "Light Panel Simulator")
    for((k,d) in extra) {
        cfg[k]=d
        if(!prop(d,"CONNECTION").on("CONNECT"))command(d,"CONNECTION","CONNECT" to "On")
    }
    delay(1500)
    report("10 simulators linked")
    stationMode=StationMode(roof=true)
    cfg["dome"]=""
    check(!stationMode.active)
    cfg["dome"]=extra.getValue("dome")
    report("Device change disarmed station OK")
    val table=app.assets.open("orbits.tsv").bufferedReader().useLines { lines -> lines.map { SmallBody.parse(it) }.toList() }
    check(table.size==13134)
    val epoch=scheduleTime("2026-11-14T22:45:17.822Z")
    val iss=orbitFile("""ISS (ZARYA)
1 25544U 98067A   26318.94812294  .00009771  00000+0  18276-3 0  9999
2 25544  51.6323 274.0377 0007413  26.4902 333.6464 15.49382049595126""".toByteArray()).single()
    val omm=orbitFile("""[{"OBJECT_NAME":"ISS","EPOCH":"2026-11-14T22:45:17.822","BSTAR":0.00018276,"INCLINATION":51.6323,"RA_OF_ASC_NODE":274.0377,"ECCENTRICITY":0.0007413,"ARG_OF_PERICENTER":26.4902,"MEAN_ANOMALY":333.6464,"MEAN_MOTION":15.49382049}]""".toByteArray()).single()
    check(iss.j2000(epoch,32.0,119.0,0.0).distance(omm.j2000(epoch,32.0,119.0,0.0))<.001)
    val mpc=orbitFile("""[{"Designation_and_name":"Test orbit","Year_of_perihelion":2026,"Month_of_perihelion":1,"Day_of_perihelion":16.588,"Perihelion_dist":8.1,"e":1.01,"i":120.0,"Peri":30.0,"Node":56.0}]""".toByteArray()).single()
    check(mpc.j2000(epoch,32.0,119.0,0.0).ra.isFinite())
    report("Android SGP4 TLE vs OMM + MPC + 13134 records OK")
    val shutter=cfg["dome"]
    val lamp=cfg["lamp"]
    val cap=cfg["cover"]
    val weather=cfg["weather"]
    val rot=cfg["rotator"]
    cfg["minAlt"]="20";cfg["maxAlt"]="90";cfg["alignExp"]="1"
    for(k in listOf("autoGuide","autoFocus","flip","goto","align","park","unpark","checkFrames","liveStack","watchMount"))cfg[k]="0"
    cfg["lang"]="zh"
    check(db.all().none { it.pending }) { "pending" }
    assertWeather()
    report("Weather OK")
    applyChecked(rot,Setting("ABS_ROTATOR_ANGLE",mapOf("ANGLE" to "12"),.1),60000)
    check(kotlin.math.abs(prop(rot,"ABS_ROTATOR_ANGLE").fields.getValue("ANGLE").toDouble()-12)<.1)
    report("Rotator 12 degrees OK")
    applyChecked(rot,Setting("ABS_ROTATOR_ANGLE",mapOf("ANGLE" to "0"),.1),60000)
    if(!prop(mount,"ON_COORD_SET").on("TRACK"))command(mount,"ON_COORD_SET","TRACK" to "On")
    if(!prop(mount,"TELESCOPE_PARK").on("PARK"))park()
    val flat=Step(name=t.name,ra=t.ra,dec=t.dec,seconds=.5,total=1,filter=0,settings="frameType=FLAT")
    val pending=db.all().filter { it.remaining() }
    if(pending.isEmpty() || pending.all { it.recipe().frame=="FLAT" }) {
        if(pending.isEmpty())db.add(flat)
        stationMode=StationMode(cover=true,flats=true)
        plan()
        check(prop(cap,"CAP_PARK").on("PARK"))
        check(prop(lamp,"FLAT_LIGHT_CONTROL").on("FLAT_LIGHT_OFF"))
        check(steps.none { it.remaining() } && !stationMode.active)
        report("Flat run, cover and lamp off OK")
    }
    cfg["goto"]="1";cfg["unpark"]="1";cfg["park"]="1"
    val first=flat.copy(seconds=1.0,filter=1,settings="frameType=LIGHT;cycles=2;series=00000000-0000-0000-0000-000000000001;pipeline=Track")
    val jobs=listOf(first,first.copy(filter=2))
    val names=mapOf(1 to "L",2 to "R")
    val bundle=schedulePack(jobs,names,"/tmp/STRATUM",emptySet())
    val imported=readPlan(unpackSchedule(bundle.inputStream()),t,names)
    check(imported.size==2 && imported.map { it.planned() }==listOf(2,2))
    if(db.all().none { it.remaining() })db.addAll(imported)
    val expected=db.all().filter { it.remaining() }
    check(expected.all { it.name==t.name && it.recipe().light })
    stationMode=StationMode(roof=true,cover=true)
    report("ESL ZIP read, starting dome")
    plan()
    check(steps.none { it.remaining() } && !stationMode.active)
    val order=history.filter { it.startsWith("FRAME  ") && " LIGHT " in it }.reversed().map { it.substringAfter("  F").substringBefore(' ') }
    if(expected.all { it.done==0 })check(order==listOf("1","2","1","2")) { order.toString() }
    check(prop(shutter,"DOME_SHUTTER").on("SHUTTER_CLOSE"))
    check(prop(shutter,"DOME_PARK").on("PARK"))
    check(prop(mount,"TELESCOPE_PARK").on("PARK"))
    check(prop(cap,"CAP_PARK").on("PARK"))
    report("Sequence order $order and dome shutdown OK")
    try {
        conn().set(weather,"WEATHER_CONTROL","Precip" to "10")
        delay(500)
        conn().set(weather,"WEATHER_REFRESH","REFRESH" to "On")
        withTimeout(10000) { while(weatherIssue()==null) delay(200) }
        check(runCatching { assertWeather() }.isFailure)
        report("Simulated weather warning detected")
    } finally {
        conn().set(weather,"WEATHER_CONTROL","Precip" to "0")
        delay(500)
        conn().set(weather,"WEATHER_REFRESH","REFRESH" to "On")
        withTimeout(10000) { while(weatherIssue()!=null)delay(200) }
    }
    val light=files.first { it.name.contains("M31_1.0s") }
    val destination=File(dir,"TEST-"+System.nanoTime()+".fits")
    val result=reduction.full.integrate(2,"LIGHT",emptySet(),destination,{ light to false }) { _,_-> }
    check(result.toList()==listOf(1280,1024,1))
    check(Frame.load(destination).stars.size>8)
    report("Android native full-size FITS stack OK")
    command(mount,"TELESCOPE_PARK","UNPARK" to "On")
    slew(t)
    val points=listOf(t,Chart(t).offset(.025,.005,"P2"),Chart(t).offset(.005,-.026,"P3"))
    guardedPlan(true) { survey.measure(points) }
    val fit=requireNotNull(survey.model)
    check(fit.rms<5 && survey.valid())
    val corrected=survey.adjusted(t)
    check(t.date().distance(corrected)<.5)
    report("3 point model, RMS="+fit.rms.f(3)+" arcmin")
    slewOfDate(corrected)
    image=lightShot(1.0)
    val pa=resolve(t).plate!!.angle()
    cfg["skyRotate"]="1";cfg["align"]="1"
    frameTarget(t,pa)
    report("PA measurement verified "+pa.f())
    cfg["skyRotate"]="0";cfg["align"]="0"
    park()
    report("FIELD14 OK")
}
