package com.wdtt.client

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun ConnectionOrb(connected: Boolean, busy: Boolean, label: String, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val light = colors.background.luminance() > 0.5f
    val motion = if (connected || busy) {
        rememberInfiniteTransition(label = "connection orb").animateFloat(
            initialValue = 0f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(if (busy) 1450 else 3400, easing = LinearEasing), RepeatMode.Restart),
            label = "connection phase",
        )
    } else null
    Box(modifier.semantics { contentDescription = label }.clickable(role = Role.Button, onClick = onClick)
        .drawWithCache {
            val radius = size.minDimension * 0.33f
            val center = Offset(size.width / 2f, size.height / 2f)
            val ink = colors.onSurface
            val outline = if (light) Color.Black else Color.White
            val body = Brush.radialGradient(
                if (light) listOf(Color.White.copy(alpha = 0.92f), Color(0xFFE8E8F0).copy(alpha = 0.47f))
                else listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.06f)),
                center + Offset(0f, radius * 0.62f), radius * 1.5f,
            )
            val shine = Brush.radialGradient(listOf(Color.White.copy(alpha = if (light) 0.78f else 0.24f), Color.Transparent),
                center + Offset(-0.34f, -0.61f) * radius, radius * 0.8f)
            val rim = Brush.verticalGradient(listOf(outline.copy(alpha = if (light) 0.13f else 0.75f),
                outline.copy(alpha = if (light) 0.06f else 0.18f)), center.y - radius, center.y + radius)
            val glow = Brush.radialGradient(listOf(ink.copy(alpha = 0.13f), Color.Transparent), center, radius * 1.55f)
            val edge = Path()
            val angles = FloatArray(96) { it * (2 * PI / 96).toFloat() }
            val xs = FloatArray(96) { cos(angles[it]) }
            val ys = FloatArray(96) { sin(angles[it]) }
            val width = 1.dp.toPx()
            val glyph = radius * 0.34f
            onDrawBehind {
                val progress = motion?.value ?: 0f
                val phase = progress * (2 * PI).toFloat()
                val strength = if (connected) 1f else if (busy) 0.6f else 0.3f
                if (motion != null) {
                    drawCircle(glow, radius * 1.55f, center)
                    repeat(3) { ring ->
                        val wave = (progress + ring / 3f) % 1f
                        drawCircle(ink.copy(alpha = 0.27f * strength * (1f - wave) * (1f - wave)),
                            radius * (1.08f + 0.5f * wave), center, style = Stroke(width))
                    }
                }
                edge.rewind()
                angles.forEachIndexed { index, angle ->
                    val r = radius * (1f + strength * (0.06f * sin(8 * angle + phase) + 0.02f * sin(3 * angle - phase)))
                    val x = center.x + xs[index] * r
                    val y = center.y + ys[index] * r
                    if (index == 0) edge.moveTo(x, y) else edge.lineTo(x, y)
                }
                edge.close()
                drawPath(edge, body, alpha = if (light || motion != null) 1f else 0.5f)
                drawPath(edge, shine)
                drawPath(edge, rim, style = Stroke(width * 1.2f))
                if (busy) {
                    val ring = radius * 1.14f
                    drawArc(ink, progress * 360f, 115f, false, center - Offset(ring, ring), Size(ring * 2, ring * 2),
                        style = Stroke(width * 2f, cap = StrokeCap.Round))
                }
                val glyphColor = if (motion != null) ink else colors.onSurfaceVariant
                val stroke = radius * 0.055f
                drawArc(glyphColor, -55f, 290f, false, center - Offset(glyph, glyph), Size(glyph * 2, glyph * 2),
                    style = Stroke(stroke, cap = StrokeCap.Round))
                drawLine(glyphColor, center - Offset(0f, glyph * 1.3f), center - Offset(0f, glyph * 0.15f), stroke, StrokeCap.Round)
            }
        })
}
