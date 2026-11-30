package com.cosmod.launcherglass.xposed

import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.roundToInt

internal data class StatusBarBlurProfile(
    val intensity: Int,
    val height: Int,
    val smoothness: Int,
    val dimming: Int,
) {
    fun heightPixels(statusBarHeight: Int): Int =
        (statusBarHeight * (height / 100f)).roundToInt().coerceAtLeast(0)

    fun radiusPixels(density: Float): Int =
        ((2f + intensity * 0.16f) * density).roundToInt().coerceAtLeast(1)

    // Reuse four compositor kernels while applying a separate blend weight to each band.
    fun bandRadius(maxRadius: Int, strength: Float): Int {
        val kernel = ceil(strength * 4f).toInt().coerceIn(1, 4)
        return (maxRadius * kernel / 4f).roundToInt().coerceAtLeast(1)
    }

    fun coverage(position: Float): Float {
        val remaining = 1f - position.coerceIn(0f, 1f)
        return remaining.pow(1f + smoothness * 0.015f)
    }
}
