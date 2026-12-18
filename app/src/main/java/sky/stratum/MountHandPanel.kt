package sky.stratum

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

@Composable
private fun Rig.HoldKey(direction: MountDirection, sky: MountDirection?, text: String, enabled: Boolean, modifier: Modifier) {
    // Busy flips immediately on press. Only a change in device or direction
    // should restart the pointer handler, never that Busy transition.
    val ready by rememberUpdatedState(enabled)
    val active = mountPress?.direction == direction
    Box(modifier.height(54.dp)
        .background(if (active) accent else Ink)
        .border(1.dp, if (active) accent else Edge)
        .semantics {
            role = Role.Button
            contentDescription = text
            if (!enabled && !active) disabled()
        }
        .pointerInput(mount, direction, sky) {
            awaitEachGesture {
                val down = awaitFirstDown()
                if (!ready || sky == null) return@awaitEachGesture
                down.consume()
                val press = pressMount(direction, sky) ?: return@awaitEachGesture
                try {
                    while (true) {
                        val change = awaitPointerEvent().changes.singleOrNull() ?: break
                        if (!change.pressed || change.id != down.id || change.isConsumed ||
                            change.position.x < 0 || change.position.x >= size.width ||
                            change.position.y < 0 || change.position.y >= size.height) break
                        change.consume()
                    }
                } finally {
                    press.release()
                }
            }
        }, contentAlignment = Alignment.Center) {
        Label(text, if (active) Ink else if (enabled) accent else dim, 19, bold = true)
    }
}

@Composable
internal fun Rig.HandController(ready: Boolean, limits: Limits?, position: Target?, now: Long) {
    val focused = LocalWindowInfo.current.isWindowFocused
    DisposableEffect(mount, focused) {
        onDispose { mountPress?.release() }
    }
    val rate = get(mount, SLEW_RATE)
    val speed = rate?.rateKey()
    val rateReady = rate == null || (speed != null && rate.state !in setOf("Busy", "Alert"))
    val idle = ready && !mountGuiding() && mountPress == null
    val state = position?.let { limits?.handLimits(it, now) }
    val reverse = get(mount, REVERSE_MOTION)
    val canMove = idle && focused && rateReady && state != null &&
        get(mount, MOUNT_ABORT)?.let { it.editable && "ABORT" in it.fields } == true
    val ns = "padNS.$mount"
    val we = "padWE.$mount"
    val flipNS = cfg.yes(ns)
    val flipWE = cfg.yes(we)

    @Composable fun RowScope.arrow(base: MountDirection, arrow: String) {
        val dir = base.flipped(flipNS, flipWE)
        val sky = dir.skyDirection(reverse)
        val letter = sky?.letter ?: "?"
        val text = if (base == MountDirection.WEST) "$arrow  $letter" else "$letter  $arrow"
        val permitted = sky != null && state?.allowed?.contains(sky) == true
        HoldKey(dir, sky, text, canMove && permitted && get(mount, dir.property)?.motionAvailable(dir) == true,
            Modifier.weight(1f))
    }
    Line { Spacer(Modifier.weight(1f)); arrow(MountDirection.NORTH, "↑"); Spacer(Modifier.weight(1f)) }
    Line {
        arrow(MountDirection.EAST, "←")
        Key(tr("停止", "STOP"), Modifier.weight(1f), enabled = online, danger = true) { stopMount() }
        arrow(MountDirection.WEST, "→")
    }
    Line { Spacer(Modifier.weight(1f)); arrow(MountDirection.SOUTH, "↓"); Spacer(Modifier.weight(1f)) }
    val reason = when {
        limits == null -> tr("请检查站点与限位", "Check site and limits")
        get(mount,"TELESCOPE_PARK")?.on("PARK") == true -> tr("已停放", "Parked")
        mountGuiding() -> tr("请先停止导星", "Stop guiding first")
        !rateReady -> tr("等待速度回读", "Waiting for rate")
        get(mount, MOUNT_ABORT)?.editable != true -> tr("驱动未提供停止开关", "No abort switch")
        listOf("NS","WE").none { get(mount,"TELESCOPE_MOTION_$it") != null } ->
            tr("驱动未提供手控方向", "Driver has no motion switches")
        state?.boundary == HandBoundary.HOUR -> tr("已超出时角限位，手控移动已锁定", "Hour angle limit. Motion locked.")
        state?.boundary == HandBoundary.INVALID -> tr("请检查指向和高度限位", "Check pointing and altitude limits")
        MountDirection.entries.all { it.skyDirection(reverse) == null } ->
            tr("等待驱动方向回读", "Waiting for axis direction")
        state?.allowed?.isEmpty() == true -> tr("当前没有可安全返回的方向", "No available recovery direction")
        state?.boundary == HandBoundary.LOW ->
            tr("下限 ", "Min ") + (state.altitude - state.clearance).f(1) +
                tr("° · 仅可升高 · 松开即停", "° · raise only · release to stop")
        state?.boundary == HandBoundary.HIGH ->
            tr("上限 ", "Max ") + limits.max.f(1) +
                tr("° · 仅可降低 · 松开即停", "° · lower only · release to stop")
        else -> null
    }
    Label(reason ?: tr("按住移动，松开或滑出即停，单次最多 10 秒", "Hold to move · lift or slide off to stop · 10 s max"),
        if (reason == null) dim else console.warning, lines = 2)
    if (rate != null) {
        Label(tr("速度", "Rate") + "   " + (speed?.let { rate.rateLabel(it) } ?: "—"), white, 15, bold = true)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (key in rate.fields.keys) {
                Key(rate.rateLabel(key), hot = speed == key, enabled = idle && rate.editable &&
                    !rate.writeOnly && rate.state != "Busy") {
                    if (speed != key) run("RATE · " + rate.rateLabel(key)) {
                        val link = conn()
                        val live = prop(mount, SLEW_RATE)
                        check(live.device == rate.device && !mountGuiding() && key in live.fields)
                        val reply = link.setAndAwait(live, 4000, key to "On")
                        check(reply.rateKey() == key) { SLEW_RATE }
                    }
                }
            }
        }
    } else Label(tr("速度由驱动控制", "Driver-controlled rate"), dim)
    Line {
        Key(tr("南北互换", "Swap N/S"), Modifier.weight(1f), flipNS, !busy) { cfg[ns] = if (flipNS) "0" else "1" }
        Key(tr("东西互换", "Swap E/W"), Modifier.weight(1f), flipWE, !busy) { cfg[we] = if (flipWE) "0" else "1" }
    }
    Label(tr("仅互换本机按键。断线可能无法停止，请留意设备。", "Swaps are local. Motion may continue on link loss."), dim)
}
