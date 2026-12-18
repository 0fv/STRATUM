package sky.stratum

import android.content.res.Resources
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily as AndroidFamily
import androidx.compose.material3.Typography
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Android performs fallback per glyph, including text composed inside editable fields.
// A Compose list of fonts alone selects a weight, not a CJK fallback.
internal class ConsoleFonts(private val resources: Resources) {
    private fun face(latin: Int, weight: Int): Typeface {
        val primary = AndroidFamily.Builder(Font.Builder(resources, latin).build()).build()
        val han = Font.Builder(resources, R.font.noto_serif_sc)
            .setFontVariationSettings("'wght' $weight").setWeight(weight).build()
        return Typeface.CustomFallbackBuilder(primary)
            .addCustomFallback(AndroidFamily.Builder(han).build())
            .setStyle(han.style)
            .build()
    }

    val chart = face(R.font.tech_mono, 400)
    val regular = FontFamily(chart)
    val bold = FontFamily(face(R.font.barlow_bold, 700))

    val typography = Typography().run {
        val body = bodyLarge.copy(fontFamily = regular, fontSize = 15.sp, lineHeight = 20.sp, letterSpacing = 0.sp)
        copy(
            displayLarge = displayLarge.copy(fontFamily = bold),
            displayMedium = displayMedium.copy(fontFamily = bold),
            displaySmall = displaySmall.copy(fontFamily = bold),
            headlineLarge = headlineLarge.copy(fontFamily = bold),
            headlineMedium = headlineMedium.copy(fontFamily = bold),
            headlineSmall = body.copy(fontFamily = bold, fontSize = 21.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold),
            titleLarge = titleLarge.copy(fontFamily = bold),
            titleMedium = titleMedium.copy(fontFamily = bold),
            titleSmall = titleSmall.copy(fontFamily = bold),
            bodyLarge = body, bodyMedium = body, bodySmall = bodySmall.copy(fontFamily = regular),
            labelLarge = body, labelMedium = labelMedium.copy(fontFamily = regular),
            labelSmall = labelSmall.copy(fontFamily = regular)
        )
    }
}

internal val LocalConsoleFonts = staticCompositionLocalOf<ConsoleFonts> { error("Missing ConsoleTheme") }
