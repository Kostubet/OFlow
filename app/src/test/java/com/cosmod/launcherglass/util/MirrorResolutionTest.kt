package com.cosmod.launcherglass.util

import org.junit.Assert.assertEquals
import org.junit.Test

class MirrorResolutionTest {
    private val budget = 8_333_333L

    @Test
    fun isolatedCaptureSpikesKeepFullWallpaperResolution() {
        val resolution = MirrorResolution()
        repeat(96) { resolution.record(if (it % 5 == 0) budget * 2 else budget / 2, budget) }
        assertEquals(0.5f, resolution.scale, 0f)
    }

    @Test
    fun sustainedOverrunsReduceResolutionAndRecoveryRestoresIt() {
        val resolution = MirrorResolution()
        repeat(32) { resolution.record(budget * 2, budget) }
        assertEquals(0.375f, resolution.scale, 0f)
        repeat(120) { resolution.record(budget, budget) }
        assertEquals(0.375f, resolution.scale, 0f)
        repeat(120) { resolution.record(budget / 2, budget) }
        assertEquals(0.5f, resolution.scale, 0f)
    }
}
