package dev.irohaco.core.designsystem.component

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.luminance
import dev.irohaco.core.designsystem.motion.rememberReducedMotion

/**
 * A soft band of light that crosses what it is drawn on while something loads, behind the content of the element.
 * It rests before each crossing, so a short wait stays still; and it is still when motion is reduced.
 */
@Composable
fun Modifier.movingLight(on: Boolean, blendMode: BlendMode = BlendMode.SrcOver): Modifier {
    if (!on || rememberReducedMotion()) return this
    val sweep = rememberInfiniteTransition(label = "light").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(SWEEP_MS, delayMillis = REST_MS)),
        label = "light",
    )
    // Lighter than the cells in both themes; pale cells need far more of it to show.
    val light = Color.White.copy(alpha = if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) 0.6f else 0.08f)
    return drawBehind { drawLight(sweep.value, light, blendMode) }
}

private fun DrawScope.drawLight(sweep: Float, light: Color, blendMode: BlendMode) {
    val band = Offset(size.width, size.width * SLANT)
    val before = -band.getDistanceSquared() / size.width
    val after = size.width + size.height * SLANT
    val start = Offset(before + (after - before) * sweep, 0f)
    val clear = light.copy(alpha = 0f)
    drawRect(Brush.linearGradient(listOf(clear, light, clear), start, start + band), blendMode = blendMode)
}

private const val SWEEP_MS = 2800
private const val REST_MS = 800
private const val SLANT = 0.35f
