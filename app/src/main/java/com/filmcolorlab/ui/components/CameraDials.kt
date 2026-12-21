package com.filmcolorlab.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.filmcolorlab.model.SceneDrAnalysis
import com.filmcolorlab.ui.theme.CameraSurface
import com.filmcolorlab.ui.theme.FujiEmerald
import com.filmcolorlab.ui.theme.KodakAmber
import com.filmcolorlab.ui.theme.LeicaRed
import com.filmcolorlab.ui.theme.MutedSlate
import com.filmcolorlab.ui.theme.VintageBorder
import com.filmcolorlab.ui.theme.WarmWhite
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Vintage machined-metal camera dial (EV, Grain, H-Tone, S-Tone, ISO, Kelvin)
 * with engraved ticks, red index needle, and tactile haptic detents.
 */
@Composable
fun TactileCameraDial(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    valueFormatter: (Float) -> String,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    var dragAccum by remember { mutableFloatStateOf(0f) }

    Column(
        modifier = modifier
            .background(CameraSurface, RoundedCornerShape(6.dp))
            .border(1.dp, VintageBorder, RoundedCornerShape(6.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .pointerInput(value, range, step) {
                detectHorizontalDragGestures { _, dragAmount ->
                    dragAccum += dragAmount
                    val pxPerStep = 18f
                    if (abs(dragAccum) >= pxPerStep) {
                        val ticks = (dragAccum / pxPerStep).toInt()
                        dragAccum -= ticks * pxPerStep
                        val updated = (value + ticks * step).coerceIn(range.start, range.endInclusive)
                        if (updated != value) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onValueChange((updated / step).roundToInt() * step)
                        }
                    }
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                fontSize = 9.sp,
                letterSpacing = 1.2.sp,
                color = MutedSlate,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = valueFormatter(value),
                fontSize = 11.sp,
                color = KodakAmber,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.height(4.dp))
        Canvas(modifier = Modifier.fillMaxWidth().height(15.dp)) {
            val count = 21
            val spacing = size.width / (count - 1)
            val norm = ((value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
            val activeIdx = (norm * (count - 1)).roundToInt()
            for (i in 0 until count) {
                val x = i * spacing
                val isMajor = i % 5 == 0
                val isCenter = i == activeIdx
                drawLine(
                    color = when {
                        isCenter -> LeicaRed
                        isMajor -> WarmWhite.copy(alpha = 0.78f)
                        else -> MutedSlate.copy(alpha = 0.32f)
                    },
                    start = Offset(x, if (isCenter) 0f else if (isMajor) 4f else 7f),
                    end = Offset(x, size.height),
                    strokeWidth = if (isCenter) 2.8f else if (isMajor) 1.5f else 1.0f
                )
            }
        }
    }
}

@Composable
fun LiveRgbHistogram(
    analysis: SceneDrAnalysis,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier
            .background(Color(0xB811100F), RoundedCornerShape(4.dp))
            .border(0.8.dp, VintageBorder, RoundedCornerShape(4.dp))
            .padding(4.dp)
    ) {
        fun drawChannel(bins: FloatArray, color: Color) {
            if (bins.isEmpty()) return
            val path = Path()
            val dx = size.width / (bins.size - 1)
            path.moveTo(0f, size.height)
            bins.forEachIndexed { idx, v ->
                path.lineTo(idx * dx, size.height * (1f - v.coerceIn(0f, 1f)))
            }
            path.lineTo(size.width, size.height)
            path.close()
            drawPath(path, color = color.copy(alpha = 0.24f))
            drawPath(path, color = color.copy(alpha = 0.82f), style = Stroke(width = 1.4f))
        }
        drawChannel(analysis.histogramR, Color(0xFFE05A47))
        drawChannel(analysis.histogramG, Color(0xFF76C893))
        drawChannel(analysis.histogramB, Color(0xFF5FA8D3))
    }
}

/**
 * Calibrated optical rangefinder horizon level.
 * Counter-rotates accurately against device tilt so the bar remains parallel to the real-world horizon.
 */
@Composable
fun HorizonLevelIndicator(
    rollDegrees: Float,
    isPhoneFlat: Boolean = false,
    uiRotationDegrees: Float = 0f,
    modifier: Modifier = Modifier
) {
    if (isPhoneFlat) return
    val isLevel = abs(rollDegrees) <= 1.2f
    val barColor = if (isLevel) FujiEmerald else WarmWhite.copy(alpha = 0.72f)

    Column(
        modifier = modifier.graphicsLayer { rotationZ = uiRotationDegrees },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(26.dp)) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            // Counter-rotate by -rollDegrees so the bar stays aligned with the real horizon
            val rad = Math.toRadians((-rollDegrees).coerceIn(-45f, 45f).toDouble())
            val halfLen = size.width * 0.30f
            val gap = 12f
            val cosR = cos(rad).toFloat()
            val sinR = sin(rad).toFloat()

            // Fixed left & right rangefinder reference ticks
            drawLine(KodakAmber.copy(alpha = 0.7f), Offset(cx - halfLen - 16f, cy), Offset(cx - halfLen - 5f, cy), 2f)
            drawLine(KodakAmber.copy(alpha = 0.7f), Offset(cx + halfLen + 5f, cy), Offset(cx + halfLen + 16f, cy), 2f)

            // Center reticle dot
            drawCircle(
                color = if (isLevel) FujiEmerald else KodakAmber,
                radius = 2.6f,
                center = Offset(cx, cy)
            )

            // Rotating split horizon wings (left & right of center dot)
            drawLine(
                color = barColor,
                start = Offset(cx - halfLen * cosR, cy - halfLen * sinR),
                end = Offset(cx - gap * cosR, cy - gap * sinR),
                strokeWidth = if (isLevel) 2.8f else 1.8f
            )
            drawLine(
                color = barColor,
                start = Offset(cx + gap * cosR, cy + gap * sinR),
                end = Offset(cx + halfLen * cosR, cy + halfLen * sinR),
                strokeWidth = if (isLevel) 2.8f else 1.8f
            )
        }
        Text(
            text = String.format("%+.1f°", rollDegrees),
            fontSize = 9.sp,
            fontFamily = FontFamily.Monospace,
            color = if (isLevel) FujiEmerald else WarmWhite.copy(alpha = 0.65f)
        )
    }
}
