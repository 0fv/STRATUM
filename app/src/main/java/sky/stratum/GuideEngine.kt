package sky.stratum

import android.os.SystemClock
import androidx.compose.runtime.*
import java.io.*
import java.net.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.*
import kotlin.math.*

interface GuideEngine {
    suspend fun begin(force:Boolean=false)
    suspend fun settle()
    suspend fun dither(amount: Double)
    suspend fun stop()
}

internal class InternalGuide(private val r:Rig):GuideEngine {
    override suspend fun begin(force:Boolean) {
        if(force || r.calibration==null) r.calibrate()
        r.startGuide()
        settle()
    }
    override suspend fun settle()=r.settle()
    override suspend fun dither(amount: Double)=r.localDither(amount)
    override suspend fun stop()=r.endLocal()
}

// One reader per TCP connection. Events may arrive before their RPC replies.
private class Rpc(private val scope:CoroutineScope, val events:(JSONObject)->Unit,
                  val lost:(Rpc)->Unit):Closeable {
    private val socket=Socket()
    private val serial=AtomicInteger()
    private val waiting=ConcurrentHashMap<Int,CompletableDeferred<JSONObject>>()
    suspend fun open(host:String,port:Int)=withContext(Dispatchers.IO) {
        socket.connect(InetSocketAddress(host,port),5000)
        socket.tcpNoDelay=true
        socket.keepAlive=true
        scope.launch {
            try {
                val input=socket.getInputStream().bufferedReader()
                while(isActive) {
                    val line=input.readLine()?:break
                    check(line.length<=1048576)
                    val msg=JSONObject(line)
                    if(msg.has("Event"))events(msg)
                    else waiting[msg.optInt("id",-1)]?.complete(msg)
                }
            } catch(_:Exception) {
            } finally { close(); lost(this@Rpc) }
        }
    }
    suspend fun call(name:String,args:Any=JSONArray()):Any {
        val id=serial.incrementAndGet()
        val answer=CompletableDeferred<JSONObject>()
        waiting[id]=answer
        try {
            val line=JSONObject().put("method",name).put("params",args).put("id",id).toString()+"\r\n"
            synchronized(socket){socket.getOutputStream().write(line.toByteArray())}
            val msg=withTimeout(12000){answer.await()}
            if(msg.has("error"))error("PHD2 · "+msg.optJSONObject("error")?.optString("message"))
            return msg.get("result")
        } finally {waiting.remove(id)}
    }
    override fun close(){
        runCatching{socket.close()}
        waiting.values.forEach{it.completeExceptionally(IOException("PHD2 offline"))}
    }
}

class PhdGuide(private val r:Rig):GuideEngine {
    @Volatile private var link:Rpc?=null
    private val gate=Mutex()
    // Only the connection that acknowledged this plan's guide request may auto-stop it.
    @Volatile private var planLink:Rpc?=null
    @Volatile private var planRequest=false
    var stopping by mutableStateOf(false)
        private set
    private var watcher:Job?=null
    private var endpoint=""
    private var snapshot:Target?=null
    private var control:Indi?=null
    private var identityChanged=false
    val needsReview get()=review
    private fun samePointing():Boolean = runCatching {
        val a=requireNotNull(snapshot)
        val b=r.position()
        control===r.conn() && r.prop(r.cam,"CCD_EXPOSURE").state!="Alert" &&
            hypot((a.ra-b.ra).wrap()*cos(Math.toRadians(a.dec)),a.dec-b.dec)<0.1
    }.getOrDefault(false)
    private fun rememberPointing(){
        control=runCatching {r.conn()}.getOrNull()
        snapshot=runCatching {r.position()}.getOrNull()
    }
    private var equipment=""
    private var profileId=-1
    var frameSize by mutableStateOf("")
    var profile by mutableStateOf("")
    var state by mutableStateOf("Offline")
    var connected by mutableStateOf(false)
    var calibrated by mutableStateOf(false)
    var scale by mutableDoubleStateOf(0.0)
    var star by mutableStateOf<android.graphics.Bitmap?>(null)
    @Volatile var sample:((Int,Double,Long)->Unit)?=null
    @Volatile private var pending:CompletableDeferred<Unit>?=null
    @Volatile private var lastStep=0L
    @Volatile private var good=0
    private var review by mutableStateOf(false)
    @Volatile private var owned=false
    @Volatile private var reconnecting=false
    val ready get()=connected && calibrated && !review && !reconnecting && state=="Guiding" &&
        pending==null && good>=3 && SystemClock.elapsedRealtime()-lastStep < maxOf(8000L,(r.cfg.num("guideExp")*4000).toLong())
    private fun event(o:JSONObject){
        when(o.optString("Event")){
            "AppState" -> state=o.optString("State")
            "StartCalibration" -> state="Calibrating"
            "CalibrationComplete" -> calibrated=true
            "CalibrationFailed","LockPositionLost","StarLost" -> {state="LostLock";good=0;r.alarms.raise("PHD2",o.optString("Event"))}
            "Paused" -> {state="Paused";good=0}
            "GuidingStopped","LoopingExposuresStopped" -> {
                state="Stopped";good=0
                // An externally ended session may be followed by someone else's guide request.
                if(planRequest && o.optString("Event")=="GuidingStopped")planLink=null
            }
            "Settling" -> state="Settling"
            "SettleDone" -> {
                if(o.optInt("Status",-1)==0){state="Guiding";pending?.complete(Unit)}
                else {state="Failed";pending?.completeExceptionally(IOException(o.optString("Error","PHD2 settle")))}
            }
            "GuideStep" -> {
                val x=o.optDouble("RADistanceRaw")
                val y=o.optDouble("DECDistanceRaw")
                if(!x.isFinite() || !y.isFinite())return
                lastStep=SystemClock.elapsedRealtime()
                sample?.invoke(o.optInt("Frame"),o.optDouble("Time"),System.nanoTime())
                val v=Star(x,y)
                if(pending==null)state="Guiding"
                val withinLimit=r.jobGuideLimits?.sample(v.len,scale)!=false
                good=if(v.len<=1.5 && withinLimit)good+1 else 0
                if(good==0) r.guideRisk++
                r.drift=(r.drift+v).takeLast(100)
            }
        }
    }
    private fun offline(c:Rpc) {
        synchronized(this){
            if(link!==c)return
            link=null
            connected=false
            good=0
            state="Offline"
            if(pending!=null || planRequest)review=true
            pending?.completeExceptionally(IOException("PHD2 offline"))
            if(planRequest)r.stop()
            if(owned){reconnecting=true;r.alarms.raise("PHD2",r.tr("导星连接中断","Guide disconnected"))}
        }
        c.close()
    }
    internal fun simulateLinkLoss(){
        check(profile=="Stratum-Sim · Simulator/On Camera")
        rpc().close()
    }
    private fun rpc()=requireNotNull(link){"PHD2 offline"}
    private fun address()=r.cfg["phdHost"].trim().ifEmpty{r.cfg["host"].trim()}
    private fun port()=r.cfg["phdPort"].toInt().also{require(it in 1..65535)}
    private suspend fun open(recover:Boolean, simulatorOnly:Boolean=false) {
        val key=address()+":"+port()
        if(recover)check(key==endpoint)
        lateinit var c:Rpc
        c=Rpc(r.scope,{if(link===c)event(it)},::offline)
        link=c
        try {
            c.open(address(),port())
            val p=c.call("get_profile") as JSONObject
            if(simulatorOnly)check(p.getString("name")=="Stratum-Sim")
            val id=p.getInt("id")
            if(recover && profileId!=id){review=true;identityChanged=true;error("PHD2 profile changed")}
            if(!recover && c.call("get_connected")!=true)c.call("set_connected",JSONArray().put(true))
            check(c.call("get_connected")==true){"PHD2 equipment"}
            val devices=c.call("get_current_equipment") as JSONObject
            val identity=listOf("camera","mount").joinToString("/") { devices.optJSONObject(it)?.optString("name").orEmpty() }
            if(recover && identity!=equipment){review=true;identityChanged=true;error("PHD2 devices changed")}
            identityChanged=false
            equipment=identity
            endpoint=key
            profileId=id
            frameSize=""
            profile=p.getString("name")+" · "+identity
            calibrated=c.call("get_calibrated")==true
            scale=runCatching{(c.call("get_pixel_scale") as Number).toDouble()}.getOrDefault(0.0)
            state=c.call("get_app_state").toString()
            if(recover) {
                if(state!="Guiding" || !calibrated || !samePointing() ||
                    (c.call("get_exposure") as Number).toInt()!=(r.cfg.num("guideExp")*1000).toInt())review=true
                good=0
            }
            check(link===c)
            connected=true
            reconnecting=false
            if(review)r.log(r.tr("请核对 PHD2 状态","Verify PHD2 state"))
        } catch(e:Exception){offline(c);throw e}
    }
    suspend fun connect(simulatorOnly:Boolean=false)=gate.withLock {
        if(connected && endpoint!=address()+":"+port()){
            check(!owned)
            detach()
        }
        if(!connected)open(owned,simulatorOnly)
        if(watcher?.isActive!=true)watcher=r.scope.launch {
            while(isActive){
                delay(3000)
                val c=link
                if(c!=null && connected) {
                    try {
                        val actual=c.call("get_app_state").toString()
                        if(actual=="Guiding" && frameSize.isEmpty()) runCatching {
                            val size=c.call("get_camera_frame_size") as JSONArray
                            if(link===c && size.getInt(0)>0 && size.getInt(1)>0)
                                frameSize="${size.getInt(0)} × ${size.getInt(1)}"
                        }
                        if(link===c && pending==null && (!owned || actual!="Guiding")){
                            good=0
                            state=actual
                        }
                    } catch(_:Exception){offline(c)}
                } else if(c==null && owned && !review) {
                    runCatching { gate.withLock {if(!connected && owned)open(true)} }
                }
            }
        }
    }
    // Explicit user confirmation after checking the remote instance by hand.
    fun releaseStopped(){
        check((!connected || review) && owned && !stopping)
        clearOwnership()
        detach()
    }
    fun detach(){
        watcher?.cancel()
        watcher=null
        link?.let{offline(it)}
        star=null
    }
    private suspend fun request(name:String,params:JSONObject,plan:Boolean=false) {
        val done=CompletableDeferred<Unit>()
        check(pending==null)
        pending=done
        good=0
        try {
            params.put("settle",JSONObject().put("pixels",1.5).put("time",4).put("timeout",90))
            val c=rpc()
            c.call(name,params)
            if(plan)planLink=c
            withTimeout(240000){done.await()}
        } finally {pending=null}
    }
    override suspend fun begin(force:Boolean)=beginSession(force,false)
    internal suspend fun beginPlan(force:Boolean)=beginSession(force,true)
    private suspend fun beginSession(force:Boolean,plan:Boolean) {
        connect()
        gate.withLock {
            check(!review && endpoint==address()+":"+port()){"PHD2 · verify / stop"}
            val c=rpc()
            val ms=(r.cfg.num("guideExp")*1000).toInt()
            val allowed=c.call("get_exposure_durations") as JSONArray
            require((0 until allowed.length()).any{allowed.getInt(it)==ms}){"PHD2 exposure ms: $allowed"}
            if(plan) {
                check(!owned && c.call("get_app_state") in listOf("Stopped","Looping","Selected")) { "PHD2 · stop before plan" }
                verifyIdentity(c)
            }
            if(force && !plan && state!="Stopped")stopCapture()
            c.call("set_exposure",JSONArray().put(ms))
            rememberPointing()
            planRequest=plan
            owned=true
            r.guiding=true
            r.drift=emptyList()
            request("guide",JSONObject().put("recalibrate",force),plan)
            calibrated=true
        }
        settle()
    }
    override suspend fun settle(){
        withTimeout(120000){
            while(!ready || r.jobGuideLimits?.startReady==false){check(owned && !review){"PHD2 · verify / stop"};delay(100)}
        }
    }
    // Manual requests use the current UI value. Plans pass their validated snapshot.
    suspend fun dither() = dither(r.ditherAmount())
    override suspend fun dither(amount: Double){
        settle()
        gate.withLock {request("dither",JSONObject().put("amount",amount).put("raOnly",false))}
        settle()
    }
    suspend fun pause(paused:Boolean){
        check(!review && owned)
        rpc().call("set_paused",JSONArray().put(paused))
        good=0
        state=if(paused)"Paused" else "Resuming"
    }
    private suspend fun stopCapture(c:Rpc=rpc()){
        c.call("stop_capture")
        withTimeout(16000){while(c.call("get_app_state")!="Stopped")delay(200)}
        state="Stopped"
    }
    private fun clearOwnership(){
        planRequest=false
        planLink=null
        review=false
        owned=false
        reconnecting=false
        r.guiding=false
    }
    private suspend fun verifyIdentity(c:Rpc){
        val id=(c.call("get_profile") as JSONObject).getInt("id")
        val devices=c.call("get_current_equipment") as JSONObject
        val pair=listOf("camera","mount").joinToString("/") {devices.optJSONObject(it)?.optString("name").orEmpty()}
        check(c===link && connected && !identityChanged && id==profileId && equipment==pair &&
            endpoint==address()+":"+port()) { "PHD2 · verify equipment" }
    }
    // Never reconnect to send an automatic stop. An ambiguous response needs operator review.
    internal suspend fun finishPlan(){
        if(!planRequest || !owned)return
        stopping=true
        try {
            withContext(NonCancellable) {
                try {
                    withTimeout(10000) {
                        gate.withLock {
                            val c=rpc()
                            verifyIdentity(c)
                            if(c.call("get_app_state")!="Stopped"){
                                check(c===planLink)
                                stopCapture(c)
                            }
                            state="Stopped"
                            clearOwnership()
                        }
                    }
                    r.log(r.tr("PHD2 已确认停止","PHD2 stopped"))
                } catch(e:Exception) {
                    review=true
                    val message=r.tr("PHD2 停止未确认，请核对主机并停止导星","PHD2 stop unconfirmed. Check the host and stop guiding")
                    r.log(message)
                    r.alarms.raise("PHD2 STOP",message)
                }
            }
        } finally {
            planLink=null
            planRequest=false
            stopping=false
        }
    }
    override suspend fun stop(){
        pending?.completeExceptionally(IOException("PHD2 stop"))
        if(!connected && !planRequest)connect()
        gate.withLock {
            val c=rpc()
            verifyIdentity(c)
            if(c.call("get_app_state")!="Stopped"){
                check(!planRequest || c===planLink)
                stopCapture(c)
            }
            state="Stopped"
            clearOwnership()
        }
    }
    suspend fun starImage() {
        val im=rpc().call("get_star_image",JSONArray().put(63)) as JSONObject
        val w=im.getInt("width");val h=im.getInt("height")
        require(w in 1..255 && h in 1..255)
        val bytes=android.util.Base64.decode(im.getString("pixels"),0)
        require(bytes.size==w*h*2)
        val a=IntArray(w*h){(bytes[2*it].toInt() and 255)+((bytes[2*it+1].toInt() and 255) shl 8)}
        val low=a.min();val range=maxOf(1,a.max()-low)
        for(i in a.indices)a[i]=0xff000000.toInt() or (((a[i]-low)*255/range)*65536)
        star=android.graphics.Bitmap.createBitmap(a,w,h,android.graphics.Bitmap.Config.ARGB_8888)
    }
}
