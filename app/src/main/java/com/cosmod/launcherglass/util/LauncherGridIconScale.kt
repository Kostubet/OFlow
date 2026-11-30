package com.cosmod.launcherglass.util

import kotlin.math.abs

internal object LauncherGridIconScale {
    fun baseScale(observed: Float, previouslyApplied: Float?, previousBase: Float?, explicit: Float?): Float {
        if (explicit != null) return explicit
        return if (observed == previouslyApplied) previousBase ?: observed else observed
    }

    fun interpolate(normal: Float, enlarged: Float, progress: Float): Float =
        normal + (enlarged - normal) * progress

    fun reorderPivot(iconCenter: Float, nativePivot: Float, nativeScale: Float): Float {
        // Blend into the stock pivot during a reorder bounce and return to the resting icon center.
        val progress = (abs(nativeScale - 1f) / .08f).coerceAtMost(1f)
        return interpolate(iconCenter, nativePivot, progress * progress * (3f - 2f * progress))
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

    fun fitGridAxis(
        requested: Float, slot: Int, center: Float, footprint: Float,
        cell: Int, iconCenter: Float, iconSize: Int, iconScale: Float, minimumInset: Float,
    ): Float {
        if (requested <= 1f || footprint <= 0f) return requested
        val iconHalf = iconSize * iconScale / 2f
        val startInset = maxOf(minimumInset, iconCenter - iconHalf)
        val endInset = maxOf(minimumInset, cell - iconCenter - iconHalf)
        val available = 2f * minOf(center - startInset, slot - center - endInset) / footprint
        return minOf(requested, maxOf(1f, available))
    }
}
