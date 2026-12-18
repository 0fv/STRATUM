package sky.stratum

import android.app.Instrumentation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

// A fresh AVD with a persisted folder chosen in Setup and a dedicated simulator server.
internal suspend fun Instrumentation.settingsSmoke(r: Rig, report: (String) -> Unit,isolated:Boolean=false) {
    check(r.cfg["host"] == "10.0.2.2" && r.cfg["port"] == "18624" && r.cam == "CCD Simulator")
    val folder = requireNotNull(r.photos.tree)
    r.photos.checkFolder(folder)
    check(siteCoordinates(r.cfg.num("lat"), r.cfg.num("lon"), 0) != null)
    val before = r.photos.list(folder)
    check(before.isNotEmpty())
    r.show(r.photos.open(before.first()))
    check(r.image != null)
    report("Site, folder grant and image reopen after restart OK")
    if(isolated){
        check(android.os.Build.MODEL.contains("sdk",true)||android.os.Build.HARDWARE.contains("ranchu"))
        r.cfg["port"]="28624"
    }
    runOnMainSync { r.connect() }
    try {
        withTimeout(15000) {
            while (r.props.map { it.device }.distinct().size < 5) delay(100)
        }
        check(r.props.all { it.device.endsWith(" Simulator") })
        if (r.get(r.cam, "CONNECTION")?.on("CONNECT") != true)
            r.command(r.cam, "CONNECTION", "CONNECT" to "On")
        withTimeout(12000) {
            while (r.get(r.cam, "UPLOAD_SETTINGS") == null || r.get(r.cam, "CCD_EXPOSURE") == null) delay(100)
        }
        val upload = requireNotNull(r.get(r.cam, "UPLOAD_SETTINGS"))
        check(upload.editable && upload.group.isNotBlank() && upload.labels["UPLOAD_PREFIX"]?.isNotBlank() == true)
        report("Driver ${upload.group} / ${upload.label}, ${r.props.count { it.device == r.cam }} properties")
        for (mode in listOf("CLIENT", "BOTH", "LOCAL", "CLIENT", "BOTH")) {
            val count = r.photos.list(folder).size
            val frame = r.shoot(0.5, mode = mode)
            val after = r.photos.list(folder)
            if (mode == "LOCAL") {
                check(frame == null && after.size == count)
            } else {
                check(frame != null && after.size == count + 1)
                val original = requireNotNull(r.selected)
                val item = after.single { it.name == original.name }
                check(item.bytes == original.length())
                val opened = r.photos.open(item)
                check(opened.readBytes().contentEquals(original.readBytes()))
                r.show(opened)
                check(r.image?.w == frame.w && r.image?.h == frame.h)
            }
            report("$mode saved OK, folder size ${after.size}")
        }
        check(r.photos.list(folder).size == before.size + 4)
    } finally {
        r.disconnect()
        if(isolated)r.cfg["port"]="18624"
    }
}
