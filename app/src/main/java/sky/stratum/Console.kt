package sky.stratum

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.delay
import kotlin.math.*

val Ink = Color(0xff050505)
val Metal = Color(0xff100a0a)
class ConsoleColors(night: Boolean) {
    val accent = if (night) Color(0xffed0000) else Color(0xfff21f18)
    val fg = if (night) Color(0xffff0000) else Color(0xfff4e8dc)
    val dim = if (night) Color(0xffcf0000) else Color(0xffc7b7b2)
    val line = if (night) Color(0xff740000) else Color(0xff8d322c)
    val panel = if (night) Color(0xff110000) else Metal
    val good = if (night) Color(0xffff0000) else Color(0xff8ae6ac)
    val danger = if (night) Color(0xffff0000) else Color(0xffe31c18)
    val warning = if (night) Color(0xffff0000) else Color(0xffff5948)
    val secondary = if (night) Color(0xffbd0000) else Color(0xff99baff)
}

private val LocalConsole = staticCompositionLocalOf { ConsoleColors(false) }
val console: ConsoleColors @Composable get() = LocalConsole.current
val accent: Color @Composable get() = console.accent
val white: Color @Composable get() = console.fg
val dim: Color @Composable get() = console.dim
val Edge: Color @Composable get() = console.line

@Composable
fun ConsoleTheme(night: Boolean, content: @Composable () -> Unit) {
    val c = remember(night) { ConsoleColors(night) }
    val square = RoundedCornerShape(0.dp)
    val resources = LocalContext.current.resources
    val fonts = remember(resources) { ConsoleFonts(resources) }
    CompositionLocalProvider(LocalConsole provides c, LocalConsoleFonts provides fonts) {
        MaterialTheme(
            colorScheme = darkColorScheme(
                primary = c.accent, onPrimary = Ink, primaryContainer = c.accent, onPrimaryContainer = Ink,
                secondary = c.good, onSecondary = Ink, secondaryContainer = c.line, onSecondaryContainer = c.fg,
                background = Ink, onBackground = c.fg, surface = c.panel, onSurface = c.fg,
                surfaceTint = Color.Transparent, surfaceVariant = c.panel, onSurfaceVariant = c.dim,
                surfaceContainerLowest = Ink, surfaceContainerLow = c.panel, surfaceContainer = c.panel,
                surfaceContainerHigh = c.panel, surfaceContainerHighest = c.panel,
                outline = c.line, outlineVariant = c.line, error = c.warning, onError = Ink,
                inverseSurface = c.accent, inverseOnSurface = Ink, inversePrimary = Ink
            ),
            typography = fonts.typography,
            shapes = Shapes(square, square, square, square, square),
            content = content,
        )
    }
}

@Composable
fun Label(s: String, color: Color = white, size: Int = 13, m: Modifier = Modifier,
          bold: Boolean = false, lines: Int = 2) {
    Text(s, m, color, fontSize = size.sp, lineHeight = (size + 5).sp,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, fontFamily = if (bold) LocalConsoleFonts.current.bold else LocalConsoleFonts.current.regular,
        maxLines = lines, overflow = TextOverflow.Ellipsis)
}

@Composable
fun Line(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically, content = content)
}

@Composable
fun Stripes(m: Modifier, color: Color = accent) {
    Canvas(m) {
        val pitch = 10.dp.toPx()
        clipRect {
            var x = -size.height
            while (x < size.width) {
                drawLine(color, Offset(x, size.height), Offset(x + size.height, 0f), pitch * .38f)
                x += pitch
            }
        }
    }
}

@Composable
fun Key(s: String, m: Modifier = Modifier, hot: Boolean = false, enabled: Boolean = true,
        danger: Boolean = false, click: () -> Unit) {
    val tint = if (danger) console.danger else accent
    val selected = (danger || hot) && enabled
    val fg = when {
        !enabled -> dim.copy(alpha = .74f)
        selected -> Ink
        else -> accent
    }
    Row(m.heightIn(min = 48.dp).defaultMinSize(minWidth = 48.dp)
        .background(if (selected) tint else Ink)
        .border(1.dp, if (!enabled) Edge.copy(alpha = .5f) else if (selected) tint else Edge)
        .clickable(enabled = enabled, role = Role.Button, onClick = click)
        .padding(horizontal = 9.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        if (danger) {
            Stripes(Modifier.width(20.dp).height(18.dp), Ink)
            Spacer(Modifier.width(7.dp))
        }
        Label(s, fg, 15, bold = true)
    }
}

@Composable
fun Section(s: String) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Stripes(Modifier.size(23.dp, 12.dp))
        Spacer(Modifier.width(8.dp))
        Label(s, accent, 15, Modifier.weight(2f, false), true)
        HorizontalDivider(Modifier.weight(1f).padding(start = 10.dp), color = Edge)
    }
}

@Composable
fun Tag(s: String, tint: Color, m: Modifier = Modifier) {
    Row(m.background(tint.copy(alpha = .07f)).border(1.dp, tint.copy(alpha = .7f))
        .padding(horizontal = 6.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(5.dp).background(tint))
        Spacer(Modifier.width(5.dp))
        Label(s, tint, 12, bold = true, lines = 1)
    }
}

@Composable
fun Gauge(progress: Float, tint: Color = accent) {
    val rest = Edge.copy(alpha = .48f)
    val p = progress.coerceIn(0f, 1f)
    Canvas(Modifier.fillMaxWidth().height(8.dp).progressSemantics(p)) {
        val n = max(1, (size.width / 8.dp.toPx()).toInt())
        val step = size.width / n
        repeat(n) { i ->
            val width = step * .8f
            drawRect(rest, Offset(i * step, 0f), Size(width, size.height))
            val fraction = (p * n - i).coerceIn(0f, 1f)
            if (fraction > 0f) drawRect(tint, Offset(i * step, 0f), Size(width * fraction, size.height))
        }
    }
}

@Composable
fun Metric(name: String, value: String, unit: String, m: Modifier, tint: Color = white) {
    Column(m.border(1.dp, Edge).background(Ink).padding(horizontal = 9.dp, vertical = 6.dp)) {
        Label(name, accent, 12, bold = true)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label(value, tint, 25, Modifier.weight(1f, false), true, lines = 1)
            Label(" $unit", dim, 13)
        }
    }
}

private val masks = intArrayOf(0x3f, 6, 0x5b, 0x4f, 0x66, 0x6d, 0x7d, 7, 0x7f, 0x6f)

// Segment paths use a 10 x 20 design grid. A single accessible value covers the entire readout.
@Composable
fun Digits(text: String, modifier: Modifier, color: Color = accent) {
    Canvas(modifier.semantics { contentDescription = text }) {
        val units = text.sumOf { if (it == '.' || it == ':') 5.0 else 13.0 }.toFloat()
        val k = min(size.width / units, size.height / 22f)
        val path = Path().apply {
            moveTo(.7f, 0f); lineTo(1.7f, -1f); lineTo(8.3f, -1f)
            lineTo(9.3f, 0f); lineTo(8.3f, 1f); lineTo(1.7f, 1f); close()
        }
        translate((size.width - units * k) / 2, (size.height - 20 * k) / 2) {
            scale(k, k, Offset.Zero) {
                var x = 1f
                text.forEach { ch ->
                    translate(x, 0f) {
                        if (ch == '.' || ch == ':') {
                            if (ch == ':') drawCircle(color, 1.35f, Offset(1f, 6f))
                            drawCircle(color, 1.35f, Offset(1f, if (ch == '.') 19f else 14f))
                        } else {
                            val mask = ch.digitToIntOrNull()?.let { masks[it] } ?: 0x40
                            fun bar(i: Int, a: Float, b: Float, angle: Float = 0f) {
                                translate(a, b) {
                                    rotate(angle, Offset.Zero) {
                                        drawPath(path, if (mask and (1 shl i) != 0) color else color.copy(alpha = .09f))
                                    }
                                }
                            }
                            bar(0, 0f, 0f); bar(1, 10f, 0f, 90f); bar(2, 10f, 10f, 90f)
                            bar(3, 0f, 20f); bar(4, 0f, 10f, 90f); bar(5, 0f, 0f, 90f); bar(6, 0f, 10f)
                        }
                    }
                    x += if (ch == '.' || ch == ':') 5f else 13f
                }
            }
        }
    }
}

@Composable
fun LocalClock() {
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val time by produceState(fmt.format(Date())) {
        while (true) {
            delay(1000 - System.currentTimeMillis() % 1000)
            value = fmt.format(Date())
        }
    }
    Digits(time, Modifier.size(110.dp, 27.dp))
}

@Composable
fun Rig.ExposurePanel() {
    val set = cfg["exp"].toDoubleOrNull()
    val p = get(cam, "CCD_EXPOSURE")?.takeIf { online && it.state == "Busy" }
    var prev by remember(cam) { mutableStateOf<Prop?>(null) }
    var left by remember(cam) { mutableStateOf<Double?>(null) }
    var start by remember(cam) { mutableStateOf<Double?>(null) }
    LaunchedEffect(cam, p?.rev) {
        left = remainingSeconds(prev, p, System.nanoTime())
        // Only draw a percentage if we observed the start value for this exposure.
        if (p == null || prev == null || left == null) {
            start = p?.fields?.get("CCD_EXPOSURE_VALUE")?.toDoubleOrNull()?.takeIf { it == set }
        }
        prev = p
        if (left != null) {
            val ageMs = (System.nanoTime() - requireNotNull(p).rev) / 1_000_000
            delay((3000L - ageMs).coerceAtLeast(0))
            left = null
        }
    }
    val value = if (p != null) left else null
    val tint = if (value != null) console.good else accent
    Column(Modifier.fillMaxWidth().background(Ink).border(1.dp, Edge)) {
        Box(Modifier.fillMaxWidth().height(4.dp).background(tint))
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Line {
                Label(if (value != null) tr("曝光剩余", "TIME REMAINING") else tr("曝光设定", "EXPOSURE SET"),
                    tint, 14, Modifier.weight(1f), true)
                Label("CCD   /   SEC", dim, 12)
            }
            val display = displaySeconds(value ?: set)
            Digits(display, Modifier.fillMaxWidth().height(52.dp), tint)
            val duration = start
            if (value != null && duration != null && duration in value..86400.0) {
                Gauge((1 - value / duration).toFloat(), tint)
            }
        }
    }
}
