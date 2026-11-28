package com.cosmod.launcherglass.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderPresentationTest {
    @Test
    fun pagerFillsPanelWhileKeepingAllThreeRowsInside() {
        val scale = FolderPresentation.gridScale(300, 342, 205f, 210f)
        assertTrue(scale > 1.12f)
        assertEquals(288f, 205 * scale, .01f)
        assertTrue(210 * scale < 342)
    }

    @Test
    fun transitionAcceleratesAndDeceleratesWithoutOvershooting() {
        val samples = (0..20).map { FolderPresentation.ease(it / 20f) }
        val advances = samples.zipWithNext { from, to -> to - from }

        assertEquals(0f, samples.first(), 0f)
        assertEquals(1f, samples.last(), 0f)
        assertTrue(advances.all { it > 0f })
        assertTrue(advances.take(10).zipWithNext().all { (a, b) -> b > a })
        assertTrue(advances.takeLast(10).zipWithNext().all { (a, b) -> b < a })
    }
}
