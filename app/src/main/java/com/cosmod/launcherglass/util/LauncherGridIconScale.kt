package com.cosmod.launcherglass.util

import kotlin.math.roundToInt

internal object LauncherGridIconScale {
    const val MIN_PERCENT = 70
    const val MAX_PERCENT = 150

    /** Always start with the unmodified ColorOS profile, including its theme and grid choice. */
    fun pixelSize(
        stock: Int,
        percent: Int,
        appearancePercent: Int,
        cellWidth: Int,
        cellHeight: Int,
        labelHeight: Int,
        gap: Int,
    ): Int {
        if (stock <= 0 || cellWidth <= 0 || cellHeight <= 0 || labelHeight < 0 || gap < 0) return stock
        val ratio = (percent.coerceIn(MIN_PERCENT, MAX_PERCENT) * appearancePercent / 10_000f)
            .coerceIn(MIN_PERCENT / 100f, MAX_PERCENT / 100f)
        // The launcher centers the whole icon + label block. The old top inset is not a size limit.
        val available = minOf(cellWidth, cellHeight - labelHeight) - 2 * gap
        return (stock * ratio).roundToInt().coerceIn(1, maxOf(stock, available))
    }
}
