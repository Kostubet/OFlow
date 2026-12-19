package com.cosmod.launcherglass.util
import com.cosmod.launcherglass.xposed.SampleFrameClock
import org.junit.Assert.*
import org.junit.Test
class FramePacerTest {
    @Test fun liveCaptureRestoresLatestLauncherRequestOnlyIfStillOwned() {
        val frequency = WallpaperFrequency()
        assertNull(frequency.request(1))
        assertNull(frequency.restore(1))
        assertEquals(1, frequency.request(2))
        assertEquals(1, frequency.request(6))
        assertNull(frequency.request(1))
        assertEquals(6, frequency.restore(1))
        assertNull(frequency.restore(4))
        frequency.clear()
        assertNull(frequency.restore(1))
        assertEquals(1, frequency.request(4))
        assertNull(frequency.request(-1))
        assertNull(frequency.restore(1))
    }
    @Test fun forcedRedrawsCannotBuildUpAFutureDeadline() {
        val clock = SampleFrameClock()
        val start = 1_000_000_000L
        for (frame in 0..60) clock.record(start + frame * 1_000_000_000L / 60, 30)
        val end = start + 1_000_000_000L
        assertTrue(clock.remainingNs(end, 30) in 1..33_333_333L)
        assertEquals(0L, clock.remainingNs(end + 33_333_333L, 30))
    }

    @Test fun retryWaitsOnlyForTheRestOfTheCurrentInterval() {
        val pacer = FramePacer()
        val start = 1_000_000_000L
        assertTrue(pacer.ready(start, 30))
        assertFalse(pacer.ready(start + 16_666_667L, 30))
        assertEquals(16_666_666L, pacer.remainingNs(start + 16_666_667L))
        assertEquals(0L, pacer.remainingNs(start + 40_000_000L))
        pacer.reset()
        assertEquals(0L, pacer.remainingNs(start))
    }

    @Test fun displayRatesAreNotHalvedByMillisecondRounding(){
        for(display in listOf(24,30,48,60,90,120,165))for(limit in listOf(30,60,120)){
            val p=FramePacer();val frames=(0 until display*3).count {p.ready(it*1_000_000_000L/display,limit)}
            assertTrue("display=$display limit=$limit frames=$frames",kotlin.math.abs(minOf(display,limit)*3-frames)<=1)
        }
    }
    @Test fun pauseDoesNotQueueCatchupWork(){
        val p=FramePacer();assertTrue(p.ready(1L,60));assertFalse(p.ready(2L,60))
        assertTrue(p.ready(5_000_000_000L,60));assertFalse(p.ready(5_000_000_001L,60))
        p.reset();assertTrue(p.ready(5_000_000_001L,60))
    }
    @Test fun optionalHighRefreshUsesEvenDisplayIntervals(){
        for((limit,steps) in listOf(30 to 6,45 to 4,60 to 3,120 to 2)){
            val pacer=FramePacer()
            val selected=(0 until 330).filter {frame->
                pacer.ready(frame*1_000_000_000L/165,limit,165f)
            }
            assertEquals((0 until 330 step steps).toList(),selected)
        }
    }
    @Test fun captureClockContinuesAt120HzAndResetsAfterClosing() {
        val clock = SampleFrameClock()
        val start = 1_000_000_000L
        clock.record(start, 120)
        for (frame in 1..120) {
            val time = start + frame * 1_000_000_000L / 120
            assertTrue(clock.remainingNs(time - 2_000_000L, 120) > 0)
            assertEquals(0L, clock.remainingNs(time, 120))
            clock.record(time, 120)
        }
        val lastFrame = start + 1_000_000_000L
        assertTrue(clock.remainingNs(lastFrame, 120) > 0)
        clock.reset()
        assertEquals(0L, clock.remainingNs(lastFrame, 120))
    }
    @Test fun switchingHighRefreshPolicyClearsTheOldDeadline(){
        val pacer=FramePacer()
        assertTrue(pacer.ready(1_000_000L,60))
        assertTrue(pacer.ready(2_000_000L,60,165f))
        assertTrue(pacer.ready(3_000_000L,60,120f))
    }

    @Test fun liveWallpaperAcceptsEvery120HzFrameWithCallbackJitter() {
        val cadence = WallpaperCadence()
        for (frame in 0 until 360) {
            val jitter = if (frame % 2 == 0) 2_000_000L else 0L
            val time = 1_000_000_000L + frame * 1_000_000_000L / 120 + jitter
            assertTrue(cadence.ready(time, 120, 120f))
            assertFalse(cadence.ready(time + 100_000L, 120, 120f))
        }
    }

    @Test fun lateCaptureDoesNotCostTheNextDisplayFrame() {
        val cadence = WallpaperCadence()
        repeat(480) { index ->
            val jitter = if (index % 3 == 0) 5_000_000L else 0L
            val time = 1_000_000_000L + index * 1_000_000_000L / 120 + jitter
            assertTrue(cadence.ready(time, 120, 119.98f))
            assertFalse(cadence.ready(time + 100_000L, 120, 119.98f))
        }
    }

    @Test fun liveBlurScalesInSourceSpaceWithoutChangingRadiusForOpacity() {
        val optics = com.cosmod.launcherglass.xposed.LiveWallpaperOptics
        assertEquals(0f, optics.radius(0, 1440, true), .001f)
        assertEquals(16f, optics.radius(16, 800, false), .001f)
        assertEquals(4.48f, optics.radius(16, 800, true), .001f)
        assertEquals(8.96f, optics.radius(16, 1600, true), .001f)
    }

    @Test fun liveWallpaperRetainsPowerAndTemperatureLimits() {
        assertEquals(120, WallpaperCadence.target(false, false, false))
        assertEquals(45, WallpaperCadence.target(false, true, false))
        assertEquals(45, WallpaperCadence.target(false, false, true))
        assertEquals(30, WallpaperCadence.target(true, true, true))
        val cadence = WallpaperCadence()
        val frames = (0 until 240).count { cadence.ready(it * 1_000_000_000L / 120, 30, 120f) }
        assertEquals(60, frames)
    }

    @Test fun liveWallpaperDoesNotRound120DownToHalfOf165() {
        val cadence = WallpaperCadence()
        val frames = (0 until 495).count { cadence.ready(it * 1_000_000_000L / 165, 120, 165f) }
        assertEquals(360, frames)
    }
}
