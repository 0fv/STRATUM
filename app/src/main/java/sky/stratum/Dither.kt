package sky.stratum

internal const val DEFAULT_DITHER_PX = "4"

internal fun parseDitherPx(raw: String): Double? {
    val value = raw.trim().ifEmpty { DEFAULT_DITHER_PX }.replace(',', '.')
    if (value.any { it !in '0'..'9' && it != '.' }) return null
    return value.toDoubleOrNull()?.takeIf { it in 0.5..20.0 }
}

internal fun Rig.ditherRangeMessage() =
    tr("抖动幅度须为 0.5–20 导星像素，留空默认 4。", "Enter 0.5–20 guide px for dither. Blank uses 4.")

internal fun Rig.ditherAmount() =
    requireNotNull(parseDitherPx(cfg["ditherPx"])) { ditherRangeMessage() }

// A 5×5 square spiral, with the configured amount as the limit on each axis.
internal fun spiralTarget(step: Int, amount: Double): Star {
    if (step <= 0) return Star(0.0, 0.0)
    var x = 0; var y = 0; var dx = 1; var dy = 0; var seg = 1; var left = 1; var turns = 0
    repeat(step) {
        x += dx; y += dy
        if (--left == 0) {
            val nx = -dy; dy = dx; dx = nx
            turns++
            if (turns % 2 == 0) seg++
            left = seg
        }
    }
    return Star(x * amount / 2, y * amount / 2)
}

internal fun guideShift(ref: List<Star>, current: List<Star>, previous: Star, target: Star): Star {
    // The corners at ±20 px are beyond shift's 24 px search radius. Keep the
    // original reference and center the search on the last measured position.
    // On returning to the origin the full jump can also exceed 24 px.
    // Its midpoint keeps both ends within reach during the correction.
    val anchor = if (target.len == 0.0) Star(previous.x / 2, previous.y / 2) else previous
    val predicted = ref.take(18).map { Star(it.x + anchor.x, it.y + anchor.y) }
    val delta = shift(predicted, current)
    return Star(anchor.x + delta.x, anchor.y + delta.y)
}
