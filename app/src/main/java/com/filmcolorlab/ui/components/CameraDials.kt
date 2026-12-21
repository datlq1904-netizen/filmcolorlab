package com.filmcolorlab.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.filmcolorlab.model.SceneDrAnalysis
import com.filmcolorlab.ui.theme.KodakAmber
import com.filmcolorlab.ui.theme.LeicaRed
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Tactile camera hardware dial (EV, Grain, Micro-Contrast) with haptic detents.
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
            .background(Color(0xCC151519), RoundedCornerShape(10.dp))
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
            Text(label, fontSize = 10.sp, color = Color(0xFF9EA0A8), fontWeight = FontWeight.Medium)
            Text(
                valueFormatter(value),
                fontSize = 11.sp,
                color = KodakAmber,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.height(4.dp))
        Canvas(modifier = Modifier.fillMaxWidth().height(14.dp)) {
            val count = 17
            val spacing = size.width / (count - 1)
            val norm = (value - range.start) / (range.endInclusive - range.start)
            val centerIdx = (norm * (count - 1)).roundToInt()
            for (i in 0 until count) {
                val x = i * spacing
                val isMajor = i % 4 == 0
                val isCenter = i == centerIdx
                drawLine(
                    color = if (isCenter) LeicaRed else if (isMajor) Color.White.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.25f),
                    start = Offset(x, if (isCenter) 0f else if (isMajor) 3f else 6f),
                    end = Offset(x, size.height),
                    strokeWidth = if (isCenter) 2.5f else 1.2f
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
            .background(Color(0x990B0B0D), RoundedCornerShape(6.dp))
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
            drawPath(path, color = color.copy(alpha = 0.28f))
            drawPath(path, color = color.copy(alpha = 0.85f), style = Stroke(width = 1.5f))
        }
        drawChannel(analysis.histogramR, Color(0xFFFF5252))
        drawChannel(analysis.histogramG, Color(0xFF69F0AE))
        drawChannel(analysis.histogramB, Color(0xFF448AFF))
    }
}

@Composable
fun HorizonLevelIndicator(
    rollDegrees: Float,
    modifier: Modifier = Modifier
) {
    val isLevel = abs(rollDegrees) < 1.5f
    val color = if (isLevel) Color(0xFF00E676) else Color.White.copy(alpha = 0.65f)
    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val rad = Math.toRadians(rollDegrees.coerceIn(-35f, 35f).toDouble())
        val halfLen = size.width * 0.36f
        val dx = (kotlin.math.cos(rad) * halfLen).toFloat()
        val dy = (kotlin.math.sin(rad) * halfLen).toFloat()

        // Center reference ticks
        drawLine(color.copy(alpha = 0.4f), Offset(cx - halfLen - 14f, cy), Offset(cx - halfLen - 4f, cy), 2f)
        drawLine(color.copy(alpha = 0.4f), Offset(cx + halfLen + 4f, cy), Offset(cx + halfLen + 14f, cy), 2f)
        // Rotating horizon bar
        drawLine(color, Offset(cx - dx, cy - dy), Offset(cx + dx, cy + dy), strokeWidth = if (isLevel) 3f else 2f)
    }
}
