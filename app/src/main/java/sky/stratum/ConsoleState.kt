package sky.stratum

internal data class DeviceStatus(
    val connected: Boolean = false,
    val connectionAlert: Boolean = false,
    val switching: Boolean = false,
    val working: Boolean = false,
    val propertyAlerts: List<String> = emptyList(),
)

// CONNECTION describes the link. Other vectors can be busy or in alert independently.
internal fun deviceStatus(online: Boolean, properties: List<Prop>): DeviceStatus {
    if (!online) return DeviceStatus()
    val link = properties.firstOrNull { it.name == "CONNECTION" }
    val connected = link?.on("CONNECT") == true
    return DeviceStatus(
        connected = connected,
        connectionAlert = link?.state == "Alert",
        switching = link?.state == "Busy",
        working = connected && properties.any { it.name != "CONNECTION" && it.state == "Busy" },
        propertyAlerts = properties.filter { it.name != "CONNECTION" && it.state == "Alert" }.map { it.name },
    )
}

internal fun Rig.connectionLabel(status: DeviceStatus) = when {
    status.switching -> tr("切换中", "LINKING")
    status.connected -> tr("在线", "ONLINE")
    else -> tr("离线", "OFF")
}

// Many drivers just echo the request. Require a falling pair of fresh readings
// from the same main camera. Never extrapolate an exposure on the client.
private fun Prop.seconds(): Double? =
    fields["CCD_EXPOSURE_VALUE"]?.toDoubleOrNull()?.takeIf {
        name == "CCD_EXPOSURE" && state == "Busy" && it in 0.001..86400.0
    }

fun remainingSeconds(previous: Prop?, current: Prop?, now: Long): Double? {
    val a = previous?.seconds() ?: return null
    val b = current?.seconds() ?: return null
    return b.takeIf {
        previous.device == current.device && b < a &&
            current.rev - previous.rev in 1L..3_000_000_000L &&
            now - current.rev in 0L..3_000_000_000L
    }
}

fun displaySeconds(value: Double?): String {
    val v = value?.takeIf { it in 0.001..86400.0 } ?: return "--"
    val digits = v.f(3)
    return if (digits.endsWith("0")) digits.dropLast(1) else digits
}

// Positions are relative to the middle of the viewport. Keep the touched
// pixel under the gesture and stop at the edge of the rendered image.
fun panAxis(pan: Float, touch: Float, move: Float, ratio: Float, image: Float, viewport: Int): Float {
    val limit = ((image - viewport) / 2f).coerceAtLeast(0f)
    return (touch + move + (pan - touch) * ratio).coerceIn(-limit, limit)
}
