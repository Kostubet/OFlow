package com.cosmod.launcherglass.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.ln

class PhotoZoomAnimationTest {
    @Test fun easeCurveMatchesHardwarePhotoModeBezier() {
        assertEquals(0.0, photoZoomEase(0.0), 1e-6)
        assertEquals(0.0, photoZoomEase(-0.5), 1e-6)
        assertEquals(1.0, photoZoomEase(1.0), 1e-6)
        assertEquals(1.0, photoZoomEase(1.5), 1e-6)
        assertEquals(0.0, photoZoomEase(Double.NaN), 1e-6)

        // Hardware [ZoomDivisionCurveCfg_Default] cubic-bezier(0.18, 0.0, 0.06, 1.0):
        // gentle inertial start -> rapid optical burst -> long cushioned settle tail.
        val startEaseIn = photoZoomEase(0.05)
        val burst = photoZoomEase(0.22)
        val tail = photoZoomEase(0.65)
        assertTrue("Expected inertial start at 5%, got $startEaseIn", startEaseIn in 0.01..0.08)
        assertTrue("Expected rapid optical burst at 22%, got $burst", burst in 0.42..0.60)
        assertTrue("Expected cushioned settle tail at 65%, got $tail", tail in 0.88..0.97)

        var previous = 0.0
        for (i in 1..100) {
            val next = photoZoomEase(i / 100.0)
            assertTrue("Non-monotonic at $i%: $next < $previous", next >= previous)
            previous = next
        }
    }

    @Test fun durationScalesWithLogZoomSpanLikeStockHardwareConfig() {
        assertEquals(0.280, photoZoomDurationSeconds(1.0, 1.2), 1e-3)
        assertEquals(0.500, photoZoomDurationSeconds(0.6, 1.0), 1e-6)
        assertEquals(0.500, photoZoomDurationSeconds(1.0, 2.0), 1e-6)
        assertEquals(0.500, photoZoomDurationSeconds(3.0, 6.0), 1e-6)
        assertEquals(0.720, photoZoomDurationSeconds(0.6, 6.5), 1e-6)
        assertTrue(photoZoomDurationSeconds(0.6, 6.0) > 0.680)
    }

    @Test fun animatesAcrossFrameRatesAndSettlesAtTarget() {
        for ((start, target) in listOf(0.6 to 2.0, 1.0 to 6.0, 6.0 to 1.0, 2.0 to 0.6)) {
            val direction = if (target > start) 1.0 else -1.0
            val expectedDuration = photoZoomDurationSeconds(start, target)
            for (fps in listOf(24, 30, 60, 120)) {
                val anim = PhotoZoomAnimation(start)
                assertFalse(anim.active)
                anim.aim(target, 0.0)
                assertTrue(anim.active)

                var previous = start
                val frames = ((expectedDuration * fps) + 2).toInt()
                for (f in 1..frames) {
                    val ratio = anim.step(f.toDouble() / fps)
                    assertTrue("Reversed at fps=$fps frame=$f", (ratio - previous) * direction >= -1e-9)
                    previous = ratio
                }
                assertFalse("Should settle after ${expectedDuration}s at fps=$fps", anim.active)
                assertEquals(target, anim.ratio, 1e-6)
            }
        }
    }

    @Test fun midFlightRetargetPreservesCurrentZoomAndReachesNewTarget() {
        val anim = PhotoZoomAnimation(1.0)
        anim.aim(3.0, 1.0)
        var t = 1.0
        var mid = 1.0
        repeat(4) {
            t += 0.030
            mid = anim.step(t)
        }
        assertTrue("Expected mid ratio between 1.1 and 2.95, got $mid", mid in 1.1..2.95)
        anim.aim(0.6, t + 0.020)
        assertEquals(mid, anim.ratio, 0.0)
        t += 0.050
        val next = anim.step(t)
        assertTrue(next < mid && next >= 0.6)
        repeat(30) {
            t += 0.030
            anim.step(t)
        }
        assertEquals(0.6, anim.ratio, 1e-6)
        assertFalse(anim.active)
    }

    @Test fun physicalSwitchStallDoesNotConsumeEaseOutTail() {
        val anim = PhotoZoomAnimation(0.6)
        anim.aim(6.0, 0.0)
        var t = 0.0
        repeat(4) {
            t += 0.016
            anim.step(t)
        }
        val beforeStall = anim.ratio
        // Simulate a 250ms dual-sensor handover stall while preview frames pause.
        t += 0.250
        val afterStall = anim.step(t)
        assertTrue("Animation must still have smooth ease-out tail after 250ms stall", anim.active)
        assertTrue("Ratio must remain well below 6.0 after stall, got $afterStall", afterStall < 5.2 && afterStall > beforeStall)
        repeat(30) {
            t += 0.033
            anim.step(t)
        }
        assertFalse(anim.active)
        assertEquals(6.0, anim.ratio, 1e-6)
    }

    @Test fun photoAnimAndLensCropDefaultsAreRegisteredInCameraZoomSettings() {
        assertEquals(false, CameraZoomSettings.booleans[CameraZoomSettings.PHOTO_ANIM])
        assertEquals(false, CameraZoomSettings.booleans[CameraZoomSettings.LENS_CROP])
    }

    @Test fun durationMsCoversAllCrossLensTransitionsInBothDirections() {
        val pairs = listOf(
            3.0 to 1.0,
            3.0 to 0.6,
            1.0 to 0.6,
            0.6 to 1.0,
            0.6 to 3.0,
            1.0 to 3.0,
        )
        for ((start, target) in pairs) {
            assertEquals(photoZoomDurationMs(start, target), photoZoomDurationMs(target, start))
            assertTrue(photoZoomDurationMs(start, target) in 280L..720L)
        }
        assertEquals(500L, photoZoomDurationMs(3.0, 1.0))
        assertEquals(500L, photoZoomDurationMs(1.0, 0.6))
        assertTrue(photoZoomDurationMs(3.0, 0.6) > 570L)
    }

    @Test fun logFractionPreservesPhotoPhysicsAcrossAllCrossLensDirections() {
        val pairs = listOf(
            3.0 to 1.0,
            3.0 to 0.6,
            1.0 to 0.6,
            0.6 to 1.0,
            0.6 to 3.0,
            1.0 to 3.0,
        )
        for ((start, target) in pairs) {
            assertEquals(0.0, photoZoomLogFraction(0.0, start, target), 1e-9)
            assertEquals(1.0, photoZoomLogFraction(1.0, start, target), 1e-9)

            var previous = 0.0
            for (step in 1..100) {
                val t = step / 100.0
                val fraction = photoZoomLogFraction(t, start, target)
                assertTrue("Non-monotonic at $start->$target t=$t", fraction >= previous - 1e-9)
                previous = fraction

                val linearAnimatedRatio = start + (target - start) * fraction
                val expectedLogRatio = exp(ln(start) + (ln(target) - ln(start)) * photoZoomEase(t))
                assertEquals(
                    "Mismatch at $start->$target t=$t",
                    expectedLogRatio,
                    linearAnimatedRatio,
                    1e-7,
                )
            }

            // Soft inertial launch and cushioned deceleration before the target ratio.
            val earlyLogProgress = ln((start + (target - start) * photoZoomLogFraction(0.05, start, target)) / start) /
                ln(target / start)
            val tailLogProgress = ln((start + (target - start) * photoZoomLogFraction(0.65, start, target)) / start) /
                ln(target / start)
            assertTrue("Expected gentle start at 5% for $start->$target", earlyLogProgress in 0.01..0.08)
            assertTrue("Expected cushioned deceleration tail at 65% for $start->$target", tailLogProgress in 0.88..0.97)
        }
    }
}
