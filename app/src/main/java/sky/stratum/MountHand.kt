package sky.stratum

import kotlinx.coroutines.*

internal const val SLEW_RATE = "TELESCOPE_SLEW_RATE"
internal const val MOUNT_ABORT = "TELESCOPE_ABORT_MOTION"

internal enum class MountDirection(val axis: String, val letter: String) {
    NORTH("NS", "N"), SOUTH("NS", "S"), EAST("WE", "E"), WEST("WE", "W");

    val property get() = "TELESCOPE_MOTION_$axis"
    val field get() = "MOTION_$name"

    fun flipped(ns: Boolean, we: Boolean) = when (this) {
        NORTH -> if (ns) SOUTH else NORTH
        SOUTH -> if (ns) NORTH else SOUTH
        EAST -> if (we) WEST else EAST
        WEST -> if (we) EAST else WEST
    }
}

internal fun Prop.motionAvailable(dir: MountDirection): Boolean =
    name == dir.property && kind == "Switch" && editable && !writeOnly &&
        rule != "OneOfMany" && dir.field in fields && fields.values.all { it == "Off" } &&
        state in setOf("Idle", "Ok")

internal fun Prop.rateKey(): String? = fields.keys.singleOrNull { on(it) }
internal fun Prop.rateLabel(key: String) = labels[key]?.takeIf { it.isNotBlank() } ?: key

internal suspend fun Indi.abortMount(device: String): Boolean {
    val before = props["$device/$MOUNT_ABORT"]?.rev
    if (!tryStop(device, MOUNT_ABORT)) return false
    return withTimeoutOrNull(1800) {
        while (live) {
            val reply = props["$device/$MOUNT_ABORT"]
            if (reply != null && reply.rev != before && reply.state in setOf("Idle", "Ok") &&
                props["$device/EQUATORIAL_EOD_COORD"]?.state != "Busy" &&
                listOf("NS", "WE").all { axis ->
                    val p = props["$device/TELESCOPE_MOTION_$axis"]
                    p == null || (p.state in setOf("Idle", "Ok") && "On" !in p.fields.values)
                }) return@withTimeoutOrNull true
            delay(30)
        }
        false
    } == true
}

// Keep a press tied to its original socket. A release never uses a replacement
// connection or waits for the driver's Busy response to the start command.
internal class MountPress(val link: Indi, val device: String, val direction: MountDirection,
                          val rateKey: String? = null, val sky: MountDirection = direction) {
    val limitGuard = HandLimitGuard()
    private val released = CompletableDeferred<Unit>()
    fun release() { released.complete(Unit) }

    private fun axis() = link.props["$device/${direction.property}"]

    private suspend fun halt(start: Prop): Boolean {
        val before = axis()?.rev
        if (!link.live) return false
        val sent = runCatching {
            link.set(device, start.name, *start.fields.keys.map { it to "Off" }.toTypedArray())
        }.isSuccess
        if (sent && withTimeoutOrNull(1200) {
            while (link.live) {
                val reply = axis()
                if (reply != null && reply.rev != before) {
                    if (reply.motionAvailable(direction)) return@withTimeoutOrNull true
                    if (reply.state == "Alert") break
                }
                delay(25)
            }
            false
        } == true) return true
        // Never treat a successful socket write alone as proof of a stop.
        return link.abortMount(device)
    }

    suspend fun drive(guard: (Boolean) -> Unit, unconfirmed: () -> Unit) {
        if (released.isCompleted) return
        guard(true)
        val p = requireNotNull(axis())
        check(p.motionAvailable(direction)) { p.name }
        currentCoroutineContext().ensureActive()
        if (released.isCompleted) return
        try {
            link.set(device, p.name, direction.field to "On")
            val began = System.nanoTime()
            while (withTimeoutOrNull(150) { released.await() } == null) {
                val live = requireNotNull(axis())
                check(link.live && live.state != "Alert") { p.name }
                if (live.rev != p.rev && !live.on(direction.field)) break
                val elapsed = System.nanoTime() - began
                if (elapsed >= 10_000_000_000L) break
                check(live.rev != p.rev || elapsed < 1_500_000_000L) { "${p.name} · no response" }
                guard(false)
            }
        } finally {
            withContext(NonCancellable) {
                if (!halt(p)) unconfirmed()
            }
        }
    }
}

internal fun Rig.mountGuiding() = guiding || (external && (phd.needsReview ||
    (phd.connected && phd.state !in setOf("Stopped", "Looping", "Selected"))))

internal fun Rig.manualLimits(): Limits {
    // Some profiles use the INDI site only. Never replace partially entered
    // coordinates or change the stored location.
    if (cfg["lat"].isNotBlank() || cfg["lon"].isNotBlank()) return cfg.limits()
    val (lat, lon) = requireNotNull(mountLocation()) { "GPS" }
    return cfg.limitsAt(lat, lon)
}

private fun Rig.checkManualMove(press: MountPress, initial: Boolean) {
    val d = press.device
    check(online && conn() === press.link && mount == d && !mountGuiding()) { "INDI / $d" }
    val connection = prop(d, "CONNECTION")
    check(connection.on("CONNECT") && connection.state !in setOf("Busy", "Alert")) { "CONNECTION" }
    val park = press.link.props["$d/TELESCOPE_PARK"]
    check(park == null || (park.on("UNPARK") && park.state !in setOf("Busy", "Alert"))) { "PARK" }
    val coord = prop(d,"EQUATORIAL_EOD_COORD")
    check(coord.state != "Alert" && (!initial || coord.state != "Busy")) { coord.name }
    val rate = press.link.props["$d/$SLEW_RATE"]
    check(rate?.rateKey() == press.rateKey &&
        (rate == null || (press.rateKey != null && rate.state !in setOf("Busy","Alert")))) { SLEW_RATE }
    if (initial) {
        check(press.link.props["$d/$MOUNT_ABORT"]?.let { it.editable && "ABORT" in it.fields } == true) { MOUNT_ABORT }
        for (axis in listOf("NS","WE")) {
            val motion = press.link.props["$d/TELESCOPE_MOTION_$axis"] ?: continue
            check(motion.state != "Busy" && "On" !in motion.fields.values) { motion.name }
        }
    }
    assertWeather()
    val now = System.currentTimeMillis()
    val current = Target(d, coord.fields.getValue("RA").toDouble()*15, coord.fields.getValue("DEC").toDouble())
    checkSun(current, now)
    val reverse = press.link.props["$d/$REVERSE_MOTION"]
    check(press.direction.skyDirection(reverse) == press.sky) { REVERSE_MOTION }
    val state = manualLimits().handLimits(current, now)
    press.limitGuard.checkMove(state, press.sky, coord.rev, System.nanoTime())
}

internal fun Rig.pressMount(direction: MountDirection, sky: MountDirection): MountPress? {
    if (busy || mountGuiding() || !online || mountPress != null) return null
    val press = MountPress(runCatching { conn() }.getOrNull() ?: return null, mount, direction,
        get(mount, SLEW_RATE)?.rateKey(), sky)
    mountPress = press
    run("MOVE · ${sky.letter}") {
        var confirmed = true
        press.drive({ checkManualMove(press, it) }) {
            confirmed = false
            val msg = tr("赤道仪停止未确认，请立即检查设备", "Mount stop unconfirmed. Check hardware now.")
            alarms.raise("MOUNT", msg)
            log("! $msg")
        }
        if (confirmed) log(tr("手控已结束", "Manual move ended"))
    }
    return press
}
