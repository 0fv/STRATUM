package sky.stratum

import java.io.File
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.Executors

data class BlindResult(
    val band: Int,
    val ra: Double,
    val dec: Double,
    val scale: Double,
    val count: Int,
    val logOdds: Double,
    val angle: Double,
    val mirror: Boolean,
    val stars: List<Star>,
    val plate: Plate,
) {
    fun coordinates() = "α " + ra.f(5) + "°   δ " + dec.f(5) + "°"

    fun solution() = Solution(Target("WCS", ra, dec), 0.0, 0.0, stars, plate)
}

fun decodeBlind(data: DoubleArray, band: Int, bin: Double): BlindResult {
    val det = data[5] * data[8] - data[6] * data[7]
    require(
        data[0].isFinite() &&
            data[1] in -90.0..90.0 &&
            data[2] > 0 &&
            data[4] >= ln(1e9) &&
            abs(det) > 0
    )
    // Position angle of the display's upward vector, east of north.
    return BlindResult(
        band,
        data[0].mod(360.0),
        data[1],
        data[2] / bin,
        data[3].toInt(),
        data[4],
        (atan2(-data[6], -data[8]) / rad).mod(360.0),
        det < 0,
        (9 until data.size step 2).map { Star(data[it], data[it + 1]) },
        Plate(data[5], data[6], data[7], data[8]),
    )
}

fun Rig.recommendedWidth(): Double {
    val f = image
    val w = f?.let { it.w * it.bin } ?: cfg["width"].toDoubleOrNull() ?: 0.0
    val scale =
        f?.data?.get(3)?.toDouble()?.takeIf { it > 0 } ?: cfg["scale"].toDoubleOrNull() ?: 0.0
    return (w * scale / 60).takeIf { it.isFinite() && it > 0 } ?: 110.0
}

internal const val DEFAULT_BLIND_BUDGET_MS = 60_000L
internal const val BACKGROUND_BLIND_BUDGET_MS = 30_000L

internal class BlindBudget(
    val limitMs: Long,
    private val clockNs: () -> Long = System::nanoTime,
) {
    private val startNs = clockNs()

    fun elapsedMs(): Long = max(0L, (clockNs() - startNs) / 1_000_000L)

    fun expired(): Boolean = limitMs > 0L && elapsedMs() >= limitMs

    fun remainingSeconds(requested: Int): Int {
        if (limitMs <= 0L || requested == 0) return requested
        val remainingMs = limitMs - elapsedMs()
        if (remainingMs <= 0L) return 0
        val cap = max(1, ((remainingMs + 999L) / 1_000L).toInt())
        return if (requested < 0) -min(-requested, cap) else min(requested, cap)
    }

    fun continueSolving(active: () -> Boolean): Boolean = active() && !expired()
}

internal fun Rig.blindBudgetMs(publish: Boolean): Long {
    val custom = cfg.optional("blindTimeout")?.coerceIn(5.0, 600.0)
    if (custom != null) return (custom * 1000.0).roundToLong()
    return if (publish) DEFAULT_BLIND_BUDGET_MS else BACKGROUND_BLIND_BUDGET_MS
}

// Keep serialized index scans off the viewer and guiding workers.
private val solveWorker by lazy {
    Executors.newSingleThreadExecutor { task ->
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            task.run()
        }, "stratum-astrometry")
    }.asCoroutineDispatcher()
}
private val solveGate = Mutex()
private var verifiedAt = 0L

// Do not use mount coordinates, EXIF/FITS metadata, target or configured image scale.
suspend fun Rig.blindSolve(
    frame: Frame = requireNotNull(image) { "FITS" },
    publish: Boolean = true,
    timeoutMs: Long = blindBudgetMs(publish),
): Solution {
    return solveGate.withLock {
        // Leave a short window between back-to-back background verifications.
        // The first verification and interactive solves have no pacing delay.
        if (!publish && guiding && verifiedAt != 0L) {
            delay(200L - (System.nanoTime() - verifiedAt) / 1000000L)
        }
        try {
            withContext(solveWorker) { solveIndexes(frame, publish, BlindBudget(timeoutMs)) }
        } finally {
            if (!publish) verifiedAt = System.nanoTime()
        }
    }
}

private suspend fun Rig.solveIndexes(frame: Frame, publish: Boolean, budget: BlindBudget): Solution {
    // A new image already invalidates its previous solution at publication.
    // Keep a valid solution visible during a repeated solve of the same image.
    if (publish && blindResult == null) solution = null
    val packs = indexes.bands.filter { it.id in indexes.ready }.sortedBy { it.priority(if(frame.source?.isRaw()==true) 300.0 else if(frame.color) 110.0 else 65.0) }
    require(packs.isNotEmpty()) { tr("请先下载一组完整索引", "Download a complete index first") }
    solvingBlind = true
    try {
        // Visit one shard per band per round, so a narrow-field pack cannot starve the others.
        val order = buildList {
            for (part in 0 until packs.maxOf { it.parts.size }) for (pack in packs) {
                val index = pack.parts.getOrNull(part) ?: continue
                add(pack.id to index)
            }
        }
        // Repeat the last successful shard first, without omitting other sky regions.
        val key = "${frame.source?.extension}:${frame.w}:${frame.h}:${frame.bin}"
        val ranked=order.sortedBy { it.second.name != shardHistory[key] }
        // A local threshold copes better with gradients and extended objects in FITS.
        val rawFile=frame.source?.isRaw()==true
        // Limit initial work on a distorted field. All other indexes remain
        // available in the subsequent full-frame pass.
        val central by lazy { frame.centralField() }
        val broad=ranked.filter { it.first%100>=14 }.sortedBy { abs(it.first%100-16) }
        val history=shardHistory[key]
        val centerFirst=history!=null && broad.any{it.second.name==history}
        val passes=when {
            !rawFile -> listOf(1,0)
            centerFirst -> listOf(3,0,4,5,1,2)
            else -> listOf(0,3,4,5,1,2)
        }
        for(pass in passes) {
            val center=pass==3 || pass==4
            val candidates=when {
                center -> broad
                rawFile && pass==0 -> ranked.take(4)
                pass==5 -> ranked.drop(4)
                else -> ranked
            }
            if(candidates.isEmpty())continue
            val src=frame.source
            val detail=when {
                center -> central ?: continue
                pass==2 -> {
                    if(frame.bin<=2 || src==null || !src.isRaw() || !src.exists())continue
                    Frame.load(src,true)
                }
                else -> frame
            }
            val stars=if(pass==1 || pass==2 || pass==3) StarAnalyzer.isolated(detail) else detail.stars
            if(stars.size<8)continue
            val width=if(center) detail.w else frame.w
            val height=if(center) detail.h else frame.h
            val factor=detail.bin/frame.bin
            val xy=DoubleArray(2*min(100,stars.size)){
                val star=stars[it/2]
                if(it%2==0) (star.x-detail.w*.5)*factor+width*.5 else (star.y-detail.h*.5)*factor+height*.5
            }
            val seconds=if(center || pass==5 || pass==0 && rawFile || pass==1 && !rawFile) -2 else 6
            for ((i,pair) in candidates.withIndex()) {
                val (id,index)=pair
                currentCoroutineContext().ensureActive()
                val allotted = budget.remainingSeconds(seconds)
                if (allotted == 0) {
                    val sec = max(1L, (budget.limitMs + 999L) / 1000L)
                    log(tr("全天盲解超时", "Blind solve timed out") + " · ${sec}s")
                    error(tr("盲解超时（${sec}s），请检查星点或增加邻近尺度索引", "Blind solve timed out (${sec}s) · check stars or install adjacent bands"))
                }
                log(tr("全天盲解", "Blind solve") + "   ${i+1}/${candidates.size}    " + index.name)
                val file=File(indexes.dir,index.name)
                check(file.length()==index.size) { "FITS · " + index.name }
                val job=currentCoroutineContext().job
                val raw=Native.blind(file.absolutePath,xy,width,height,allotted) {
                    budget.continueSolving { job.isActive }
                }
                currentCoroutineContext().ensureActive()
                if(raw==null)continue
                val result=decodeBlind(raw,id,frame.bin)
                lastShard=index.name
                shardHistory[key]=index.name
                val solutionForFrame=result.solution()
                if(publish && image===frame){
                    blindResult=result
                    solution=solutionForFrame
                }
                log("WCS   " + result.coordinates())
                return solutionForFrame
            }
        }
        if (budget.expired()) {
            val sec = max(1L, (budget.limitMs + 999L) / 1000L)
            log(tr("全天盲解超时", "Blind solve timed out") + " · ${sec}s")
            error(tr("盲解超时（${sec}s），请检查星点或增加邻近尺度索引", "Blind solve timed out (${sec}s) · check stars or install adjacent bands"))
        }
        error(tr("未匹配，请检查星点或增加邻近尺度索引", "No match · check stars or install adjacent bands"))
    } finally {
        solvingBlind = false
    }
}
