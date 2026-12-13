package com.cosmod.launcherglass.util

import kotlin.math.abs

/** Follows native resize progress, including a gesture reversed before it reaches either endpoint. */
internal class AppGenieTrajectory {
    data class Frame(val center: Float, val size: Float, val blend: Float)
    private var initial = Float.NaN
    private var initialSize = 0f

    fun sample(progress: Float, opening: Boolean, iconDistance: Float): Frame? {
        if (progress !in 0f..1f || !iconDistance.isFinite() || iconDistance <= 0f) return null
        if (initial.isNaN()) {
            initial = progress
            initialSize = sizeAt(progress)
        }
        val distance = if (opening) 1f - initial else initial
        val release = smooth(abs(progress - initial) / (distance * .10f).coerceAtLeast(.01f))
        val distanceWeight = smooth(iconDistance / .28f)
        val center = smooth(progress / CENTER_PHASE)
        val size = sizeAt(progress)
        // Anchor late starts to their actual native size. Crossfading the size from
        // native over the first frames could make an opening window shrink again.
        val anchoredSize = when {
            initialSize <= 0f || initialSize >= 1f -> size
            progress < initial -> size * initial / initialSize
            else -> initial + (size - initialSize) * (1f - initial) / (1f - initialSize)
        }
        return Frame(center, progress + (anchoredSize - progress) * distanceWeight, release * distanceWeight)
    }

    private fun sizeAt(progress: Float): Float {
        val travelSlope = TRAVEL_SIZE / CENTER_PHASE
        if (progress <= CENTER_PHASE) {
            return progress * (.30f + (travelSlope - .30f) * smooth(progress / CENTER_PHASE))
        }
        // Match the travel phase's speed at the join and the native resize speed at full size.
        val duration = 1f - CENTER_PHASE
        val t = (progress - CENTER_PHASE) / duration
        val remaining = 1f - t
        val departure = t * remaining * remaining
        val arrival = -t * t * remaining
        return TRAVEL_SIZE + (1f - TRAVEL_SIZE) * smooth(t) + duration * (travelSlope * departure + arrival)
    }

    private fun smooth(progress: Float): Float {
        val t = progress.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private companion object {
        const val CENTER_PHASE = .48f
        const val TRAVEL_SIZE = .22f
    }
}
