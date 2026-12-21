package com.filmcolorlab.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val ObsidianBg = Color(0xFF11100F)         // Matte vulcanite camera leatherette
val CameraSurface = Color(0xFF1D1B18)      // Brushed gunmetal top deck
val VintageBorder = Color(0xFF3A352E)      // Machined metal bevel
val LeicaRed = Color(0xFFC83228)           // Classic red dot / shutter accent
val FujiEmerald = Color(0xFF4CA87A)        // Vintage film box green
val KodakAmber = Color(0xFFD4A853)         // Aged brass / champagne gold
val WarmWhite = Color(0xFFEDE6D6)          // Engraved cream dial lettering
val MutedSlate = Color(0xFF9C9486)         // Weathered nickel secondary text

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
