package sky.stratum

import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/** Exercise the packaged ARM64 reader and offline name resolution on synthetic WCS frames. */
internal suspend fun annotationChecks(r:Rig,report:(String)->Unit){
    check(android.os.Build.HARDWARE.contains("ranchu")&&!r.online&&!r.busy)
    val p=r.deep
    val s=p.siril
    val file=File(r.dir,"anno-"+java.util.UUID.randomUUID()+".fits")
    val legacy=File(r.dir,"stratum-previous-data.zip")
    suspend fun search(name:String,ra:Double,dec:Double){
        val tags=mapOf("CTYPE1" to "RA---TAN","CTYPE2" to "DEC--TAN",
            "CRPIX1" to "128.5","CRPIX2" to "128.5","CRVAL1" to ra.toString(),
            "CRVAL2" to dec.toString(),"CD1_1" to "-0.001","CD1_2" to "0.0",
            "CD2_1" to "0.0","CD2_2" to "0.001","EQUINOX" to "2000.0")
        writeScience(file,256,256,1,tags){_,_,row->row.fill(0.01f)}
        s.open(listOf(Photo(file.name,file.lastModified(),file.length())))
        s.script="requires 1.4.5\nload input.fit\ncatsearch $name\nclose"
        p.runSiril()
        withTimeout(60000){while(p.running)delay(80)}
        check(p.status.startsWith("✓") && s.log.contains("exact match:") &&
            !s.log.contains("not within the bounds") && s.log.contains("finished successfully")){
            "$name · "+p.status+" "+s.log.takeLast(1500)
        }
        report(s.log.lines().first{it.contains("exact match:")})
        check(file.delete())
    }
    try{
        check(runCatching{s.selectLegacy(byteArrayOf(1).inputStream())}.isFailure && !s.usingLegacy)
        search("M31",10.685,41.269)
        search("NGC7000",314.821,44.529)
        search("IC434",85.254,-2.454)
        search("LdN-1",247.214,-16.109)
        search("Sh2-155",344.182,62.618)
        search("Sirius",101.287,-16.716)
        search("Andromeda",14.049,36.562)
        if(legacy.isFile){
            legacy.inputStream().use{s.selectLegacy(it)}
            check(s.usingLegacy)
            search("Andromeda",12.196,37.431)
            s.clearLegacy()
            search("Andromeda",14.049,36.562)
            report("Personal archive and reset OK")
        }
        report("OFFLINE ANNOTATIONS OK")
    }finally{
        s.clearLegacy()
        file.delete()
    }
}
