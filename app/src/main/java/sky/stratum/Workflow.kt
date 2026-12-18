package sky.stratum

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.Snapshot

// The same controls bind to persisted settings or to an isolated queue editor.
interface CaptureFields {
    operator fun get(k:String):String
    operator fun set(k:String,v:String)
    fun batch(changes:Map<String,String>,remove:Set<String> = emptySet())
    fun num(k:String)=get(k).toDoubleOrNull()?.takeIf {it.isFinite()} ?: error(k)
}

internal class JobDraft(val source:Step,val copy:Boolean=false):CaptureFields {
    private val values=mutableStateMapOf<String,String>()
    init {
        val recipe=source.recipe()
        values.putAll(recipe.values)
        values["frameType"]=recipe.frame
        values["exp"]=source.seconds.toString()
        values["count"]=source.total.toString()
        values["rank"]=source.priority.toString()
        values["slot"]=source.filter.toString()
    }
    override fun get(k:String)=values[k].orEmpty()
    override fun set(k:String,v:String){values[k]=v}
    override fun batch(changes:Map<String,String>,remove:Set<String>){
        Snapshot.withMutableSnapshot {
            remove.forEach {values.remove(it)}
            values.putAll(changes)
        }
    }
}

internal val lightOnly=listOf("altFloor","skyPA","sunMax","moonMin","moonMax","angle","focusPos")
internal fun CaptureFields.applyBuiltin(frame:String,seconds:String,count:String) {
    val updates=mutableMapOf("frameType" to frame,"exp" to seconds,"count" to count)
    if(frame!="FLAT")for(key in listOf("flatADU","flatTol","skyFlat"))updates[key]=""
    if(frame!="DARK")updates["darkFlat"]=""
    if(frame!="LIGHT")lightOnly.forEach {updates[it]=""}
    batch(updates)
}

internal enum class PlanBlock { OFFLINE, BUSY, GUIDING, UNKNOWN, EMPTY }
internal fun planBlock(online:Boolean,busy:Boolean,guiding:Boolean,pending:Boolean,work:Boolean)=when {
    busy -> PlanBlock.BUSY
    guiding -> PlanBlock.GUIDING
    pending -> PlanBlock.UNKNOWN
    !online -> PlanBlock.OFFLINE
    !work -> PlanBlock.EMPTY
    else -> null
}

// Only contiguous idle time consumes this budget. Never park automatically to wait.
internal class ParkedWait(minutes:Double) {
    init { require(minutes in 0.0..720.0) { "0–720 min" } }
    private val limit=(minutes*60e9).toLong()
    private var start:Long?=null
    fun resumeWork(){start=null}
    fun remainingMs(parked:Boolean,now:Long):Long {
        if(!parked)return 0L
        val at=start ?: now.also {start=it}
        return (limit-(now-at)).coerceAtLeast(0)/1_000_000L
    }
}

internal fun Rig.startBlock():PlanBlock? {
    val remoteBusy=external && (phd.needsReview || (cfg.yes("autoGuide") && phd.connected &&
        phd.state !in listOf("Stopped","Looping","Selected")))
    return planBlock(online,busy,guiding||remoteBusy,steps.any {it.pending},steps.any {it.remaining()})
}

internal fun Rig.startHint(block:PlanBlock)=when(block){
    PlanBlock.OFFLINE -> tr("请在设备页连接 INDI","Connect INDI in Rig")
    PlanBlock.BUSY -> tr("任务运行中，结束或暂停后再执行","Task active · finish or pause it first")
    PlanBlock.GUIDING -> if(external)tr("请先核对 PHD2，在导星页停止导星，确认 Stopped 后再执行","Verify PHD2 in Guide. Stop guiding and confirm Stopped first")
        else tr("请在导星页停止手动导星，计划需要导星时开启「校准与导星」","Stop manual guiding in Guide. Enable Guide in Plan if needed")
    PlanBlock.UNKNOWN -> tr("请在队列核对未知曝光，选择已收到或重拍","Review unknown exposures in queue · Received or Retry")
    PlanBlock.EMPTY -> tr("没有待拍序列，请先添加或核对到期时间","No open jobs · add a job or check deadlines")
}

internal fun Rig.phdStatus()=when {
    phd.stopping -> tr("正在等待 PHD2 停止确认","Waiting for PHD2 to stop")
    phd.needsReview || !phd.connected -> tr("PHD2 状态未确认，请检查主机","PHD2 unconfirmed · verify on host")
    phd.state=="Stopped" -> tr("PHD2 已停止","PHD2 stopped")
    else -> "PHD2 · "+phd.state
}
