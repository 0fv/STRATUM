package sky.stratum
import android.app.NotificationManager
import android.app.Instrumentation
import android.provider.MediaStore
import java.io.File
import kotlinx.coroutines.*

internal suspend fun Instrumentation.releaseChecks(r:Rig,report:(String)->Unit){
    check(!r.online&&!r.trying&&!r.guiding)
    val c=r.cfg
    val profile="check-"+System.currentTimeMillis()
    val keys=c.profileKeys+listOf("lastAlert","alarmLog","profile","skyRotate","exp","count","alerts","lat","lon","goto","flip","readout")
    val saved=keys.associateWith {c[it]}
    val old=c["photoTree"]
    val original=r.db.all()
    fun confirm(msg:String,b:Boolean){check(b){msg};report(msg)}
    try{
        c["profile"]=profile;c["engine"]="PHD2";c["captureFormat"]="RAW"
        confirm("Missing profile leaves PHD2 + RAW intact",!c.profile(false)&&c["engine"]=="PHD2"&&c["captureFormat"]=="RAW")
        c["cam"]="CCD Simulator";c["lat"]="31.2";c["lon"]="121.4"
        check(c.profile(true))
        c["cam"]="unsaved";c["engine"]="INTERNAL"
        c.saveAs(profile+"-copy",c.snapshot(profile))
        c.saveAs(profile+"-new",c.snapshot(profile+"-copy"),profile+"-copy")
        c["profile"]=profile+"-new"
        confirm("Restore, copy, rename",c.profile(false)&&c["engine"]=="PHD2"&&r.cam=="CCD Simulator"&&profile+"-copy" !in c.names())
        confirm("Preflight reports missing INDI, available site and local storage",r.checks().let { !it.first().ok && it[6].ok && it[10].ok })
        val now=System.currentTimeMillis()
        c["goto"]="0"
        val first=Step(9000,"M 31",10.68,41.26,2.0,10,0,settings="startAt="+java.time.Instant.ofEpochMilli(now+600000))
        val prediction=r.project(now,listOf(first),3.0).single()
        confirm("Wait + readout estimation",prediction.waitMs==600000L&&prediction.end-prediction.start==50000L)
        c["goto"]="1";c["flip"]="1";c["lon"]=(-first.target().date(now).ha(0.0)-1).wrap().toString()
        val transit=r.project(now,listOf(first.copy(settings="",seconds=60.0)),0.0).single()
        confirm("Meridian indicator",transit.flip!=null)
        c["goto"]="0"
        val fixture=File(r.dir,"proof-M31.fits")
        r.app.assets.open("practice.fits").use {a->fixture.outputStream().use {a.copyTo(it)}}
        val p=Photo(fixture.name,fixture.lastModified(),fixture.length())
        r.target=Target("M 45",56.0,24.0)
        r.show(fixture,p)
        confirm("FITS header independent from target",r.viewInfo?.coords?.contains("41 16")==true&&r.target.name=="M 45")
        val d=r.deep
        suspend fun done(){withTimeout(60000){while(d.running)delay(40)};check(!d.status.startsWith("!")){d.status}}
        d.begin(listOf(p),quickEdit=true);done()
        confirm("Single photo enters editor directly",d.page==4&&d.output?.isFile==true&&d.current?.source==d.output)
        d.change(d.edit.set(3,14.0));val look=d.saveLook();d.change(Edit());d.loadLook(look)
        confirm("Develop preset + undo",d.edit.values[3]==14.0&&d.history.isNotEmpty())
        d.undo();confirm("Undo restores original stretch",d.edit.values[3]==8.0)
        d.redo()
        confirm("Redo restores stretch",d.edit.values[3]==14.0)
        d.undo()
        val prior=d.edit
        d.change(prior.set(3,11.0),false)
        d.commitEdit(prior)
        confirm("Slider branches history",d.redoHistory.isEmpty())
        val legacy=org.json.JSONObject(look).apply {
            put("grade",org.json.JSONArray(Grade.defaults.take(56).toMutableList().apply { set(0,5.0) }))
        }
        d.loadLook(legacy.toString())
        confirm("Legacy grade migrated",d.edit.grade.v.size==64 && d.edit.grade.at(0)==5.0 && d.edit.grade.at(63)==1.0)
        d.undo()
        check(d.redoHistory.isNotEmpty())
        d.open(File(d.root,d.id));done()
        confirm("Restored project clears redo",d.redoHistory.isEmpty())
        d.change(Edit())
        d.undo()
        check(d.redoHistory.isNotEmpty())
        d.begin(listOf(p),quickEdit=true);done()
        confirm("New project clears redo",d.redoHistory.isEmpty())
        d.mode=StackMethod.LINEAR_FIT.code
        d.page=3
        delay(600)
        d.integrate();done()
        confirm("Linear Fit page and integration",d.page==4 && d.output?.isFile==true)
        d.directExport(false);done()
        val fileName=d.status.substringAfterLast("/")
        val res=r.app.contentResolver
        val bytes=res.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,arrayOf("_size"),"_display_name=? AND is_pending=0",arrayOf(fileName),null)?.use {if(it.moveToFirst())it.getLong(0) else 0L}?:0L
        confirm("JPEG saved into Pictures/STRATUM and verified: $bytes bytes",bytes>1000)
        d.close()
        confirm("Preserved original + queue + photo destination",fixture.length()==2629440L && original==r.db.all() && old==c["photoTree"])
        c["alerts"]="1"
        r.alarms.raise("TEST","Release check")
        delay(800)
        val manager=r.app.getSystemService(NotificationManager::class.java)
        confirm("Alert notification posted",manager.activeNotifications.any {it.id==44})
        r.alarms.acknowledge()
        val name="sample-"+System.currentTimeMillis()+".fits"
        val metadata=android.content.ContentValues().apply {
            put("_display_name",name)
            put("mime_type","application/octet-stream")
            put("relative_path","Download/STRATUM/")
        }
        val source=requireNotNull(res.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,metadata))
        requireNotNull(res.openOutputStream(source)).use {out->fixture.inputStream().use {it.copyTo(out)}}
        r.importFrames(listOf(source))
        withTimeout(12000){while(r.busy)delay(50)}
        val imported=r.files.single {it.name.endsWith(name)}
        confirm("Original import is byte-exact and destination unchanged",imported.readBytes().contentEquals(fixture.readBytes())&&c["photoTree"]==old)
        java.net.ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1")).use { server->
            server.soTimeout=12000
            c["host"]="127.0.0.1";c["port"]=server.localPort.toString()
            runOnMainSync {r.connect()}
            try{
                server.accept().use {
                    withTimeout(5000){while(!r.online)delay(50)}
                    r.run("PRACTICE"){delay(60000)}
                    delay(500)
                }
                withTimeout(6000){while(r.online||r.busy)delay(50)}
                confirm("Lost link cancels task and posts INDI alert",r.trying && "INDI" in r.alarms.latest)
                server.accept().use {
                    withTimeout(5000){while(!r.online)delay(50)}
                    confirm("Reconnect does not auto-run queue",!r.busy && original==r.db.all())
                    r.disconnect()
                }
            }finally{if(r.trying)r.disconnect();r.alarms.acknowledge()}
        }
        report("RELEASE CHECKS OK")
    }finally{
        c.batch(saved,listOf(profile,profile+"-new").flatMap {n->c.profileKeys.map {"p.$n.$it"}+"used.$n"}.toSet())
        c.prefs.edit().commit()
    }
}
