package com.wdtt.client

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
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
    val motion = rememberInfiniteTransition(label = "connection orb").animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(4200, easing = LinearEasing), RepeatMode.Restart),
        label = "connection phase",
    )
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale = animateFloatAsState(if (pressed) .93f else 1f, tween(140), label = "orb press")
    val activity = animateFloatAsState(if (connected || busy) 1f else 0f, tween(220), label = "orb status")
    val activeMotion = connected || busy
    Box(modifier.semantics { contentDescription = label }
        .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
        .graphicsLayer {
            val breathe = if (activeMotion) 1f else 1f + .012f * sin(motion.value * (2 * PI).toFloat())
            scaleX = pressScale.value * breathe
            scaleY = scaleX
        }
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
            val angles = FloatArray(72) { it * (2 * PI / 72).toFloat() }
            val xs = FloatArray(angles.size) { cos(angles[it]) }
            val ys = FloatArray(angles.size) { sin(angles[it]) }
            val waveSin = FloatArray(angles.size) { sin(8 * angles[it]) }
            val waveCos = FloatArray(angles.size) { cos(8 * angles[it]) }
            val curveSin = FloatArray(angles.size) { sin(3 * angles[it]) }
            val curveCos = FloatArray(angles.size) { cos(3 * angles[it]) }
            val width = 1.dp.toPx()
            val glyph = radius * 0.34f
            fun outline(path: Path, phase: Float, strength: Float) {
                val sine = sin(phase)
                val cosine = cos(phase)
                path.rewind()
                for (index in angles.indices) {
                    val wave = waveSin[index] * cosine + waveCos[index] * sine
                    val curve = curveSin[index] * cosine - curveCos[index] * sine
                    val r = radius * (1f + strength * (.06f * wave + .02f * curve))
                    val x = center.x + xs[index] * r
                    val y = center.y + ys[index] * r
                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
            }
            val idleEdge = Path().also { outline(it, 0f, .32f) }
            onDrawBehind {
                val progress = motion.value
                val active = activity.value
                if (active > .01f) {
                    drawCircle(glow, radius * 1.55f, center, alpha = active)
                    repeat(3) { ring ->
                        val wave = (progress + ring / 3f) % 1f
                        drawCircle(ink.copy(alpha = .27f * active * (1f - wave) * (1f - wave)),
                            radius * (1.08f + 0.5f * wave), center, style = Stroke(width))
                    }
                }
                val path = if (activeMotion) edge.also { outline(it, progress * (2 * PI).toFloat(), .32f + active * .68f) } else idleEdge
                rotate(progress * 360f, center) {
                    drawPath(path, body, alpha = if (light) 1f else .5f + active * .5f)
                    drawPath(path, shine)
                    drawPath(path, rim, style = Stroke(width * 1.2f))
                }
                if (busy) {
                    val ring = radius * 1.14f
                    drawArc(ink, progress * 1080f, 115f, false, center - Offset(ring, ring), Size(ring * 2, ring * 2),
                        style = Stroke(width * 2f, cap = StrokeCap.Round))
                }
                val glyphColor = androidx.compose.ui.graphics.lerp(colors.onSurfaceVariant, ink, active)
                val stroke = radius * 0.055f
                drawArc(glyphColor, -55f, 290f, false, center - Offset(glyph, glyph), Size(glyph * 2, glyph * 2),
                    style = Stroke(stroke, cap = StrokeCap.Round))
                drawLine(glyphColor, center - Offset(0f, glyph * 1.3f), center - Offset(0f, glyph * 0.15f), stroke, StrokeCap.Round)
            }
        })
}
