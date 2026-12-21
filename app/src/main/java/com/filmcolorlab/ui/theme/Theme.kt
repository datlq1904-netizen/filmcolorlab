package com.filmcolorlab.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val ObsidianBg = Color(0xFF0B0B0D)
val CameraSurface = Color(0xFF151519)
val LeicaRed = Color(0xFFD92B2B)
val FujiEmerald = Color(0xFF00A878)
val KodakAmber = Color(0xFFE5A93C)
val WarmWhite = Color(0xFFF3F1EC)
val MutedSlate = Color(0xFF8E9099)

private val ProCameraColorScheme = darkColorScheme(
    primary = KodakAmber,
    onPrimary = ObsidianBg,
    secondary = FujiEmerald,
    tertiary = LeicaRed,
    background = ObsidianBg,
    surface = CameraSurface,
    onBackground = WarmWhite,
    onSurface = WarmWhite,
    onSurfaceVariant = MutedSlate
)

@Composable
fun FilmColorLabTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ProCameraColorScheme,
        content = content
    )
}
