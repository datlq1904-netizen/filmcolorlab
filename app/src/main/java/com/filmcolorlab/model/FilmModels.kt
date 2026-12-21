package com.filmcolorlab.model

import kotlinx.serialization.Serializable

@Serializable
enum class CameraBrand(val displayName: String) {
    FUJIFILM("Fujifilm"),
    LEICA("Leica"),
    RICOH("Ricoh GR"),
    LUMIX("Lumix"),
    KODAK("Kodak"),
    HASSELBLAD("Hasselblad")
}

@Serializable
data class HslBand(
    val hueShift: Float = 0f,
    val satShift: Float = 0f,
    val lumShift: Float = 0f
)

@Serializable
data class ToneCurveParams(
    val contrast: Float = 0f,
    val highlightTone: Float = 0f,   // Fuji -2..+4
    val shadowTone: Float = 0f,      // Fuji -2..+4
    val blacksLift: Float = 0f,
    val filmicShoulder: Float = 0.4f,
    val filmicToe: Float = 0.4f,
    val shadowTint: List<Float> = listOf(0f, 0f, 0f),
    val highlightTint: List<Float> = listOf(0f, 0f, 0f)
)

@Serializable
data class WbShiftParams(
    val tempShift: Float = 0f,
    val tintShift: Float = 0f,
    val fujiRed: Int = 0,  // -9..+9
    val fujiBlue: Int = 0  // -9..+9
)

@Serializable
data class OpticsParams(
    val microContrast: Float = 0.15f,
    val clarityRadius: Float = 24f,
    val bloomStrength: Float = 0.08f,
    val halationStrength: Float = 0.04f,
    val colorDensity: Float = 0.18f,
    val colorChrome: Float = 0.2f,
    val colorChromeBlue: Float = 0.15f,
    val vignetteStrength: Float = 0.15f,
    val vignetteFeather: Float = 0.65f,
    val dynamicRange: Float = 0.45f,
    val opticalDepthFalloff: Float = 0.0f
)

@Serializable
data class GrainParams(
    val amount: Float = 0.2f,
    val size: Float = 1.25f,
    val isoSensitivity: Float = 0f // >0 for Fujifilm ACROS ISO-dependent grain
)

@Serializable
data class FilmProfile(
    val id: String,
    val brand: CameraBrand,
    val name: String,
    val subtitle: String = "",
    val isMonochrome: Boolean = false,
    val monoChannelMix: List<Float> = listOf(0.2126f, 0.7152f, 0.0722f),
    val colorMatrix3x3: List<Float> = listOf(
        1f, 0f, 0f,
        0f, 1f, 0f,
        0f, 0f, 1f
    ),
    val hslBands: List<HslBand> = List(8) { HslBand() },
    val toneCurve: ToneCurveParams = ToneCurveParams(),
    val wbShift: WbShiftParams = WbShiftParams(),
    val optics: OpticsParams = OpticsParams(),
    val grain: GrainParams = GrainParams(),
    val lutAssetPath: String? = null,
    val customLutUri: String? = null
)

@Serializable
data class EditParameters(
    val intensity: Float = 1.0f,
    val exposureEv: Float = 0f,
    val contrast: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val whites: Float = 0f,
    val blacks: Float = 0f,
    val tempShift: Float = 0f,
    val tintShift: Float = 0f,
    val microContrastOffset: Float = 0f,
    val bloomOffset: Float = 0f,
    val halationOffset: Float = 0f,
    val grainOffset: Float = 0f,
    val grainSizeScale: Float = 1.0f,
    val vignetteOffset: Float = 0f,
    val bokehStrength: Float = 0f,
    // Fujifilm-style Recipe Controls
    val fujiHighlightTone: Float = 0f,       // -2..+4
    val fujiShadowTone: Float = 0f,          // -2..+4
    val fujiColorChromeOffset: Float = 0f,   // 0 (Off), 0.35 (Weak), 0.75 (Strong)
    val fujiColorChromeBlueOffset: Float = 0f,
    val fujiWbRed: Int = 0,                  // -9..+9
    val fujiWbBlue: Int = 0                  // -9..+9
)

data class CameraManualSettings(
    val isManualMode: Boolean = false,
    val evCompensation: Float = 0f,
    val iso: Int = 400,
    val shutterSpeedNs: Long = 1_000_000_000L / 125L,
    val kelvin: Int = 5500,
    val aeLocked: Boolean = false,
    val afLocked: Boolean = false,
    val captureRawDng: Boolean = false,
    val autoMatchLighting: Boolean = false
)

data class SceneDrAnalysis(
    val meanLuma: Float = 0.5f,
    val clippedHighlightsRatio: Float = 0f,
    val crushedShadowsRatio: Float = 0f,
    val recommendedHighlightAdj: Float = 0f,
    val recommendedShadowAdj: Float = 0f,
    val histogramR: FloatArray = FloatArray(64),
    val histogramG: FloatArray = FloatArray(64),
    val histogramB: FloatArray = FloatArray(64)
)
