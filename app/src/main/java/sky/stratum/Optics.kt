package sky.stratum

import kotlin.math.abs

internal enum class OpticalPath(val camera: String, val focal: String, val aperture: String, val pixel: String) {
    MAIN("cam", "mainFocal", "mainAperture", "pixelSize"),
    GUIDE("guide", "guideFocal", "guideAperture", "guidePixelSize");

    fun binding(props: List<Prop>, assigned: String, mount: String): ScopeBinding? {
        fun find(device: String, name: String, focalKey: String, apertureKey: String): ScopeBinding? {
            if (device.isBlank()) return null
            val p = props.firstOrNull { it.device == device && it.name == name && it.kind == "Number" }
                ?: return null
            if (focalKey !in p.fields || apertureKey !in p.fields) return null
            return ScopeBinding(p, focalKey, apertureKey)
        }
        val prefix = if (this == MAIN) "TELESCOPE" else "GUIDER"
        return find(assigned, "SCOPE_INFO", "FOCAL_LENGTH", "APERTURE")
            ?: find(mount, "TELESCOPE_INFO", prefix + "_FOCAL_LENGTH", prefix + "_APERTURE")
    }
}

internal fun String?.positive(): Double? = this?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
internal fun Double?.opticalText(): String = this?.f(6)?.trimEnd('0')?.trimEnd('.').orEmpty()

internal data class ScopeBinding(val prop: Prop, val focalKey: String, val apertureKey: String) {
    val focal get() = if (prop.writeOnly) null else prop.fields[focalKey].positive()
    val aperture get() = if (prop.writeOnly) null else prop.fields[apertureKey].positive()

    fun arguments(f: String, a: String): Map<String, String>? {
        if (!prop.editable || prop.state == "Busy" || f.positive() == null || a.positive() == null) return null
        val values = mapOf(focalKey to f.trim(), apertureKey to a.trim())
        return values.takeIf { it.all { (k, v) -> prop.numbers[k]?.accepts(v) != false } }
    }

    fun matches(reply: Prop, args: Map<String, String>): Boolean =
        reply.key == prop.key && !reply.writeOnly && reply.state !in setOf("Alert", "Busy") &&
            args.all { (k, v) -> reply.fields[k].positive()?.let { abs(it - v.toDouble()) < 0.00001 } == true }
}

internal data class Optics(val focal: Double?, val aperture: Double?, val pixel: Double?,
                           val binX: Int, val binY: Int, val width: Int?, val height: Int?) {
    val ratio = if (focal != null && aperture != null) focal / aperture else null
    val scale = if (focal != null && pixel != null) 206.265 * pixel / focal else null
    val scaleX = scale?.times(binX)
    val scaleY = scale?.times(binY)
    val fieldWidth = if (width != null && scale != null) width * scale / 60 else null
    val fieldHeight = if (height != null && scale != null) height * scale / 60 else null
    val solverScale = scaleX?.takeIf { binX == binY && it in .01..120.0 }
}
