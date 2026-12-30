package org.obdrift.garage.radar.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import org.obdrift.garage.radar.R

// OBDrift's colours and type (its ui/Palette.kt and ui/Theme.kt).

class Palette(
    val background: Color, val selected: Color, val outline: Color,
    val text: Color, val muted: Color, val accent: Color, val danger: Color, val late: Color,
)

val Night = Palette(
    background = Color(0xFF0B161B), selected = Color(0xFF12333C), outline = Color(0xFF33464D),
    text = Color(0xFFEDF5F6), muted = Color(0xFFA3B7BD), accent = Color(0xFF7CC5CB), danger = Color(0xFFFF7A66), late = Color(0xFFEC9C58),
)
val Day = Palette(
    background = Color(0xFFEDF5F6), selected = Color(0xFFD0E6EA), outline = Color(0xFFB0C2C8),
    text = Color(0xFF08232D), muted = Color(0xFF3C5963), accent = Color(0xFF086A77), danger = Color(0xFFB01E2B), late = Color(0xFFA5560D),
)

val LocalInk = staticCompositionLocalOf { Night }

@OptIn(ExperimentalTextApi::class)
private fun familjen(w: FontWeight) = Font(R.font.familjen_grotesk, w, variationSettings = FontVariation.Settings(FontVariation.weight(w.weight)))
private val TextFont = FontFamily(familjen(FontWeight.Normal), familjen(FontWeight.Medium))
private val Numerals = FontFamily(
    androidx.compose.ui.text.font.Typeface(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL)),
)

object Type {
    val Verdict = text(23f, FontWeight.Medium)
    val Section = text(16f, FontWeight.Medium)
    val Name = text(16f, FontWeight.Normal)
    val Note = text(13.5f, FontWeight.Normal)
    val Value = TextStyle(fontFamily = Numerals, fontSize = 21.sp, lineHeight = 25.sp)
    val Big = TextStyle(fontFamily = Numerals, fontSize = 56.sp, lineHeight = 60.sp)

    private fun text(size: Float, w: FontWeight) = TextStyle(fontFamily = TextFont, fontWeight = w, fontSize = size.sp, lineHeight = (size * 1.32f).sp)
}

@Composable
fun RadarTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val p = if (dark) Night else Day
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.accent, onPrimary = p.background, background = p.background, onBackground = p.text,
        surface = p.background, onSurface = p.text, onSurfaceVariant = p.muted, outline = p.outline, error = p.danger,
    )
    CompositionLocalProvider(LocalInk provides p) { MaterialTheme(colorScheme = scheme, content = content) }
}
