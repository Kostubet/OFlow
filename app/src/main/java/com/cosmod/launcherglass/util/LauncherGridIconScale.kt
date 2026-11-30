package com.cosmod.launcherglass.util

import kotlin.math.roundToInt

internal object LauncherGridIconScale {
    data class Footprint(val top: Int, val size: Int) {
        val bottom get() = top + size
    }

    fun pixelSize(native: Int, ratio: Float): Int = (native * ratio).roundToInt().coerceAtLeast(1)

    fun footprint(top: Int, native: Int, cellWidth: Int, cellHeight: Int, ratio: Float, gap: Float): Footprint {
        if (ratio == 1f || native <= 0) return Footprint(top, native)
        val limit = if (cellWidth > 0 && cellHeight > 0) {
            fit(ratio, 1f, cellWidth, cellHeight, cellWidth / 2f, top + native / 2f, native, native, gap)
        } else ratio
        val size = pixelSize(native, limit)
        return Footprint(top + (native - size) / 2, size)
    }

    fun fit(
        requested: Float, nativeRatio: Float, slotWidth: Int, slotHeight: Int,
        centerX: Float, centerY: Float, iconWidth: Int, iconHeight: Int, gap: Float,
    ): Float {
        if (iconWidth <= 0 || iconHeight <= 0) return requested
        return minOf(fitAxis(requested, nativeRatio, slotWidth, centerX, iconWidth.toFloat(), gap),
            fitAxis(requested, nativeRatio, slotHeight, centerY, iconHeight.toFloat(), gap))
    }

    fun fitAxis(requested: Float, nativeRatio: Float, slot: Int, center: Float, footprint: Float, gap: Float): Float {
        if (requested <= nativeRatio || footprint <= 0f) return requested
        val available = 2f * (minOf(center, slot - center) - gap) / footprint
        return minOf(requested, maxOf(nativeRatio, available))
    }
}
