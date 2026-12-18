package sky.stratum

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import android.graphics.Bitmap
import android.content.res.AssetManager
import java.io.File
import kotlin.math.*
import kotlinx.coroutines.*

suspend fun benchmark(r:Rig, assets:AssetManager, report:(String)->Unit) {
    val file = File(r.app.cacheDir,"bench.fits")
    assets.open("field.fits").use { src -> file.outputStream().use { src.copyTo(it) } }
    val t = Target("M31",10.68,41.27)
    val refs = reference(r.app.assets.open("guide.bin"),t,2.1)
    delay(1500)
    val times = Array(4){mutableListOf<Double>()}
    val labels = listOf("FITS+stars","preview","hinted","blind")
    var last = 0
    repeat(16){ i ->
        var start = System.nanoTime()
        fun tick(n:Int) {
            val now=System.nanoTime()
            if(i>=4) times[n].add((now-start)/1e6)
            start=System.nanoTime()
        }
        val f=Frame.load(file)
        check(f.stars.size>=8)
        tick(0)
        val b = renderPreview(f, false, 1f+i*.01f)
        tick(1)
        last = b.getPixel(100,100)
        b.recycle()
        val sol=solve(f,t,refs,5.3638)
        tick(2)
        check(abs(sol.center.ra-10.84291)<.02)
        r.image=f
        val blind=r.blindSolve()
        tick(3)
        check(abs(blind.center.ra-10.84291)<.02)
    }
    report("1280x1024 4 warm + 12 runs, pixel=$last stars="+r.image!!.stars.size)
    times.forEachIndexed { i, v ->
        val sorted=v.sorted()
        report(labels[i]+" ms p50="+((sorted[5]+sorted[6])/2).f()+" max="+sorted.last().f())
    }
    val frame = requireNotNull(r.image)
    val moving = List(24) { i ->
        val start = System.nanoTime()
        val bitmap = renderPreview(frame, true, .2f + .15f*i, true)
        check(max(bitmap.width, bitmap.height) <= 512)
        check(bitmap.getPixel(1,1) and 65535 == 0)
        bitmap.recycle()
        (System.nanoTime()-start) / 1e6
    }.sorted()
    report("slider ms p50="+((moving[11]+moving[12])/2).f()+" max="+moving.last().f())
    file.delete()
}

// Render the production viewer with continuous gain changes and concurrent offline solves.
suspend fun stressViewer(r: Rig, a: MainActivity, assets: AssetManager, report:(String)->Unit) {
    val file = File(r.app.cacheDir,"stress.fits")
    assets.open("field.fits").use { src -> file.outputStream().use { src.copyTo(it) } }
    r.show(file)
    val initial = r.cfg.stretch
    val metrics = mutableListOf<Double>()
    val listener = android.view.Window.OnFrameMetricsAvailableListener { _, data, _ ->
        val ns = data.getMetric(android.view.FrameMetrics.TOTAL_DURATION)
        if (ns > 0) metrics.add(ns / 1e6)
    }
    withContext(Dispatchers.Main) {
        a.setContent {
            ConsoleTheme(r.cfg.yes("night")) {
                r.Viewer(androidx.compose.ui.Modifier.fillMaxSize(), false) {}
            }
        }
        delay(1600)
        a.window.addOnFrameMetricsAvailableListener(listener,android.os.Handler(android.os.Looper.getMainLooper()))
    }
    try {
        coroutineScope {
            val solver = launch(Dispatchers.Default) { repeat(12) { r.blindSolve() } }
            withContext(Dispatchers.Main) {
                repeat(120) {
                    r.cfg.previewStretch(.3f + (it % 40)*.08f)
                    delay(33)
                }
                r.cfg.finishStretch(initial)
                delay(300)
            }
            solver.join()
        }
    } finally {
        withContext(Dispatchers.Main) {
            a.window.removeOnFrameMetricsAvailableListener(listener)
            r.cfg.finishStretch(initial)
        }
        file.delete()
    }
    val v = metrics.sorted()
    check(v.isNotEmpty())
    report("viewer+12 solves: frames="+v.size+" duration ms p50="+v[v.size/2].f()+" p95="+v[v.size*95/100].f()+" max="+v.last().f())
}
