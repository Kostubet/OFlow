package com.cosmod.launcherglass.util

internal object LauncherGridIconScale {
    fun baseScale(observed: Float, previouslyApplied: Float?, previousBase: Float?, explicit: Float?): Float {
        if (explicit != null) return explicit
        return if (observed == previouslyApplied) previousBase ?: observed else observed
    }

    fun interpolate(normal: Float, enlarged: Float, progress: Float): Float =
        normal + (enlarged - normal) * progress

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
