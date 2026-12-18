package sky.stratum

import android.content.res.AssetManager
import android.os.*
import android.view.*
import java.io.*
import java.net.*
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Instrumentation only. A shared paced link, with at most one 32 KiB chunk in flight.
class SharedWire(val mbps:Int=40) {
    private val lock=Mutex()
    private var end=0L
    suspend fun write(out:OutputStream,bytes:ByteArray) {
        for (i in bytes.indices step 32768) lock.withLock {
            val size=min(32768,bytes.size-i)
            end=max(end,System.nanoTime()-1000000)+size*8000L/mbps
            delay((end-System.nanoTime())/1000000)
            out.write(bytes,i,size)
        }
    }
}

class GuideReplay(val wire:SharedWire, val guideMs:Long=500, val width:Int=640) {
    init { require(width in setOf(320,640,1280)) }
    val height=width*3/4
    val fitsSize=2880*((width*height*2+2879)/2880+1)
    val stopped=CompletableDeferred<Unit>()
    val main=Channel<String>(32)
    val links=Channel<Socket>(5)
    private val commands=Channel<String>(32)
    private val stars=mutableMapOf<Pair<Int,Int>,ByteArray>()
    val exposures=java.util.concurrent.CopyOnWriteArrayList<Long>()
    @Volatile var pulses=0
    private fun fits(x:Int,y:Int):ByteArray = stars.getOrPut(x to y) {
        val header=listOf("SIMPLE  =                    T","BITPIX  =                   16",
            "NAXIS   =                    2","NAXIS1  =             $width","NAXIS2  =            $height","END")
            .joinToString("") { it.padEnd(80) }.padEnd(2880)
        val data=java.nio.ByteBuffer.allocate(fitsSize)
        data.put(header.toByteArray())
        for(i in 0..29) for(u in -6..6) for(v in -6..6) {
            val at=(32+i*87%(width-70)+u+x)+(36+i*53%(height-70)+v+y)*width
            data.putShort(2880+2*at,((24000-i*410)*exp(-(u*u+v*v)/4.0)).toInt().toShort())
        }
        Base64.getEncoder().encode(data.array())
    }
    private val finish = CompletableDeferred<Unit>()
    suspend fun commandsDone(){finish.complete(Unit); stopped.await()}
    suspend fun awaitFinish()=finish.await()
    suspend fun route(input:BufferedReader) {
        while(true) {
            val line=input.readLine() ?: break
            if ("device='Fuji'" in line) main.send(line) else commands.send(line)
        }
    }
    suspend fun serve(server:ServerSocket,send:(String)->Unit) = coroutineScope {
        fun number(device:String,name:String,keys:List<String>) {
            val fields=keys.joinToString(""){"<defNumber name='$it'>0</defNumber>"}
            send("<defNumberVector device='$device' name='$name' state='Ok' perm='rw'>$fields</defNumberVector>")
        }
        number("Guide","CCD_EXPOSURE",listOf("CCD_EXPOSURE_VALUE"))
        for(axis in listOf("WE","NS")) number("Mount","TELESCOPE_TIMED_GUIDE_$axis",axis.map{"TIMED_GUIDE_$it"})
        var x=0.0
        var y=0.0
        var count=0
        var image:Socket?=null
        try {
            launch {
                repeat(5) {
                    val socket=server.accept()
                    val lines=socket.getInputStream().bufferedReader()
                    check("Guide" in lines.readLine() && "enableBLOB" in lines.readLine())
                    socket.getOutputStream().write("<defBLOBVector device='Guide' name='CCD1' state='Ok' perm='ro'><defBLOB name='CCD1'/></defBLOBVector>".toByteArray())
                    links.send(socket)
                }
            }
            while(isActive) {
                val line=commands.receive()
                fun ack()=send(line.replace("newNumberVector","setNumberVector").replace(" device="," state='Ok' device="))
                if("TIMED_GUIDE_" in line) {
                    val match=Regex("TIMED_GUIDE_([NEWS])'>([0-9]+)").find(line)!!
                    val ms=match.groupValues[2].toLong()
                    delay(ms)
                    val delta=ms*.01
                    when(match.groupValues[1]) {
                        "W" -> x-=delta
                        "E" -> x+=delta
                        "N" -> y+=delta
                        "S" -> y-=delta
                    }
                    if(count>5) pulses++
                    ack()
                } else if("CCD_EXPOSURE" in line) {
                    val start=System.nanoTime()
                    exposures.add(start)
                    delay(guideMs)
                    if (count>=5) x+=.75
                    val payload=fits(x.roundToInt(),y.roundToInt())
                    val current=image ?: links.receive().also { image=it }
                    val out=current.getOutputStream()
                    ack()
                    out.write("<setBLOBVector device='Guide' name='CCD1' state='Ok'><oneBLOB name='CCD1' format='.fits' size='$fitsSize'>".toByteArray())
                    wire.write(out,payload)
                    out.write("</oneBLOB></setBLOBVector>".toByteArray())
                    if(++count<=4){current.close(); image=null}
                }
            }
        } finally { image?.close(); stopped.complete(Unit) }
    }
}

class LoadProbe(val r:Rig,val a:MainActivity,val assets:AssetManager,val report:(String)->Unit) {
    val guide=GuideReplay(SharedWire())
    val frames=mutableListOf<Long>()
    val listener=Window.OnFrameMetricsAvailableListener { _,m,_ ->
        frames.add(m.getMetric(FrameMetrics.TOTAL_DURATION)/1000000)
    }
    lateinit var field:Frame
    private fun stats(ns:List<Long>):String {
        val list=ns.sorted()
        check(list.isNotEmpty())
        return "n=${list.size} median=${list[list.size/2]} p95=${list[ceil(.95*list.size).toInt()-1]} max=${list.last()}"
    }
    fun intervals()=guide.exposures.toList().zipWithNext{a,b->(b-a)/1000000}
    suspend fun start() {
        r.cfg["guide"]="Guide"
        r.cfg["mount"]="Mount"
        r.cfg["guideExp"]="0.5"
        r.cfg["pulse"]="500"
        val file=File(r.app.cacheDir,"blind8.fits")
        assets.open("field.fits").use { src -> file.outputStream().use { src.copyTo(it) } }
        field=Frame.load(file)
        check(4110 in r.indexes.ready)
        r.calibrate()
        report("calibrated "+r.calibration)
        r.startGuide()
        withTimeout(18000) { while (r.drift.size<7) {check(r.guiding){r.note};delay(50)} }
        report("idle guide ms "+stats(intervals().drop(5)))
        withContext(Dispatchers.Main){a.window.addOnFrameMetricsAvailableListener(listener,Handler(Looper.getMainLooper()))}
    }
    suspend fun shot(id:String,ticks:AtomicLong):Frame=coroutineScope {
        val first=guide.exposures.lastIndex
        val pulse=guide.pulses
        val solves=mutableListOf<Long>()
        val ranges=mutableListOf<LongRange>()
        withContext(Dispatchers.Main){frames.clear()}
        val slider=launch(Dispatchers.Main) {
            var n=0
            while(isActive){r.cfg.previewStretch(.75f+(n++%24)*.025f);delay(50)}
        }
        val solver=launch(Dispatchers.Default) {
            while(isActive) {
                val start=System.nanoTime()
                val sol=r.blindSolve(field,false)
                check(abs(sol.center.ra-10.84291)<.02 && abs(sol.center.dec-41.2671)<.02)
                val end=System.nanoTime()
                solves.add((end-start)/1000000)
                ranges.add(start..end)
                yield()
            }
        }
        try {
            val result=requireNotNull(r.shoot(.5))
            withTimeout(4000){while(r.rawDrawNs<ticks.get()) delay(10)}
            val end=System.nanoTime()
            solver.cancelAndJoin()
            slider.cancelAndJoin()
            withTimeout(4000){while(guide.exposures.last()<end) {check(r.guiding){r.note};delay(10)}}
            val gaps=intervals().drop(first)
            val overlap=ranges.count { it.last>=ticks.get() && it.first<=r.firstDrawNs }
            report("$id WCS ms "+stats(solves)+" duringQuick=$overlap")
            report("$id gapsOver2s="+gaps.count{it>2000})
            report("$id guide ms "+stats(gaps)+" intervals=$gaps pulses=${guide.pulses-pulse}")
            withContext(Dispatchers.Main){report("$id UI ms "+stats(frames)+" over100="+frames.count{it>100})}
            check(overlap>0 && r.guiding && guide.pulses>pulse)
            result
        } finally {
            solver.cancelAndJoin()
            slider.cancelAndJoin()
            withContext(Dispatchers.Main){r.cfg.finishStretch(1f)}
        }
    }
    suspend fun stop() {
        guide.commandsDone()
        r.stopGuide()
        withContext(Dispatchers.Main){a.window.removeOnFrameMetricsAvailableListener(listener)}
    }
}
