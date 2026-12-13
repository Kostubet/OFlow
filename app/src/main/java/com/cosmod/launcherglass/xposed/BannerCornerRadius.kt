package com.cosmod.launcherglass.xposed

/** Expansion stretches the plate while leaving the collapsed corner radius in pixels. */
internal fun bannerCornerRadius(width: Int, height: Int, collapsedHeight: Int, percent: Int): Float =
    minOf(collapsedHeight * (percent.coerceIn(0, 50) / 100f), width * .5f, height * .5f).coerceAtLeast(0f)
