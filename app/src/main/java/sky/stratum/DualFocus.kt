package sky.stratum

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

internal data class FocusTrial(
    val frame: Frame? = null, val previous: Double? = null, val confirmed: Boolean = false
) {
    val hfr = frame?.takeIf { it.stars.isNotEmpty() }?.hfr?.takeIf { it.isFinite() && it > 0 }
    fun usable(guide: Boolean) = hfr != null && frame!!.stars.size >= (if (guide) 1 else 3)
}

internal data class DualFocus(val main: FocusTrial = FocusTrial(), val guide: FocusTrial = FocusTrial()) {
    val complete get() = main.confirmed && guide.confirmed
    fun ready(hasGuide: Boolean) = main.confirmed && (!hasGuide || guide.confirmed)
    fun confirm(isGuide: Boolean, externalGuide: Boolean = false): DualFocus {
        val trial = if (isGuide) guide else main
        if (!(isGuide && externalGuide) && !trial.usable(isGuide)) return this
        val updated = trial.copy(confirmed = !trial.confirmed)
        return if (isGuide) copy(guide = updated) else copy(main = updated)
    }

    fun invalidate(mainShot: Boolean, guideShot: Boolean) = DualFocus(
        if (mainShot) FocusTrial(previous = main.hfr) else main,
        if (guideShot) FocusTrial(previous = guide.hfr) else guide
    )
}

internal fun guideAvailable(cam: String, guider: String, head: Boolean, external: Boolean) =
    !external && guider.isNotBlank() && (if (head) guider == cam else guider != cam)

// Independent cameras may expose together. CCD2 shares the main driver's transfer settings.
internal suspend fun Rig.testScopes(mainShot: Boolean, guideShot: Boolean) {
    check(!guiding && (mainShot || guideShot))
    if (guideShot) check(guideAvailable(cam, guider, head, external))
    fun exposure(name: String) = cfg.num(name).also { require(it in .01..60.0) { "0.01–60 s" } }
    val mainSeconds = if (mainShot) exposure("afExp") else null
    val guideSeconds = if (guideShot) exposure("guideExp") else null
    val before = dualFocus
    dualFocus = before.invalidate(mainShot, guideShot)
    suspend fun mainTrial() = if (mainSeconds == null) before.main
        else FocusTrial(lightShot(mainSeconds), before.main.hfr)
    suspend fun guideTrial() = if (guideSeconds == null) before.guide
        else FocusTrial(requireNotNull(shoot(guideSeconds, guider, keep = false, guideFrame = true)), before.guide.hfr)
    val pair = if (mainShot && guideShot && !head) coroutineScope {
        val primary = async { mainTrial() }
        val secondary = guideTrial()
        DualFocus(primary.await(), secondary)
    } else DualFocus(mainTrial(), guideTrial())
    dualFocus = pair
    log("HFR   " + tr("主镜 ", "Main ") + (pair.main.hfr?.f() ?: "—") +
        tr("   导星镜 ", "   Guide ") + (pair.guide.hfr?.f() ?: "—") + " px")
}

@Composable
internal fun Rig.DualFocusControls(guide: Boolean, select: (Boolean) -> Unit) {
    val pair = dualFocus
    val trial = if (guide) pair.guide else pair.main
    val free = !busy && !guiding
    val mainReady = free && online && get(cam, "CCD_EXPOSURE") != null
    val canGuide = guideAvailable(cam, guider, head, external)
    val guideReady = free && online && canGuide && get(guider, guidePrefix + "_EXPOSURE") != null &&
        (!head || (cfg["captureFormat"] == "FITS" && get(cam, "UPLOAD_MODE")?.on("UPLOAD_CLIENT") != false))
    fun name(g: Boolean) = if (g) tr("导星镜", "Guide") else tr("主镜", "Main")
    Line {
        for (g in listOf(false, true)) {
            val record = if (g) pair.guide else pair.main
            Key(name(g) + (if (record.confirmed) "  ✓" else "") + "   " + (record.hfr?.f() ?: "—"),
                Modifier.weight(1f), guide == g, free) { select(g) }
        }
    }
    Label(tr("指向亮星区。切换两镜查看星点和 HFR，分别确认清晰后继续。",
        "Aim at a star field. Inspect each scope’s stars and HFR, then confirm both."), white, 14, lines = 4)
    if (!external) {
        PairFields("afExp", tr("主镜曝光 · 秒", "Main · s"), "guideExp", tr("导星曝光 · 秒", "Guide · s"))
        Key(if (head) tr("双镜依次试拍", "Test both in sequence") else tr("双镜同时试拍", "Test both together"),
            Modifier.fillMaxWidth(), true, mainReady && guideReady) { run("HFR × 2") { testScopes(true, true) } }
    } else if (!guide) Field("afExp", tr("主镜曝光 · 秒", "Main · s"))
    if (external && guide) {
        Label(tr("请在 PHD2 中循环曝光，手调导星镜，确认星点清晰后停止循环。", "Loop in PHD2, focus the guider manually, then stop looping."), accent, lines = 4)
    } else {
        val device = if (!guide) cam else if (head) "$cam  /  CCD2" else guider
        Label(name(guide) + "  /  " + device.ifBlank { "—" }, accent)
        Key(name(guide) + tr("单独试拍", " only"), Modifier.fillMaxWidth(), enabled = if (guide) guideReady else mainReady) {
            run("HFR") { testScopes(!guide, guide) }
        }
        Line {
            Metric("★  ${trial.frame?.stars?.size ?: "—"}   /   HFR", trial.hfr?.f() ?: "—", "px", Modifier.weight(1f))
            Metric(tr("前一帧", "Previous"), trial.previous?.f() ?: "—", "px", Modifier.weight(1f))
        }
        if (guide && !canGuide)
            Label(tr("未分配导星相机。无导星拍摄时，确认主镜清晰后即可继续；如需导星，请在设备页分配导星相机或启用 CCD2。", "No guide camera assigned. Confirm Main focus to continue unguided, or assign a guide camera in Rig / enable CCD2."), console.warning, lines = 4)
        else if (guide && head && !guideReady && free)
            Label(tr("检查导星芯片连接、FITS 格式和驱动的 CLIENT 上传模式。", "Check CCD2, FITS format and CLIENT upload mode."), console.warning, lines = 4)
        else if (trial.frame != null && !trial.usable(guide))
            Label(if (guide) tr("未检测到有效导星，请调焦或增加曝光。", "No guide star. Adjust focus or increase exposure.")
                else tr("主镜需至少 3 颗星，请调焦或增加曝光。", "Need 3 main stars. Adjust focus or exposure."), console.warning, lines = 3)
    }
    Key(if (trial.confirmed) name(guide) + tr("已确认 · 撤销", " confirmed · Undo")
        else if (guide && external) tr("已在 PHD2 核对导星镜", "Verified in PHD2")
        else tr("确认", "Confirm ") + name(guide) + tr("清晰", " focus"),
        Modifier.fillMaxWidth(), !trial.confirmed, free && (trial.usable(guide) || (guide && external))) {
        dualFocus = pair.confirm(guide, external)
        if (!trial.confirmed && !dualFocus.ready(external || canGuide) && (external || canGuide)) select(!guide)
    }
    if (!guide && get(cfg["focus"], "ABS_FOCUS_POSITION") != null) {
        ManualFocus(rough = true)
    } else if (!guide || !external) {
        Label(tr("手动转动调焦轮，反复试拍，找到星点最小的位置。", "Adjust the focus knob by hand and retake until stars are smallest."), dim, lines = 3)
    }
}
