package com.cosmod.launcherglass.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderPresentationTest {
    @Test
    fun indicatorStaysInsideNativePanelAtDifferentOffsets() {
        for (top in listOf(0, 80, 234)) {
            for (height in listOf(300, 720, 1100)) {
                for (size in listOf(12, 48, 96)) {
                    val y = FolderGeometry.indicatorTop(top, height, size)
                    assertTrue(y >= top && y + size <= top + height)
                    assertEquals(minOf(top + height * .945f, top + height - size * .5f), y + size * .5f, .001f)
                }
            }
        }
    }

    @Test
    fun panelBlurFollowsTheMovingFrameInBothDirections() {
        val samples = (0..100).map { FolderPresentation.panelRadius(20, it / 100f) }
        assertEquals(0f, samples.first(), 0f)
        assertEquals(10f, samples[50], 0f)
        assertEquals(20f, samples.last(), 0f)
        assertTrue(samples.zipWithNext().all { (a, b) -> b - a in .199f.. .201f })
        assertEquals(0f, FolderPresentation.panelRadius(0, .8f), 0f)
    }

    @Test
    fun blurStaysMonotoneAndReusesFilterStops() {
        val steps = (0..48).map { FolderPresentation.blurStep(.5f, it / 48f) }
        assertEquals(0, steps.first())
        assertEquals(8, steps.last())
        assertTrue(steps.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(9, steps.distinct().size)
        assertEquals(0, FolderPresentation.blurStep(0f, 1f))
        assertEquals(16, FolderPresentation.blurStep(1f, 1.02f))
    }

    @Test
    fun workspaceBlurPreservesNativeMaximumAndSupportsZero() {
        assertEquals(0f, FolderWorkspaceBlur.target(-1), 0f)
        assertEquals(0f, FolderWorkspaceBlur.target(0), 0f)
        assertEquals(.45f, FolderWorkspaceBlur.target(45), .0001f)
        assertEquals(1f, FolderWorkspaceBlur.target(100), 0f)
        assertEquals(1f, FolderWorkspaceBlur.target(150), 0f)
    }

    @Test
    fun transitionAcceleratesAndDeceleratesWithoutOvershooting() {
        val samples = (0..20).map { FolderPresentation.ease(it / 20f) }
        val advances = samples.zipWithNext { from, to -> to - from }

        assertEquals(0f, samples.first(), 0f)
        assertEquals(1f, samples.last(), 0f)
        assertEquals(.8125f, samples[10], .0001f)
        assertTrue(advances.last() < .0001f)
        assertTrue(advances.all { it > 0f })
        assertTrue(advances.take(5).zipWithNext().all { (a, b) -> b > a })
        assertTrue(advances.takeLast(15).zipWithNext().all { (a, b) -> b < a })
    }

    @Test
    fun partialReversalsUseCurrentDistanceAndRespectNativeDuration() {
        assertEquals(390L, FolderPresentation.duration(true, 0f, 0L))
        assertEquals(310L, FolderPresentation.duration(false, 1f, 0L))
        assertEquals(155L, FolderPresentation.duration(false, .25f, 0L))
        assertEquals(195L, FolderPresentation.duration(true, .75f, 0L))
        assertEquals(240L, FolderPresentation.duration(true, 0f, 240L))
    }
}
