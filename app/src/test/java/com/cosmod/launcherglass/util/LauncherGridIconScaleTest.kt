package com.cosmod.launcherglass.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherGridIconScaleTest {
    private fun size(percent: Int, stock: Int = 180, width: Int = 288, height: Int = 346,
                     label: Int = 56, gap: Int = 4, appearance: Int = 100): Int =
        LauncherGridIconScale.pixelSize(stock, percent, appearance, width, height, label, gap)

    @Test
    fun fullRangeAndRebindAlwaysUseTheStockProfile() {
        val settings = listOf(100, 110, 110, 130, 150, 70, 100)
        assertEquals(listOf(180, 198, 198, 234, 270, 126, 180), settings.map { size(it) })
        assertEquals(270, size(170))
        assertEquals(126, size(50))
    }

    @Test
    fun smallTopInsetDoesNotBlockGrowth() {
        // With the old top inset of 13 px this stopped at 196, even with 213 px available.
        assertEquals(213, size(130, width = 223, height = 270, label = 45, gap = 5))
    }

    @Test
    fun labelAndGridLimitTheWholeProfileWithoutShrinkingStock() {
        assertEquals(202, size(150, height = 266))
        assertEquals(258, size(150, height = 266, label = 0))
        assertEquals(180, size(150, width = 175))
        assertEquals(180, size(100, height = 168))
        assertEquals(144, size(80, height = 168))
        assertEquals(180, size(150, height = 0))
    }

    @Test
    fun largeDesktopComposesOnceAndRespectsTheSameCeiling() {
        assertEquals(212, size(100, appearance = 118))
        assertEquals(270, size(150, appearance = 118))
        assertEquals(180, size(100))
    }

    @Test
    fun everySliderStepIsMonotonicAcrossGridAndThemeChanges() {
        for (stock in listOf(160, 224, 240)) {
            for (width in listOf(210, 264, 320, 400)) {
                val sizes = (70..150).map { size(it, stock, width, height = 420) }
                assertTrue(sizes.zipWithNext().all { (a, b) -> a <= b })
                assertTrue(sizes.all { it <= maxOf(stock, width - 8) })
                assertEquals(stock, sizes[30])
            }
        }
    }
}
