package com.cosmod.launcherglass.util

import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class PerformancePolicyTest {
    @Test fun liveSurfacesUseTheirOwnRadiusAndStaticOnesRetainFullHeight() {
        val sharp = PerformancePolicy.wallpaperHeightLimit(live = true, radius = 0)
        val blurred = PerformancePolicy.wallpaperHeightLimit(live = true, radius = 25)
        assertTrue(sharp > blurred)
        assertEquals(PerformancePolicy.sourceHeight, PerformancePolicy.wallpaperHeightLimit(false, 25))
        assertEquals(PerformancePolicy.sourceHeight, PerformancePolicy.wallpaperHeightLimit(false, 0))
    }

    @Test
    fun `panelCaptureFps keeps stationary panels responsive above 24fps in default mode`() {
        val idle = PerformancePolicy.panelCaptureFps(moving = false)
        val moving = PerformancePolicy.panelCaptureFps(moving = true)
        assertTrue("Expected idle panel FPS >= 48 in default balanced/auto mode, got $idle", idle >= 48)
        assertTrue("Expected moving panel FPS >= 60 in default mode, got $moving", moving >= 60)
        assertTrue("Expected moving FPS >= idle FPS", moving >= idle)
    }

    @Test
    fun `sensorMicros avoids excessive high-frequency wakeups`() {
        assertTrue("Expected sensorMicros >= 33333 (<=30 Hz), got ${PerformancePolicy.sensorMicros}", PerformancePolicy.sensorMicros >= 33_333)
    }

    @Test
    fun `liveTargetHeightLimit downscales blurred live wallpapers`() {
        assertTrue(PerformancePolicy.liveTargetHeightLimit(radius = 25, eco = false, bal = false) <= 540)
        assertTrue(PerformancePolicy.liveTargetHeightLimit(radius = 25, eco = false, bal = true) <= 480)
        assertTrue(PerformancePolicy.liveTargetHeightLimit(radius = 25, eco = true, bal = false) <= 360)
        assertTrue(
            PerformancePolicy.liveTargetHeightLimit(radius = 0, eco = false, bal = false) >
                PerformancePolicy.liveTargetHeightLimit(radius = 25, eco = false, bal = false),
        )
    }
}
