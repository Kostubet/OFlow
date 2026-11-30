package com.cosmod.launcherglass.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusBarBlurProfileTest {
    @Test
    fun coverageFallsMonotonicallyAndEndsAtZeroAcrossSmoothnessRange() {
        for (smoothness in 0..100) {
            val profile = StatusBarBlurProfile(40, 100, smoothness, 0)
            assertEquals(1f, profile.coverage(0f), 0f)
            assertEquals(0f, profile.coverage(1f), 0f)
            var previous = 1f
            for (position in 1..100) {
                val coverage = profile.coverage(position / 100f)
                assertTrue(coverage in 0f..previous)
                previous = coverage
            }
        }
    }

    @Test
    fun smoothnessSoftensTheEndOfTheTransition() {
        val linear = StatusBarBlurProfile(40, 100, 0, 0)
        val eased = linear.copy(smoothness = 100)
        assertTrue(eased.coverage(0.9f) < linear.coverage(0.9f))
        assertTrue(eased.coverage(0.1f) < linear.coverage(0.1f))
    }

    @Test
    fun radiusFallsInAtMostFourSharedSteps() {
        val profile = StatusBarBlurProfile(100, 100, 75, 0)
        val radii = (0..100).map { profile.bandRadius(60, profile.coverage(it / 100f)) }
        assertEquals(listOf(60, 45, 30, 15), radii.distinct())
        assertTrue(radii.zipWithNext().all { (above, below) -> below <= above })
    }

    @Test
    fun heightUsesTheSystemBarAndRadiusUsesDensity() {
        val profile = StatusBarBlurProfile(40, 100, 75, 0)
        assertEquals(123, profile.heightPixels(123))
        assertEquals(62, profile.copy(height = 50).heightPixels(123))
        assertEquals(154, profile.copy(height = 125).heightPixels(123))
        assertEquals(246, profile.copy(height = 200).heightPixels(123))
        assertEquals(0, profile.heightPixels(0))
        assertTrue(profile.radiusPixels(3f) > profile.radiusPixels(1f))
        assertTrue(profile.copy(intensity = 100).radiusPixels(3f) > profile.radiusPixels(3f))
    }
}
