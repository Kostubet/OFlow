package com.cosmod.launcherglass.xposed

/**
 * Expansion stretches the plate while leaving the collapsed corner radius in pixels.
 * [limit] keeps the icon inside the corner.
 */
internal fun bannerCornerRadius(
    width: Int, height: Int, collapsedHeight: Int, percent: Int, limit: Float = NotificationCornerLimit.current,
): Float = minOf(minOf(collapsedHeight * (percent.coerceIn(0, 50) / 100f), width * .5f, height * .5f), limit).coerceAtLeast(0f)
