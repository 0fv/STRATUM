package sky.stratum

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// Keep only the latest guide frame. HFR is computed on the acquisition worker.
internal data class GuideReading(val number: Int, val trial: FocusTrial, val best: Double?) {
    companion object {
        fun measure(frame: Frame, previous: GuideReading?): GuideReading {
            val focusFrame = Frame(frame.data, frame.source, guideFocus = true)
            val trial = FocusTrial(focusFrame, previous?.trial?.hfr)
            return GuideReading((previous?.number ?: 0) + 1, trial,
                listOfNotNull(previous?.best, trial.hfr).minOrNull())
        }
    }
}

internal class GuideFocusRun(val device: String, val head: Boolean, val seconds: Double, val loop: Boolean) {
    var reading by mutableStateOf<GuideReading?>(null)
        private set
    var stopping by mutableStateOf(false)
        private set
    var running by mutableStateOf(true)
        private set

    fun stop() { stopping = true }

    suspend fun acquire(next: suspend () -> Frame) {
        while (!stopping) {
            currentCoroutineContext().ensureActive()
            val frame = next()
            currentCoroutineContext().ensureActive()
            reading = GuideReading.measure(frame, reading)
            if (!loop) break
        }
    }

    fun finish() { running = false }
}

internal fun Rig.guideFocusBlock(): String? {
    if (guiding && !external) return tr("请先停止导星", "Stop guiding before focusing")
    if (phd.connected || phd.stopping || phd.needsReview || guiding)
        return tr("请先停止导星并断开 PHD2", "Stop guiding and disconnect PHD2")
    if (!online) return tr("请先连接 INDI", "Connect INDI first")
    if (!guideAvailable(cam, guider, head, external = false))
        return tr("请分配独立导星相机或启用 CCD2", "Assign a separate guide camera or enable CCD2")
    val exposure = get(guider, guidePrefix + "_EXPOSURE")
    if (exposure == null || !exposure.writable)
        return tr("请连接导星相机", "Connect the guide camera")
    if (head && (cfg["captureFormat"] != "FITS" || get(cam, "UPLOAD_MODE")?.on("UPLOAD_CLIENT") == false))
        return tr("CCD2 需要 FITS 和本机上传", "CCD2 requires FITS and CLIENT")
    val raw = cfg["guideExp"]
    if (raw.toDoubleOrNull()?.let { it in .01..60.0 } != true ||
        exposure.numbers.values.singleOrNull()?.accepts(raw) == false)
        return tr("请设置相机支持的曝光时间（0.01–60 秒）", "Use a supported exposure (0.01–60 s)")
    return null
}

@Composable
internal fun Rig.GuideFocusControls() {
    val session = guideFocus
    val reading = session?.reading
    val active = session?.running == true
    val reason = guideFocusBlock()
    val ready = !busy && reason == null && get(guider, guidePrefix + "_EXPOSURE")?.state != "Busy"
    Section(tr("导星镜对焦", "GUIDE FOCUS"))
    Label("INDI  /  " + (if (head) "$guider · CCD2" else guider.ifBlank { "—" }), dim, 13)
    Line {
        Field("guideExp", tr("曝光 · 秒", "Exp · s"), Modifier.weight(1f))
        Key(tr("单张试拍", "Single"), Modifier.weight(1f), enabled = ready) { startGuideFocus(false) }
        if (active) {
            Key(if (session.stopping) tr("本帧后停", "Stopping") else tr("停止", "Stop"),
                Modifier.weight(1f), hot = true, enabled = !session.stopping) { session.stop() }
        } else {
            Key(tr("循环曝光", "Loop"), Modifier.weight(1f), hot = true, enabled = ready) { startGuideFocus(true) }
        }
    }
    if (reading != null) {
        Line {
            Metric("HFR", reading.trial.hfr?.f() ?: "—", "px", Modifier.weight(1f))
            Metric(tr("前一帧", "Previous"), reading.trial.previous?.f() ?: "—", "px", Modifier.weight(1f))
            Metric(tr("本轮最低", "Best"), reading.best?.f() ?: "—", "px", Modifier.weight(1f), console.good)
        }
    }
    val hint = when {
        reason != null -> reason
        reading == null && active -> tr("正在获取首帧…", "Waiting for first frame…")
        reading != null && reading.trial.hfr == null -> tr("未检测到可靠星点，请调焦或增加曝光。", "No reliable stars. Adjust focus or increase exposure.")
        else -> tr("手调导星镜，同一星区 HFR 越小越清晰。", "Adjust focus to minimize HFR on the same field.")
    }
    Label(hint, if (reason != null || reading != null && reading.trial.hfr == null) console.warning else dim, 13, lines = 3)
    if (reading != null && !active)
        Key(tr("收起对焦画面", "Close focus preview"), Modifier.fillMaxWidth()) { guideFocus = null }
}
