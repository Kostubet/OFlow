package com.cosmod.launcherglass.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LensSwitchCropTest {

    @Test
    fun `lensIndex maps ultrawide wide and telephoto bands`() {
        assertEquals(0, LensSwitchRules.lensIndex(0.6))
        assertEquals(0, LensSwitchRules.lensIndex(0.998))
        assertEquals(1, LensSwitchRules.lensIndex(1.0))
        assertEquals(1, LensSwitchRules.lensIndex(2.5))
        assertEquals(1, LensSwitchRules.lensIndex(2.998))
        assertEquals(2, LensSwitchRules.lensIndex(3.0))
        assertEquals(2, LensSwitchRules.lensIndex(6.0))
        assertFalse(LensSwitchRules.crossesLensBoundary(1.0, 2.5))
        assertTrue(LensSwitchRules.crossesLensBoundary(0.6, 1.0))
        assertTrue(LensSwitchRules.crossesLensBoundary(3.0, 1.0))
    }

    @Test
    fun `same-lens transitions stay inactive at neutral scale`() {
        val bridge = LensSwitchCropBridge()

        bridge.beginAnimatedMove(1.0, 2.5, 450L, 1_000L)
        assertFalse(bridge.isActive(1_000L))
        assertEquals(1.0f, bridge.currentScale(1_100L), 0.0001f)

        bridge.onDiscreteLensSwitch(1.0, 2.0, 300L, 2_000L)
        assertFalse(bridge.isActive(2_000L))
        assertEquals(1.0f, bridge.currentScale(2_100L), 0.0001f)
    }

    @Test
    fun `flowing 16ms animated frames keep GL crop at neutral`() {
        val bridge = LensSwitchCropBridge()
        bridge.beginAnimatedMove(0.6, 3.0, 600L, 1_000L)
        assertTrue(bridge.isActive(1_000L))

        var t = 1_016L
        while (t <= 1_600L) {
            val progress = (t - 1_000L) / 600.0
            val ratio = 0.6 + (3.0 - 0.6) * photoZoomEase(progress)
            bridge.onPreviewFrame(ratio, t)
            assertEquals(1.0f, bridge.currentScale(t), 0.001f)
            t += 16L
        }

        assertEquals(1.0f, bridge.currentScale(1_950L), 0.001f)
        assertFalse(bridge.isActive(1_950L))
    }

    @Test
    fun `200ms ascending stall engages bounded crop and settles cleanly`() {
        val bridge = LensSwitchCropBridge()
        bridge.beginAnimatedMove(1.0, 3.0, 600L, 1_000L)
        bridge.onPreviewFrame(1.03, 1_016L)

        var peak = 1.0f
        var t = 1_032L
        while (t <= 1_216L) {
            peak = maxOf(peak, bridge.currentScale(t))
            t += 16L
        }

        assertTrue("Expected stall crop > 1.05f, was $peak", peak > 1.05f)
        assertTrue(
            "Expected stall crop <= ${LensSwitchCropBridge.MAX_ASCENDING_STALL_SCALE}, was $peak",
            peak <= LensSwitchCropBridge.MAX_ASCENDING_STALL_SCALE + 0.0001f,
        )

        bridge.onPreviewFrame(2.95, 1_232L)
        val afterResume = bridge.currentScale(1_900L)
        assertEquals(1.0f, afterResume, 0.003f)
        assertFalse(bridge.isActive(1_950L))
    }

    @Test
    fun `animated descending physical handover catches ratio drop and settles to 1_0`() {
        val bridge = LensSwitchCropBridge()
        bridge.beginAnimatedMove(3.0, 1.0, 600L, 1_000L)
        bridge.onPreviewFrame(2.98, 1_016L)
        bridge.onPreviewFrame(2.92, 1_032L)
        bridge.onPreviewFrame(2.1, 1_048L)

        val engaged = bridge.currentScale(1_048L)
        assertTrue("Expected descending drop crop > 1.15f, was $engaged", engaged > 1.15f)
        assertTrue(
            "Expected descending drop crop <= ${LensSwitchCropBridge.MAX_DESCENDING_CROP_SCALE}, was $engaged",
            engaged <= LensSwitchCropBridge.MAX_DESCENDING_CROP_SCALE + 0.0001f,
        )

        val midRelax = bridge.currentScale(1_150L)
        assertTrue("Expected relaxation below initial peak", midRelax < engaged)

        val settled = bridge.currentScale(1_950L)
        assertEquals(1.0f, settled, 0.003f)
        assertFalse(bridge.isActive(2_000L))
    }

    @Test
    fun `discrete descending and ascending switches bridge and settle to 1_0`() {
        val bridge = LensSwitchCropBridge()

        bridge.onDiscreteLensSwitch(3.0, 1.0, 250L, 1_000L)
        assertTrue(bridge.isActive(1_000L))
        val descStart = bridge.currentScale(1_000L)
        assertTrue("Expected discrete descending crop > 1.15f, was $descStart", descStart > 1.15f)
        assertTrue(descStart <= LensSwitchCropBridge.MAX_DESCENDING_CROP_SCALE + 0.0001f)
        val descMid = bridge.currentScale(1_080L)
        assertTrue("Expected monotonic decay: mid=$descMid start=$descStart", descMid < descStart)
        assertEquals(1.0f, bridge.currentScale(1_700L), 0.003f)
        assertFalse(bridge.isActive(1_750L))

        bridge.onDiscreteLensSwitch(1.0, 3.0, 250L, 2_000L)
        assertTrue(bridge.isActive(2_000L))
        var ascPeak = 1.0f
        var t = 2_016L
        while (t <= 2_120L) {
            ascPeak = maxOf(ascPeak, bridge.currentScale(t))
            t += 16L
        }
        assertTrue("Expected discrete ascending crop > 1.05f, was $ascPeak", ascPeak > 1.05f)
        assertTrue(ascPeak <= LensSwitchCropBridge.MAX_ASCENDING_DISCRETE_SCALE + 0.0001f)

        bridge.onPreviewFrame(3.0, 2_140L)
        assertEquals(1.0f, bridge.currentScale(2_800L), 0.003f)
        assertFalse(bridge.isActive(2_850L))
    }

    @Test
    fun `reset clears active bridge state immediately`() {
        val bridge = LensSwitchCropBridge()
        bridge.onDiscreteLensSwitch(3.0, 1.0, 300L, 1_000L)
        assertTrue(bridge.isActive(1_000L))
        assertTrue(bridge.currentScale(1_000L) > 1.15f)

        bridge.reset()
        assertFalse(bridge.isActive(1_020L))
        assertEquals(1.0f, bridge.currentScale(1_020L), 0.0001f)
    }
}
