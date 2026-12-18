package sky.stratum

import android.os.*
import android.view.*
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import kotlinx.coroutines.*
import java.io.File
import kotlin.math.*

private fun timeMs() = SystemClock.elapsedRealtime()
private fun stats(data:List<Number>):String {
    val s=data.map{it.toDouble()}.sorted()
    if (s.isEmpty()) return "none"
    return "n=${s.size} median=${s[s.size/2].f(1)} p95=${s[ceil(.95*s.size).toInt()-1].f(1)} max=${s.last().f(1)}"
}

suspend fun large(r:Rig,a:MainActivity,report:(String)->Unit)=coroutineScope {
    val metrics=mutableListOf<Double>()
    val listener=Window.OnFrameMetricsAvailableListener{_,m,_->
        val ns=m.getMetric(FrameMetrics.TOTAL_DURATION)
        if(ns>0)metrics.add(ns/1e6)
    }
    withContext(Dispatchers.Main){
        a.setContent{ r.Viewer(Modifier.fillMaxSize(),false){} }
        a.window.addOnFrameMetricsAvailableListener(listener,Handler(Looper.getMainLooper()))
    }
    if(r.get(r.mount,"TELESCOPE_TRACK_STATE")?.on("TRACK_ON")!=true)
        r.write(r.mount,"TELESCOPE_TRACK_STATE","TRACK_ON" to "On")
    delay(1200)
    r.cfg["pulse"]="1000"
    r.calibrate()
    report("calibrated "+r.calibration)
    r.startGuide()
    val ticks=mutableListOf<Long>()
    val monitor=launch {
        var last=r.drift
        while(isActive){
            val cur=r.drift
            if(last!==cur){ticks.add(timeMs());last=cur}
            delay(15)
        }
    }
    try {
        withTimeout(30000){while(ticks.size<5){check(r.guiding){r.note};delay(100)}}
        report("idle guide ms "+stats(ticks.zipWithNext{a,b->b-a}))
        for((w,h) in listOf(8000 to 7500,6248 to 4176).take(if(r.cfg.yes("fastFits")) 2 else 1)){
            r.command(r.cam,"SIMULATOR_SETTINGS","SIM_XRES" to "$w","SIM_YRES" to "$h",
                "SIM_XSIZE" to "3.76","SIM_YSIZE" to "3.76","SIM_SATURATION" to "7")
            r.command(r.cam,"SCOPE_INFO","FOCAL_LENGTH" to if(w==6248)"720" else "920","APERTURE" to "100")
            delay(600)
            r.command(r.cam,"CCD_FRAME","X" to "0","Y" to "0","WIDTH" to "$w","HEIGHT" to "$h")
            if (r.get(r.cam,"CCD_COMPRESSION")?.on("INDI_ENABLED")==true) r.command(r.cam,"CCD_COMPRESSION","INDI_DISABLED" to "On")
            report("start ${w}x$h")
            val first=ticks.lastIndex
            withContext(Dispatchers.Main){metrics.clear()}
            val gain=launch(Dispatchers.Main){
                var i=0
                while(isActive){r.cfg.previewStretch(.6f+(i++%32)*.04f);delay(50)}
            }
            try{
                repeat(2){i->
                    val start=timeMs()
                    var rx=0L
                    var bytes=0L
                    val shot=async(Dispatchers.IO){
                        r.shoot(2.0,stamp={rx=timeMs()-start;bytes=it.length()})!!
                    }
                    if(i==1){
                        delay(250)
                        val at=timeMs()
                        val sol=r.blindSolve()
                        report("overlap WCS ${timeMs()-at} ms RA=${sol.center.ra.f(4)} active=${shot.isActive}")
                        check(abs(sol.center.ra-10.68)<.15 && shot.isActive)
                    }
                    val f=shot.await()
                    report("transport "+r.lastTransfer)
                    report("shot ${i+1} bytes=$bytes rx=$rx ready=${timeMs()-start} ms ${f.w}x${f.h} bin=${f.bin} stars=${f.stars.size} guide=${r.guiding}")
                    check(f.w == w/4 && f.h == h/4 && f.bin==4.0)
                    check(bytes>2880 && bytes%2880==0L)
                    check(r.selected!!.name.endsWith(".fits.fz")==r.cfg.yes("fastFits")) { "Unexpected format: "+r.lastTransfer }
                    check(!r.lastTransfer.contains("fastBytes=0"))
                    check(r.prop(r.cam,"CCD_COMPRESSION").on("INDI_DISABLED"))
                    check(r.guiding){r.history.take(5).toString()}
                    val at=timeMs()
                    val s=r.blindSolve()
                    report("solve ${timeMs()-at} ms RA=${s.center.ra.f(4)} DEC=${s.center.dec.f(4)}")
                    check(abs(s.center.ra-10.68)<.15 && abs(s.center.dec-41.27)<.15)
                    r.selected?.takeIf{it.length()==bytes}?.delete()
                }
                delay(2200)
                check(r.guiding && ticks.size-first >= 4 && timeMs()-ticks.last()<15000) { "Stalled guide" }
                check(ticks.drop(first).zipWithNext{a,b->b-a}.all { it<15000 }) { "Guide gap" }
            }finally{
                gain.cancelAndJoin()
                val samples=ticks.drop(first)
                report("guide ms "+stats(samples.zipWithNext{a,b->b-a})+" tail="+(timeMs()-samples.last()))
                withContext(Dispatchers.Main){
                    r.cfg.finishStretch(1f)
                    report("UI ms "+stats(metrics)+" over100="+metrics.count{it>100})
                }
            }
        }
    }finally{
        monitor.cancel()
        r.stopGuide()
        withContext(Dispatchers.Main){a.window.removeOnFrameMetricsAvailableListener(listener)}
        report(r.history.take(5).toString())
    }
}
