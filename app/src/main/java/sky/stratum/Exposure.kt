package sky.stratum

import kotlinx.coroutines.*
import kotlin.math.*

internal fun fitsAngle(degrees:Double,ra:Boolean):String {
    require(degrees.isFinite() && (ra || abs(degrees)<=90))
    val units=if(ra)degrees.mod(360.0)/15 else abs(degrees)
    val ticks=(units*3600000).roundToLong() % (if(ra)86400000L else Long.MAX_VALUE)
    val sign=if(ra)"" else if(degrees.toRawBits()<0)"-" else "+"
    return sign+String.format(java.util.Locale.US,"%02d %02d %02d.%03d",
        ticks/3600000,ticks/60000%60,ticks/1000%60,ticks%1000)
}

internal fun verifiedSlot(expected:Int,wheel:Prop?):Int? {
    val slot=wheel?.takeUnless { it.writeOnly||it.state in setOf("Busy","Alert") }
        ?.fields?.get("FILTER_SLOT_VALUE")?.toDoubleOrNull()?.takeIf { it>0&&it%1==0.0 }?.toInt()
    require(expected==0 || expected==slot){"FILTER_SLOT · F$expected / "+(slot?:"?")}
    return slot
}

internal class WindowChanged:Exception("Window / flip")


internal enum class ExposureChannel(val blob:String, val property:String) {
    CCD("CCD1","CCD_EXPOSURE"), HEAD("CCD2","GUIDER_EXPOSURE")
}

internal fun exposureChannel(head:Boolean, guideFrame:Boolean, guideDark:Boolean) =
    if(head && (guideFrame || guideDark))ExposureChannel.HEAD else ExposureChannel.CCD

internal fun checkGuideType(type:Prop?, dark:Boolean) {
    val key=if(dark)"FRAME_DARK" else "FRAME_LIGHT"
    if(type==null && !dark)return
    require(type!=null && !type.writeOnly && type.state !in setOf("Busy","Alert") &&
        type.on(key) && type.fields.values.count { it=="On" }==1) { "Guide · "+key }
}

internal data class ExposureMetadata(val frame:String, val filter:Int?, val focal:Double?, val offset:String="")

internal fun exposureMetadata(step:Step?, cameraType:Prop?, wheel:Prop?, mainFocal:String):ExposureMetadata {
    val actual=cameraType?.takeUnless {it.writeOnly}?.fields?.filterValues { it=="On" }
        ?.keys?.singleOrNull()?.removePrefix("FRAME_")?.takeIf {it in types}
    val slot=wheel?.takeUnless {it.writeOnly || it.state in setOf("Busy","Alert")}
        ?.fields?.get("FILTER_SLOT_VALUE")?.positive()?.toInt()?.takeIf {it>0}
    return ExposureMetadata(step?.recipe()?.kind ?: actual ?: "LIGHT",
        step?.filter?.takeIf {it>0} ?: slot, mainFocal.positive())
}

// Only a guide-triggered abort of an active exposure is retryable. A null frame
// is already reserved for a successful UPLOAD_LOCAL acknowledgement.
internal class GuideAbort : Exception("GUIDE · ABORT")

internal suspend fun <T> monitorExposure(
    abortIfNeeded:()->Boolean,
    expose:suspend ()->T,
):T = coroutineScope {
    var aborted=false
    val monitor=launch {
        while(isActive) {
            delay(250)
            if(abortIfNeeded()) {
                aborted=true
                break
            }
        }
    }
    val result=try { expose() } finally { monitor.cancelAndJoin() }
    ensureActive()
    if(aborted)throw GuideAbort()
    result
}

internal suspend fun <T> retryExposure(
    exhausted:String,
    beforeRetry:suspend (Int)->Unit,
    capture:suspend ()->T,
):T {
    var retries=0
    while(true) {
        currentCoroutineContext().ensureActive()
        try {
            return capture()
        } catch (e:GuideAbort) {
            check(retries<3) { exhausted }
            beforeRetry(++retries)
        }
    }
}
