package com.cosmod.launcherglass.util

import kotlin.math.roundToInt

internal object DarkIconPlate {
    data class Layers(val tintAlpha: Int, val backdropAlpha: Int)

    fun layers(plateAlpha: Int, blurOpacity: Int): Layers {
        // Limit the blurred contribution so the "Dark" preset keeps its contrast.
        val blurredShare = .38f * blurOpacity.coerceIn(0, 100) / 100f
        val tint = (plateAlpha * (1f - blurredShare)).roundToInt()
        // Compositing the tint over its sample must preserve the configured total alpha.
        val backdrop = if (tint == 255) 0 else ((plateAlpha - tint) * 255f / (255 - tint)).roundToInt()
        return Layers(tint, backdrop)
    }

    fun gradient(alpha: Int): IntArray =
        intArrayOf(0x222326, 0x17181a, 0x111112).apply {
            for (index in indices) this[index] = this[index] or (alpha shl 24)
        }
}
