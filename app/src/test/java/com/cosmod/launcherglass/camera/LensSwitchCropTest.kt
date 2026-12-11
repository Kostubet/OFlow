package com.cosmod.launcherglass.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LensSwitchCropTest {
    @Test
    fun lensIndexMatchesCph2649Boundaries() {
        assertEquals(0, LensSwitchRules.lensIndex(0.6))
        assertEquals(0, LensSwitchRules.lensIndex(0.99))
        assertEquals(1, LensSwitchRules.lensIndex(1.0))
        assertEquals(1, LensSwitchRules.lensIndex(2.99))
        assertEquals(2, LensSwitchRules.lensIndex(3.0))
        assertEquals(2, LensSwitchRules.lensIndex(6.0))
    }

    @Test
    fun deadZoneSkipAdvancesAscendingBoundaryCrossings() {
        assertEquals(
            1.005,
            LensSwitchRules.applyLensDeadZoneSkip(0.95, start = 0.6, target = 1.005),
            1e-6,
        )
        assertEquals(
            1.0,
            LensSwitchRules.applyLensDeadZoneSkip(0.95, start = 0.6, target = 1.0),
            1e-6,
        )
        assertEquals(
            3.005,
            LensSwitchRules.applyLensDeadZoneSkip(2.85, start = 0.6, target = 6.0),
            1e-6,
        )
        assertEquals(
            0.95,
            LensSwitchRules.applyLensDeadZoneSkip(0.95, start = 6.0, target = 0.6),
            1e-6,
        )
    }

    @Test
    fun sameLensTransitionLeavesCropBridgeInactive() {
        val bridge = LensSwitchCropBridge()
        bridge.beginTransition(1.0, 2.0, durationMs = 500L, nowMs = 1_000L)
        assertFalse(bridge.isActive(1_000L))
        assertEquals(1.0f, bridge.currentScale(1_100L), 1e-4f)
    }

    @Test
    fun ascendingStallCropsOutgoingLensThenSettlesAfterHandover() {
        val bridge = LensSwitchCropBridge()
        bridge.beginTransition(1.0, 3.0, durationMs = 500L, nowMs = 1_000L)
        assertTrue(bridge.isActive(1_000L))

        // Sensor stalls at 2.4x while desired photo curve progresses toward 3.0x
        bridge.onDeliveredRatio(2.4, 1_150L)
        var t = 1_016L
        var peakDuringStall = 1.0f
        while (t <= 1_320L) {
            val s = bridge.currentScale(t)
            assertTrue("Crop scale must never drop below 1.0f or exceed clamp, got $s", s in 1.0f..LensSwitchCropBridge.MAX_ASCENDING_CROP_SCALE)
            if (s > peakDuringStall) peakDuringStall = s
            t += 16L
        }
        assertTrue("Expected noticeable center crop (>1.05x) during lens stall, got $peakDuringStall", peakDuringStall > 1.05f)

        // New physical 3.0x sensor delivers frames -> GL crop relaxes cleanly back to 1.0f
        bridge.onDeliveredRatio(3.0, 1_336L)
        t = 1_336L
        while (t <= 1_850L) {
            bridge.currentScale(t)
            t += 16L
        }
        assertFalse(bridge.isActive(1_850L))
        assertEquals(1.0f, bridge.currentScale(1_850L), 1e-4f)
    }

    @Test
    fun descendingSwitchCropsWideLensThenUnCropsSmoothlyAndResets() {
        val bridge = LensSwitchCropBridge()
        bridge.onDiscreteLensSwitch(3.0, 1.0, nowMs = 2_000L)
        assertTrue(bridge.isActive(2_000L))

        // Wide 1.0x sensor takes over immediately while curve is still near 2.8x
        bridge.onDeliveredRatio(1.0, 2_016L)
        var t = 2_016L
        var peakWideCrop = 1.0f
        while (t <= 2_120L) {
            val s = bridge.currentScale(t)
            assertTrue("Wide crop must stay within clamp, got $s", s in 1.0f..LensSwitchCropBridge.MAX_DESCENDING_CROP_SCALE)
            if (s > peakWideCrop) peakWideCrop = s
            t += 16L
        }
        assertTrue("Expected wide-frame center crop >1.10x to absorb 3x->1x jump, got $peakWideCrop", peakWideCrop > 1.10f)

        while (t <= 2_800L) {
            bridge.currentScale(t)
            t += 16L
        }
        assertEquals(1.0f, bridge.currentScale(2_800L), 1e-4f)

        bridge.onDiscreteLensSwitch(0.6, 3.0, nowMs = 3_000L)
        bridge.currentScale(3_032L)
        bridge.reset()
        assertFalse(bridge.isActive(3_032L))
        assertEquals(1.0f, bridge.currentScale(3_048L), 1e-4f)
    }
}
