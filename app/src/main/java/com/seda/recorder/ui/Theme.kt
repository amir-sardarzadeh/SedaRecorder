package com.seda.recorder.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// White cards on a cool, green-grey page. Teal is for choices, and coral only for recording.
private val Light = lightColorScheme(
    primary = Color(0xFF0B6F65),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCBEBE5),
    onPrimaryContainer = Color(0xFF04443D),
    inversePrimary = Color(0xFF63D5C5),
    secondary = Color(0xFF4C5F5B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE1EAE7),
    onSecondaryContainer = Color(0xFF10201D),
    tertiary = Color(0xFFCC3B22),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDFD7),
    onTertiaryContainer = Color(0xFF6B1707),
    background = Color(0xFFEEF3F1),
    onBackground = Color(0xFF10201D),
    surface = Color(0xFFEEF3F1),
    onSurface = Color(0xFF10201D),
    onSurfaceVariant = Color(0xFF50625E),
    surfaceTint = Color.Transparent,
    inverseSurface = Color(0xFF10201D),
    inverseOnSurface = Color(0xFFEEF3F1),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFDCE6E3),
    outline = Color(0xFF748783),
    outlineVariant = Color(0xFFCFDBD8),
    error = Color(0xFFB3261E),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF63D5C5),
    onPrimary = Color(0xFF00362F),
    primaryContainer = Color(0xFF12463F),
    onPrimaryContainer = Color(0xFFB9F1E7),
    inversePrimary = Color(0xFF0B6F65),
    secondary = Color(0xFFA7B8B4),
    onSecondary = Color(0xFF14211E),
    secondaryContainer = Color(0xFF263733),
    onSecondaryContainer = Color(0xFFDCE8E5),
    tertiary = Color(0xFFFF8066),
    onTertiary = Color(0xFF3A0A00),
    tertiaryContainer = Color(0xFF5C2113),
    onTertiaryContainer = Color(0xFFFFDFD7),
    background = Color(0xFF0B1210),
    onBackground = Color(0xFFE3ECEA),
    surface = Color(0xFF0B1210),
    onSurface = Color(0xFFE3ECEA),
    onSurfaceVariant = Color(0xFFA7B8B4),
    surfaceTint = Color.Transparent,
    inverseSurface = Color(0xFFE3ECEA),
    inverseOnSurface = Color(0xFF10201D),
    surfaceContainerLowest = Color(0xFF070D0C),
    surfaceContainerLow = Color(0xFF16211F),
    surfaceContainer = Color(0xFF1C2927),
    surfaceContainerHigh = Color(0xFF1C2927),
    surfaceContainerHighest = Color(0xFF2C3D39),
    outline = Color(0xFF82948F),
    outlineVariant = Color(0xFF2C3D39),
    error = Color(0xFFFFB4AB),
)

// No extra space between letters: it would tear Persian, Kurdish and Arabic words apart.
private fun style(size: Int, line: Int, weight: FontWeight) = TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = 0.sp)

private val Type = Typography(
    headlineMedium = style(28, 34, FontWeight.Bold),
    headlineSmall = style(24, 30, FontWeight.Bold),
    titleLarge = style(20, 26, FontWeight.Bold),
    titleMedium = style(16, 22, FontWeight.Medium),
    titleSmall = style(14, 20, FontWeight.Medium),
    bodyLarge = style(16, 24, FontWeight.Normal),
    bodyMedium = style(14, 20, FontWeight.Normal),
    bodySmall = style(12, 16, FontWeight.Normal),
    labelLarge = style(14, 20, FontWeight.Medium),
    labelMedium = style(12, 16, FontWeight.Medium),
    labelSmall = style(11, 14, FontWeight.Medium),
)

private val Corners = Shapes(
    extraSmall = RoundedCornerShape(12.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(24.dp), extraLarge = RoundedCornerShape(28.dp),
)

/**
 * The colours of the sound pictures. These are dark by day as well, like the display of an
 * instrument, so that sound glows and looks the same on every page.
 */
class SoundColors(
    val box: Color,
    /** The edge of the display, only needed where the page is dark too. */
    val edge: Color,
) {
    val text = Color(0xFFE6F3F0)
    val label = Color(0xFF93AAA5)
    val grid = Color(0x1FD8FFF6)
    /** The left channel, or the only one. */
    val left = Color(0xFF4FD8C4)
    val right = Color(0xFFF2C14E)
    /** As loud as it gets. */
    val loud = Color(0xFFFF7A5C)
    /** Sound that was heard but not recorded. */
    val idle = Color(0xFF4C625D)
    val needle = Color(0xFFFF7A5C)
    val curve = Color(0xFFA6AFFF)
    val whiteKey = Color(0xFF182B27)
    val blackKey = Color(0xFF10201D)
    val pitch = Color(0xFFFF8A6E)
    /** A button or a mark on the display, and one that is chosen. */
    val raised = Color(0x1AD8FFF6)
}

private val DayDisplay = SoundColors(Color(0xFF10201D), Color.Transparent)
private val NightDisplay = SoundColors(Color(0xFF050A09), Color(0xFF1F2E2B))

val LocalSoundColors = staticCompositionLocalOf { DayDisplay }

@Composable
fun SedaTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    CompositionLocalProvider(LocalSoundColors provides if (dark) NightDisplay else DayDisplay) {
        MaterialTheme(colorScheme = if (dark) Dark else Light, shapes = Corners, typography = Type, content = content)
    }
}

private val HEAT = arrayOf(intArrayOf(13, 27, 25), intArrayOf(22, 112, 110), intArrayOf(222, 170, 52), intArrayOf(240, 92, 66), intArrayOf(255, 246, 218))

/** Quiet is dark, then teal, amber, red, and nearly white for the loudest. */
val HeatPalette = IntArray(256) { i ->
    val at = i / 255f * (HEAT.size - 1)
    val from = at.toInt().coerceAtMost(HEAT.size - 2)
    val part = at - from
    fun mix(channel: Int) = (HEAT[from][channel] + (HEAT[from + 1][channel] - HEAT[from][channel]) * part).toInt()
    (0xFF shl 24) or (mix(0) shl 16) or (mix(1) shl 8) or mix(2)
}

/** For what lies on top of a video, which is dark whatever the phone is set to. */
@Composable
fun NightTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Dark, shapes = Corners, typography = Type, content = content)
