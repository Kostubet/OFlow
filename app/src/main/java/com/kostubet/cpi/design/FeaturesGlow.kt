package com.kostubet.cpi.design

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
internal fun FeaturesGlow(modifier: Modifier, animate: Boolean) {
    val dark = COUITheme.colorScheme.isDark
    val movement = if (animate) {
        rememberInfiniteTransition(label = "Features glow").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 8_000, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "Light position",
        )
    } else null

    Box(modifier.drawWithCache {
        val red = if (dark) Color(0x365F152B) else Color(0x16A81D34)
        val purple = if (dark) Color(0x482E1948) else Color(0x173F225F)
        val redLight = glowBrush(red)
        val purpleLight = glowBrush(purple)
        onDrawBehind {
            if (size.isEmpty()) return@onDrawBehind
            val phase = movement?.value ?: 0f
            glow(redLight, x = 0.90f - 0.09f * phase, y = 0.20f + 0.07f * phase, opacity = 1f - 0.12f * phase)
            glow(purpleLight, x = 0.08f + 0.12f * phase, y = 0.78f - 0.07f * phase, opacity = 0.88f + 0.12f * phase)
        }
    })
}

private fun glowBrush(color: Color) = Brush.radialGradient(
    0f to color,
    0.36f to color.copy(alpha = color.alpha * 0.78f),
    0.68f to color.copy(alpha = color.alpha * 0.26f),
    1f to color.copy(alpha = 0f),
    center = Offset.Zero,
    radius = 1f,
)

private fun DrawScope.glow(brush: Brush, x: Float, y: Float, opacity: Float) {
    val radiusX = size.width * 0.97f
    val radiusY = size.height * 0.55f
    translate(left = size.width * x, top = size.height * y) {
        scale(scaleX = radiusX, scaleY = radiusY, pivot = Offset.Zero) {
            drawCircle(brush = brush, radius = 1f, center = Offset.Zero, alpha = opacity)
        }
    }
}
