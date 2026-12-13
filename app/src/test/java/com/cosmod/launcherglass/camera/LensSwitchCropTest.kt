package com.cosmod.launcherglass.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LensSwitchCropTest {
    @Test
    fun `nominal lens boundaries include all reported directions`() {
        assertTrue(LensSwitchRules.crossesLensBoundary(3.0, 1.0))
        assertTrue(LensSwitchRules.crossesLensBoundary(3.0, 0.6))
        assertTrue(LensSwitchRules.crossesLensBoundary(1.0, 0.6))
        assertTrue(LensSwitchRules.crossesLensBoundary(0.6, 3.0))
        assertFalse(LensSwitchRules.crossesLensBoundary(1.0, 2.5))
        assertFalse(LensSwitchRules.crossesLensBoundary(3.0, 6.0))
    }

    @Test
    fun `crop starts on the new lens and decays with photo bezier tail for each reported zoom out`() {
        for ((start, target, expected) in listOf(
            Triple(3.0, 1.0, 3.0f),
            Triple(3.0, 0.6, 3.0f),
            Triple(1.0, 0.6, 1.0f / 0.6f),
        )) {
            val bridge = LensSwitchCropBridge()
            bridge.beginZoomOut(start, target, 450L, 1_000L)
            assertEquals(1f, bridge.currentScale(1_000L), 0f)
            bridge.onPreviewFrame(start, "old", 1_030L)
            assertEquals(1f, bridge.currentScale(1_200L), 0f)
            bridge.onPreviewFrame(target, "new", 1_230L)
            assertEquals(expected, bridge.currentScale(1_230L), 0.0001f)
            val midScale = bridge.currentScale(1_380L)
            val lateScale = bridge.currentScale(1_550L)
            assertTrue("Mid scale out of range: $midScale", midScale in 1.005f..(expected - 0.001f))
            assertTrue("Crop should keep relaxing monotonically: $lateScale vs $midScale", lateScale in 1.0f..midScale)
            assertEquals(1f, bridge.currentScale(1_700L), 0f)
            assertFalse(bridge.isWatching(1_731L))
        }
    }

    @Test
    fun `fast changes in applied ratio on one lens leave crop neutral`() {
        val bridge = LensSwitchCropBridge()
        bridge.beginZoomOut(3.0, 0.6, 550L, 1_000L)
        for ((index, ratio) in listOf(3.0, 2.798, 2.232, 1.801, 1.60).withIndex()) {
            val now = 1_000L + index * 33L
            bridge.onPreviewFrame(ratio, "tele", now)
            assertEquals(1f, bridge.currentScale(now), 0f)
        }
    }

    @Test
    fun `a smooth physical handover leaves the stock scale intact`() {
        val bridge = LensSwitchCropBridge()
        bridge.beginZoomOut(3.0, 1.0, 450L, 1_000L)
        bridge.onPreviewFrame(1.24, "tele", 1_030L)
        bridge.onPreviewFrame(1.20, "wide", 1_063L)
        assertEquals(1f, bridge.currentScale(1_063L), 0f)
    }

    @Test
    fun `duplicate requests and out of order frames do not restart a handover`() {
        val bridge = LensSwitchCropBridge()
        bridge.beginZoomOut(3.0, 1.0, 450L, 1_000L)
        bridge.onPreviewFrame(3.0, "tele", 1_030L)
        bridge.beginZoomOut(2.9, 1.0, 450L, 1_064L)
        bridge.onPreviewFrame(1.0, "wide", 1_100L)
        assertEquals(3.0f, bridge.currentScale(1_100L), 0.0001f)
        bridge.onPreviewFrame(3.0, "tele", 1_040L)
        bridge.onPreviewFrame(1.0, "wide", 1_320L)
        assertTrue(bridge.currentScale(1_320L) in 1.01f..1.6f)
    }

    @Test
    fun `a new lens without capture metadata or after a long pause does not crop`() {
        val bridge = LensSwitchCropBridge()
        bridge.beginZoomOut(3.0, 1.0, 450L, 1_000L)
        bridge.onPreviewFrame(3.0, "tele", 1_033L)
        bridge.onPreviewFrame(1.0, null, 1_066L)
        bridge.onPreviewFrame(1.0, "wide", 1_099L)
        assertEquals(1f, bridge.currentScale(1_099L), 0f)

        bridge.beginZoomOut(1.0, 0.6, 450L, 2_000L)
        bridge.onPreviewFrame(1.0, "wide", 2_033L)
        bridge.onPreviewFrame(0.6, "ultrawide", 3_900L)
        assertEquals(1f, bridge.currentScale(3_900L), 0f)
    }

    @Test
    fun `zooming in cancels a pending zoom out without applying an artificial scale`() {
        val bridge = LensSwitchCropBridge()
        bridge.beginZoomOut(3.0, 1.0, 450L, 1_000L)
        bridge.onPreviewFrame(3.0, "tele", 1_033L)
        bridge.beginZoomOut(1.0, 3.0, 450L, 1_050L)
        bridge.onPreviewFrame(1.0, "wide", 1_066L)
        assertFalse(bridge.isWatching(1_066L))
        assertEquals(1f, bridge.currentScale(1_066L), 0f)
    }

    @Test
    fun `rapid retargeting during zoom out preserves lens history without cropping stale frames`() {
        val bridge = LensSwitchCropBridge()
        bridge.beginZoomOut(3.0, 1.0, 500L, 1_000L)
        bridge.onPreviewFrame(3.0, "tele", 1_033L)
        // Before handover arrives, user immediately taps 0.6x while still on tele.
        bridge.beginZoomOut(2.6, 0.6, 580L, 1_066L)
        assertEquals(1f, bridge.currentScale(1_066L), 0f)
        // First physical handover to wide still triggers smooth bridge from preserved tele history.
        bridge.onPreviewFrame(1.5, "wide", 1_120L)
        assertEquals(2.0f, bridge.currentScale(1_120L), 0.0001f)
        // Second handover to ultrawide keeps decaying smoothly, while an unrelated ~1.8s drop stays neutral.
        bridge.onPreviewFrame(0.6, "ultrawide", 1_200L)
        assertTrue(bridge.currentScale(1_200L) in 1.5f..3.0f)
        assertEquals(1f, bridge.currentScale(3_000L), 0f)
    }

    @Test
    fun `smooth wheel crossing avoids crop when HAL matches commanded ratio`() {
        val bridge = LensSwitchCropBridge()
        bridge.beginZoomOut(3.5, 0.6, 550L, 1_000L)
        bridge.onPreviewFrame(3.1, "tele", 1_016L, commandedRatio = 3.1)
        // Smooth commanded drop from 3.1x to 2.4x stays aligned with commandedRatio: no false GL crop.
        bridge.onPreviewFrame(2.4, "wide", 1_033L, commandedRatio = 2.4)
        assertEquals(1f, bridge.currentScale(1_033L), 0f)

        // When HAL unexpectedly snaps to 1.0x while commandedRatio is still 2.6x, crop bridge engages.
        val unexpected = LensSwitchCropBridge()
        unexpected.beginZoomOut(3.5, 0.6, 550L, 1_000L)
        unexpected.onPreviewFrame(3.0, "tele", 1_016L, commandedRatio = 3.0)
        unexpected.onPreviewFrame(1.0, "wide", 1_033L, commandedRatio = 2.6)
        assertEquals(3.0f, unexpected.currentScale(1_033L), 0.0001f)
    }
}
